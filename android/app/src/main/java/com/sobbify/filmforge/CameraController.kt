package com.sobbify.filmforge

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Size
import android.view.Surface
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

enum class Flash { OFF, AUTO, ON }

/**
 * One open Camera2 camera: preview into a SurfaceTexture and full-size JPEG capture.
 * Public methods are called on the main thread; camera work happens on its own thread,
 * and callbacks come back on the main thread.
 */
class CameraController(
    private val context: Context,
    private val onReady: () -> Unit,
    private val onError: (String) -> Unit,
) {
    private val manager = context.getSystemService(CameraManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("camera").apply { start() }
    private val handler = Handler(thread.looper)
    private val executor = Executor { handler.post(it) }

    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null
    private var frames: ImageReader? = null
    private var analyzer: ((android.media.Image, Int, Boolean) -> Unit)? = null
    private var analysing = false // whether the running session feeds [analyzer]
    private var surface: Surface? = null
    private var preview: CaptureRequest.Builder? = null
    private var characteristics: CameraCharacteristics? = null
    private var generation = 0

    private var zoom = 1f
    private var exposureSteps = 0
    private var flash = Flash.OFF

    private var shot: ((ByteArray) -> Unit)? = null
    private var orientation = 0
    private var awaitingExposure = false

    var front = false
        private set

    private var recorder: MediaRecorder? = null
    private var clip: File? = null
    private var torch = false

    private fun <T> read(key: CameraCharacteristics.Key<T>): T? = characteristics?.get(key)

    val maxZoom get() = (read(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1f).coerceAtMost(8f)
    val hasFlash get() = read(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
    val exposureRange get() = read(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
    val exposureStep get() = read(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toFloat() ?: 0f

    /** The caller must hold the camera permission. */
    @SuppressLint("MissingPermission")
    fun open(useFront: Boolean, texture: SurfaceTexture) {
        close()
        val mine = generation
        val wanted = if (useFront) CameraMetadata.LENS_FACING_FRONT else CameraMetadata.LENS_FACING_BACK
        try {
            val id = manager.cameraIdList.firstOrNull {
                manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == wanted
            } ?: manager.cameraIdList.firstOrNull() ?: return onError("This device has no camera")
            val info = manager.getCameraCharacteristics(id)
            characteristics = info
            front = info.get(CameraCharacteristics.LENS_FACING) == CameraMetadata.LENS_FACING_FRONT
            zoom = 1f
            exposureSteps = 0

            val map = info.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                ?: return onError("Camera has no output formats")
            val previewSize = largest4by3(map.getOutputSizes(SurfaceTexture::class.java), 1440)
            val photoSize = largest4by3(map.getOutputSizes(ImageFormat.JPEG), Int.MAX_VALUE)
            texture.setDefaultBufferSize(previewSize.width, previewSize.height)
            surface = Surface(texture)
            reader = ImageReader.newInstance(photoSize.width, photoSize.height, ImageFormat.JPEG, 2).also { r ->
                r.setOnImageAvailableListener({
                    val image = it.acquireNextImage() ?: return@setOnImageAvailableListener
                    val bytes = image.use { img ->
                        val buffer = img.planes[0].buffer
                        ByteArray(buffer.remaining()).also { out -> buffer.get(out) }
                    }
                    val done = shot
                    shot = null
                    main.post { done?.invoke(bytes) }
                }, handler)
            }

            // Small frames for the composition assistant, only streamed while it is on.
            val small = largest4by3(map.getOutputSizes(ImageFormat.YUV_420_888), 640)
            val sensorTurn = info.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
            val mirrored = front
            frames = ImageReader.newInstance(small.width, small.height, ImageFormat.YUV_420_888, 2).also { r ->
                r.setOnImageAvailableListener({
                    // The reader can be closed under this thread when the camera is switched.
                    runCatching { it.acquireLatestImage()?.use { image -> analyzer?.invoke(image, sensorTurn, mirrored) } }
                }, handler)
            }

            manager.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    if (mine != generation) return camera.close()
                    device = camera
                    startSession(camera, mine)
                }
                override fun onDisconnected(camera: CameraDevice) = camera.close()
                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    report(mine, "Camera error $error")
                }
            }, handler)
        } catch (e: Exception) {
            report(mine, e.message ?: "Could not open the camera")
        }
    }

    private fun report(mine: Int, message: String) {
        main.post { if (mine == generation) onError(message) }
    }

    private fun largest4by3(sizes: Array<Size>, maxWidth: Int): Size =
        sizes.filter { it.width <= maxWidth && it.width * 3 == it.height * 4 }.maxByOrNull { it.width * it.height }
            ?: sizes.filter { it.width <= maxWidth }.maxByOrNull { it.width * it.height }
            ?: sizes.first()

    private fun startSession(camera: CameraDevice, mine: Int, fresh: Boolean = true) {
        val previewSurface = surface ?: return
        val photos = reader ?: return
        val extra = frames?.surface?.takeIf { analyzer != null }
        try {
            val callback = object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(configured: CameraCaptureSession) {
                    if (mine != generation) return
                    session = configured
                    analysing = extra != null
                    preview = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                        addTarget(previewSurface)
                        extra?.let { addTarget(it) }
                        set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                    }
                    repeat()
                    // Returning from a recording keeps the zoom and exposure shown.
                    if (fresh) main.post { if (mine == generation) onReady() }
                    // The assistant was switched while this session was being set up.
                    if (analysing != (analyzer != null) && recorder == null) startSession(camera, mine, fresh = false)
                }
                override fun onConfigureFailed(failed: CameraCaptureSession) {
                    if (extra == null) return report(mine, "Could not start the preview")
                    // This phone cannot run the extra stream. Carry on without the assistant.
                    analyzer = null
                    startSession(camera, mine, fresh)
                }
            }
            camera.createCaptureSession(
                SessionConfiguration(
                    SessionConfiguration.SESSION_REGULAR,
                    listOfNotNull(previewSurface, photos.surface, extra).map { OutputConfiguration(it) },
                    executor, callback,
                ),
            )
        } catch (e: Exception) {
            report(mine, e.message ?: "Could not start the preview")
        }
    }

    /** Frames for analysis, delivered on the camera thread. Null stops them. */
    fun setAnalyzer(next: ((android.media.Image, Int, Boolean) -> Unit)?) = handler.post {
        analyzer = next
        val camera = device ?: return@post
        if (session != null && recorder == null && analysing != (next != null)) startSession(camera, generation, fresh = false)
    }

    private fun cropRegion(): Rect? {
        val full = read(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return null
        val w = (full.width() / zoom).roundToInt()
        val h = (full.height() / zoom).roundToInt()
        val x = (full.width() - w) / 2
        val y = (full.height() - h) / 2
        return Rect(x, y, x + w, y + h)
    }

    private fun applySettings(request: CaptureRequest.Builder) {
        cropRegion()?.let { request.set(CaptureRequest.SCALER_CROP_REGION, it) }
        request.set(
            CaptureRequest.FLASH_MODE,
            if (torch && flash != Flash.OFF) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF,
        )
        request.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, exposureSteps)
        request.set(
            CaptureRequest.CONTROL_AE_MODE,
            when {
                !hasFlash || torch || flash == Flash.OFF -> CaptureRequest.CONTROL_AE_MODE_ON
                flash == Flash.AUTO -> CaptureRequest.CONTROL_AE_MODE_ON_AUTO_FLASH
                else -> CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH
            },
        )
    }

    private val watcher = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(s: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
            if (!awaitingExposure) return
            val state = result.get(CaptureResult.CONTROL_AE_STATE)
            if (state == null || state == CaptureResult.CONTROL_AE_STATE_CONVERGED ||
                state == CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED
            ) {
                // Ignore results that arrive before the metering run has started.
                if (request.tag == METERING) finishMetering()
            }
        }
    }

    private fun repeat() {
        val request = preview ?: return
        try {
            applySettings(request)
            session?.setRepeatingRequest(request.build(), watcher, handler)
        } catch (e: IllegalStateException) {
            // A new session is replacing this one. It calls here again, with these settings, once ready.
        } catch (e: Exception) {
            report(generation, e.message ?: "Camera stopped")
        }
    }

    fun setZoom(value: Float) = handler.post {
        zoom = value.coerceIn(1f, maxZoom)
        repeat()
    }

    fun setExposure(steps: Int) = handler.post {
        exposureSteps = steps
        repeat()
    }

    fun setFlash(value: Flash) = handler.post {
        flash = value
        repeat()
    }

    /** Focus and meter at a point of the portrait viewfinder, both 0..1. */
    fun focusAt(x: Float, y: Float) = handler.post {
        val request = preview ?: return@post
        val crop = cropRegion() ?: return@post
        val rotation = read(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        // Viewfinder coordinates back to sensor coordinates. The front preview is mirrored.
        val vx = if (front) 1 - x else x
        val (sx, sy) = when (rotation) {
            90 -> y to 1 - vx
            270 -> 1 - y to vx
            180 -> 1 - vx to 1 - y
            else -> vx to y
        }
        val half = crop.width() / 20
        val cx = crop.left + (sx * crop.width()).roundToInt()
        val cy = crop.top + (sy * crop.height()).roundToInt()
        val area = MeteringRectangle(
            (cx - half).coerceIn(crop.left, crop.right - 2 * half),
            (cy - half).coerceIn(crop.top, crop.bottom - 2 * half),
            2 * half, 2 * half, MeteringRectangle.METERING_WEIGHT_MAX - 1,
        )
        try {
            if ((read(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0) > 0) {
                request.set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(area))
            }
            if ((read(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0) > 0) {
                request.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(area))
                request.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
                request.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_CANCEL)
                applySettings(request)
                session?.capture(request.build(), null, handler)
                request.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START)
                session?.capture(request.build(), null, handler)
                request.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
            }
            repeat()
        } catch (e: Exception) {
            report(generation, e.message ?: "Could not focus")
        }
    }

    /** [degrees] is the clockwise device rotation from portrait. */
    fun takePicture(degrees: Int, done: (ByteArray) -> Unit) = handler.post {
        if (shot != null) return@post
        val request = preview
        if (session == null || request == null) {
            report(generation, "The camera is not ready")
            return@post
        }
        val sensor = read(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        orientation = (sensor + (if (front) -degrees else degrees) + 360) % 360
        shot = done
        if (hasFlash && flash != Flash.OFF) {
            try {
                // Let the camera fire its metering pre-flash before the real one.
                awaitingExposure = true
                applySettings(request)
                request.setTag(METERING)
                request.set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER, CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_START)
                session?.capture(request.build(), null, handler)
                request.set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER, CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_IDLE)
                repeat()
                handler.postDelayed(meteringTimeout, 1500)
            } catch (e: Exception) {
                finishMetering()
            }
        } else {
            capture()
        }
    }

    private val meteringTimeout = Runnable { finishMetering() }

    private fun finishMetering() {
        if (!awaitingExposure) return
        awaitingExposure = false
        handler.removeCallbacks(meteringTimeout)
        preview?.setTag(null)
        capture()
    }

    private fun capture() {
        val camera = device ?: return
        val photos = reader ?: return
        try {
            val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                addTarget(photos.surface)
                applySettings(this)
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                set(CaptureRequest.JPEG_ORIENTATION, orientation)
                set(CaptureRequest.JPEG_QUALITY, 95.toByte())
            }
            session?.capture(request.build(), object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureFailed(s: CameraCaptureSession, r: CaptureRequest, failure: CaptureFailure) {
                    shot = null
                    report(generation, "The photo was not taken")
                }
            }, handler)
            repeat()
        } catch (e: Exception) {
            shot = null
            report(generation, e.message ?: "Could not take the photo")
        }
    }

    /** The largest 4:3 recording up to 1920 wide, then plain 1080p and 720p. */
    private fun videoSizes(): List<Size> {
        val offered = read(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?.getOutputSizes(MediaRecorder::class.java)?.toList().orEmpty()
        val fourByThree = offered.filter { it.width <= 1920 && it.width * 3 == it.height * 4 }
            .sortedByDescending { it.width }.take(2)
        return fourByThree + listOf(Size(1920, 1080), Size(1280, 720)).filter { it in offered }
    }

    @Suppress("DEPRECATION")
    private fun prepare(size: Size, file: File, hint: Int, audio: Boolean): MediaRecorder {
        val made = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else MediaRecorder()
        try {
            if (audio) made.setAudioSource(MediaRecorder.AudioSource.CAMCORDER)
            made.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            made.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            made.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
            made.setVideoSize(size.width, size.height)
            made.setVideoFrameRate(30)
            made.setVideoEncodingBitRate(50_000_000)
            if (audio) {
                made.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                made.setAudioSamplingRate(48_000)
                made.setAudioEncodingBitRate(256_000)
            }
            made.setOrientationHint(hint)
            made.setOutputFile(file.path)
            made.prepare()
        } catch (e: Exception) {
            made.release()
            throw e
        }
        return made
    }

    /** [degrees] is as for [takePicture]. [started] hears whether recording began. */
    fun startRecording(degrees: Int, audio: Boolean, started: (Boolean) -> Unit) = handler.post {
        val camera = device
        val view = surface
        if (camera == null || view == null || recorder != null) {
            main.post { started(false) }
            return@post
        }
        val sensor = read(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        val hint = (sensor + (if (front) -degrees else degrees) + 360) % 360
        record(camera, view, videoSizes(), hint, audio, generation, started)
    }

    /** Tries each size in turn, since phones differ in what they can record. */
    private fun record(
        camera: CameraDevice, view: Surface, sizes: List<Size>, hint: Int, audio: Boolean, mine: Int,
        started: (Boolean) -> Unit,
    ) {
        if (mine != generation) return
        val size = sizes.firstOrNull() ?: run {
            startSession(camera, mine, fresh = false)
            main.post { started(false) }
            return
        }
        fun next() {
            discard()
            record(camera, view, sizes.drop(1), hint, audio, mine, started)
        }
        try {
            val file = File.createTempFile("clip", ".mp4", context.cacheDir)
            clip = file
            val made = prepare(size, file, hint, audio)
            recorder = made
            val input = made.surface
            val callback = object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(configured: CameraCaptureSession) {
                    if (mine != generation) return
                    try {
                        session = configured
                        preview = camera.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                            addTarget(view)
                            addTarget(input)
                            set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
                        }
                        torch = true
                        repeat()
                        made.start()
                        main.post { started(true) }
                    } catch (e: Exception) {
                        next()
                    }
                }
                override fun onConfigureFailed(failed: CameraCaptureSession) = next()
            }
            session?.close()
            camera.createCaptureSession(
                SessionConfiguration(
                    SessionConfiguration.SESSION_REGULAR,
                    listOf(OutputConfiguration(view), OutputConfiguration(input)), executor, callback,
                ),
            )
        } catch (e: Exception) {
            next()
        }
    }

    private fun discard() {
        runCatching { recorder?.release() }
        recorder = null
        clip?.delete()
        clip = null
    }

    /** Ends the clip. Null when nothing usable was recorded. */
    private fun finishClip(): File? {
        val made = recorder ?: return null
        val file = clip
        recorder = null
        clip = null
        torch = false
        val kept = runCatching { made.stop() }.isSuccess
        made.release()
        if (!kept) file?.delete()
        return file.takeIf { kept }
    }

    fun stopRecording(done: (File?) -> Unit) = handler.post {
        runCatching { session?.stopRepeating() }
        val file = finishClip()
        device?.let { startSession(it, generation, fresh = false) }
        main.post { done(file) }
    }

    /** Like [stopRecording], for when the app is leaving: blocks until the file is closed. */
    fun stopRecordingNow(): File? {
        val result = arrayOfNulls<File>(1)
        val latch = CountDownLatch(1)
        handler.post {
            result[0] = finishClip()
            latch.countDown()
        }
        latch.await(3, TimeUnit.SECONDS)
        return result[0]
    }

    fun close() {
        torch = false
        handler.post { discard() } // a recording that was still starting
        generation++
        handler.removeCallbacks(meteringTimeout)
        awaitingExposure = false
        shot = null
        preview = null
        try {
            session?.close()
            device?.close()
        } catch (_: Exception) {
            // Already disconnected.
        }
        session = null
        device = null
        reader?.close()
        reader = null
        frames?.close()
        frames = null
        analysing = false
        surface?.release()
        surface = null
    }

    fun release() {
        close()
        thread.quitSafely()
    }

    private companion object {
        val METERING = Any()
    }
}

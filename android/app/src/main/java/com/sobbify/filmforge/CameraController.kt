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
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Size
import android.view.Surface
import java.util.concurrent.Executor
import kotlin.math.roundToInt

enum class Flash { OFF, AUTO, ON }

/**
 * One open Camera2 camera: preview into a SurfaceTexture and full-size JPEG capture.
 * Public methods are called on the main thread; camera work happens on its own thread,
 * and callbacks come back on the main thread.
 */
class CameraController(
    context: Context,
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

    private fun startSession(camera: CameraDevice, mine: Int) {
        val previewSurface = surface ?: return
        val photos = reader ?: return
        try {
            val callback = object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(configured: CameraCaptureSession) {
                    if (mine != generation) return
                    session = configured
                    preview = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                        addTarget(previewSurface)
                        set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                    }
                    repeat()
                    main.post { if (mine == generation) onReady() }
                }
                override fun onConfigureFailed(failed: CameraCaptureSession) = report(mine, "Could not start the preview")
            }
            camera.createCaptureSession(
                SessionConfiguration(
                    SessionConfiguration.SESSION_REGULAR,
                    listOf(OutputConfiguration(previewSurface), OutputConfiguration(photos.surface)),
                    executor, callback,
                ),
            )
        } catch (e: Exception) {
            report(mine, e.message ?: "Could not start the preview")
        }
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
        request.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, exposureSteps)
        request.set(
            CaptureRequest.CONTROL_AE_MODE,
            when {
                !hasFlash || flash == Flash.OFF -> CaptureRequest.CONTROL_AE_MODE_ON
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

    fun close() {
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

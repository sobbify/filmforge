package com.sobbify.filmforge

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.random.Random

/** How a clip is developed. The damage amounts run from 0 to 1. */
data class VideoLook(
    val dust: Float = 0f,
    val scanLines: Float = 0f,
    val glitch: Float = 0f,
    val jitter: Float = 0f,
    val framesPerSecond: Int = 24,
    val style: Style = Style(),
    /** Judder, exposure that pumps and heavy compression, as a roughly processed MP4 has. */
    val rough: Boolean = false,
) {
    fun effects() = floatArrayOf(dust, scanLines, glitch, jitter)
}

/**
 * Develops a clip frame by frame: every output frame goes through the full film engine at the
 * clip's own size, then is re-encoded with the original sound.
 */
object VideoFrames {
    private const val PATIENCE_US = 10_000L
    private const val MAX_SIDE = 1920

    init {
        System.loadLibrary("filmforge")
    }

    /**
     * Writes the developed clip to Movies/FilmForge. [progress] is told 0..1. Returns null
     * when [cancelled] answered true.
     */
    fun develop(
        context: Context, source: Uri, stock: Stock, look: VideoLook,
        cancelled: () -> Boolean, progress: (Float) -> Unit,
    ): Uri? {
        val scratch = File.createTempFile("developed", ".mp4", context.cacheDir)
        try {
            if (!render(context, source, scratch, stock, look, cancelled, progress)) return null
            return publish(context, scratch, "filmforge_${Photos.stamp()}_${stock.id}.mp4", "FilmForge")
        } finally {
            scratch.delete()
        }
    }

    /** Copies a finished file into the phone's videos. */
    fun publish(context: Context, file: File, name: String, folder: String): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/$folder")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = checkNotNull(resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)) {
            "Could not create the video"
        }
        try {
            checkNotNull(resolver.openOutputStream(uri)) { "Could not open the video" }.use { out ->
                file.inputStream().use { it.copyTo(out) }
            }
            values.clear()
            values.put(MediaStore.Video.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } catch (e: Throwable) {
            resolver.delete(uri, null, null)
            throw e
        }
        return uri
    }

    private fun trackOf(extractor: MediaExtractor, kind: String): Int? = (0 until extractor.trackCount)
        .firstOrNull { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith(kind) == true }

    private fun MediaFormat.number(key: String, fallback: Int) = if (containsKey(key)) getInteger(key) else fallback

    private fun render(
        context: Context, source: Uri, target: File, stock: Stock, look: VideoLook,
        cancelled: () -> Boolean, progress: (Float) -> Unit,
    ): Boolean {
        val rotation = MediaMetadataRetriever().let { info ->
            try {
                info.setDataSource(context, source)
                info.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            } finally {
                info.release()
            }
        }
        val video = MediaExtractor()
        val sound = MediaExtractor()
        var decoder: MediaCodec? = null
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var muxing = false
        try {
            video.setDataSource(context, source, null)
            sound.setDataSource(context, source, null)
            val videoTrack = checkNotNull(trackOf(video, "video/")) { "That file has no video" }
            video.selectTrack(videoTrack)
            val input = video.getTrackFormat(videoTrack)
            val length = if (input.containsKey(MediaFormat.KEY_DURATION)) input.getLong(MediaFormat.KEY_DURATION) else 0L
            input.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            // Rotation is applied to the pixels here, so the decoder must not apply it too.
            input.setInteger("rotation-degrees", 0)
            decoder = MediaCodec.createDecoderByType(input.getString(MediaFormat.KEY_MIME)!!).apply {
                configure(input, null, null, 0)
                start()
            }
            muxer = MediaMuxer(target.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

            var soundTrack = trackOf(sound, "audio/")
            var soundOut = -1
            var videoOut = -1
            var stored: Bitmap? = null
            var developed = 0
            var exposure = 0f
            val interval = 1_000_000L / look.framesPerSecond
            var due = 0L
            var start = -1L
            var lastStamp = -1L
            val wobble = Random(source.hashCode())
            val info = MediaCodec.BufferInfo()
            val encoded = MediaCodec.BufferInfo()
            var fed = false
            var drawnAll = false

            /** Moves finished frames from the encoder into the file. */
            fun drain(untilEnd: Boolean) {
                val codec = encoder ?: return
                while (true) {
                    val index = codec.dequeueOutputBuffer(encoded, if (untilEnd) PATIENCE_US else 0L)
                    if (index == MediaCodec.INFO_TRY_AGAIN_LATER) {
                        if (!untilEnd || cancelled()) return
                        continue
                    }
                    if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        val mux = muxer!!
                        videoOut = mux.addTrack(codec.outputFormat)
                        soundTrack?.let { track ->
                            // Sound the MP4 container cannot hold is left out.
                            soundOut = runCatching { mux.addTrack(sound.getTrackFormat(track)) }.getOrDefault(-1)
                        }
                        mux.start()
                        muxing = true
                        continue
                    }
                    if (index < 0) continue
                    if (encoded.size > 0 && muxing && encoded.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        muxer!!.writeSampleData(videoOut, codec.getOutputBuffer(index)!!, encoded)
                    }
                    codec.releaseOutputBuffer(index, false)
                    if (encoded.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
            }

            fun send(frame: Bitmap?, stamp: Long) {
                val codec = encoder!!
                var index = codec.dequeueInputBuffer(PATIENCE_US)
                while (index < 0) {
                    drain(false)
                    check(!cancelled() || frame != null) { "Cancelled" }
                    index = codec.dequeueInputBuffer(PATIENCE_US)
                }
                if (frame == null) {
                    codec.queueInputBuffer(index, 0, 0, stamp, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    return
                }
                val size = codec.getInputBuffer(index)!!.capacity()
                val image = checkNotNull(codec.getInputImage(index)) { "This phone cannot encode the video" }
                val (y, u, v) = image.planes
                toPlanes(frame, y.buffer, u.buffer, v.buffer, y.rowStride, u.rowStride, v.rowStride,
                    y.pixelStride, u.pixelStride, v.pixelStride)
                codec.queueInputBuffer(index, 0, size, stamp, 0)
            }

            while (!drawnAll) {
                if (cancelled()) return false
                if (!fed) {
                    val index = decoder.dequeueInputBuffer(PATIENCE_US)
                    if (index >= 0) {
                        val size = video.readSampleData(decoder.getInputBuffer(index)!!, 0)
                        if (size < 0) {
                            decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            fed = true
                        } else {
                            decoder.queueInputBuffer(index, 0, size, video.sampleTime, 0)
                            video.advance()
                        }
                    }
                }
                val index = decoder.dequeueOutputBuffer(info, PATIENCE_US)
                if (index < 0) continue
                drawnAll = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                if (start < 0 && info.size > 0) start = info.presentationTimeUs
                val time = info.presentationTimeUs - start
                // Frames between the ones the chosen speed needs are skipped. In the rough look each kept
                // frame then snaps to an even grid, so motion steps unevenly as after a frame rate conversion.
                if (info.size == 0 || time < due) {
                    decoder.releaseOutputBuffer(index, false)
                    continue
                }
                while (due <= time) due += interval

                val format = decoder.outputFormat
                val picture: Image = checkNotNull(decoder.getOutputImage(index)) { "This phone cannot read the video" }
                val crop = picture.cropRect
                val turned = rotation == 90 || rotation == 270
                val width = (if (turned) crop.height() else crop.width()) / 2 * 2
                val height = (if (turned) crop.width() else crop.height()) / 2 * 2
                val frame = stored ?: Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { stored = it }
                val (y, u, v) = picture.planes
                val standard = format.number(MediaFormat.KEY_COLOR_STANDARD,
                    if (max(width, height) >= 1280) MediaFormat.COLOR_STANDARD_BT709 else MediaFormat.COLOR_STANDARD_BT601_PAL)
                toBitmap(y.buffer, u.buffer, v.buffer, y.rowStride, u.rowStride, v.rowStride,
                    y.pixelStride, u.pixelStride, v.pixelStride, crop.left, crop.top, rotation,
                    standard == MediaFormat.COLOR_STANDARD_BT709,
                    format.number(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED) == MediaFormat.COLOR_RANGE_FULL,
                    frame)
                decoder.releaseOutputBuffer(index, false)

                // Very large imported clips are brought down to what phone encoders accept.
                val fit = min(1f, MAX_SIDE.toFloat() / max(width, height))
                val sized = if (fit == 1f) frame else Bitmap.createScaledBitmap(
                    frame, (width * fit).roundToInt() / 2 * 2, (height * fit).roundToInt() / 2 * 2, true,
                )
                // The camera metered the clip, so exposure stays put from frame to frame.
                val result = Film.develop(sized, stock, FilmSettings(
                    // Metering every frame on its own makes brightness pump, which the rough look wants.
                    autoExposure = look.rough, seed = developed * 7907 + 1,
                ))
                if (developed == 0) exposure = result.usedExposure
                finish(result.bitmap, stock.index, stock.autoWhiteBalance, developed == 0, exposure,
                    look.effects(), developed)

                val styled = look.style.apply(result.bitmap, stock)
                if (encoder == null) encoder = newEncoder(result.bitmap.width, result.bitmap.height, look.framesPerSecond, look.rough)
                // Uneven transport: frames arrive a little early or late, and sometimes stick.
                var shift = ((wobble.nextFloat() - 0.5f) * 0.9f * interval * look.jitter).toLong()
                if (wobble.nextFloat() < 0.04f * look.jitter) shift += interval * 3 / 2
                val shown = if (look.rough) (time + interval / 2) / interval * interval else time
                val stamp = max(lastStamp + 1000, shown + shift)
                lastStamp = stamp
                send(styled, stamp)
                drain(false)
                developed++
                if (length > 0) progress((time.toFloat() / length).coerceIn(0f, 1f))
            }

            check(developed > 0) { "That video has no frames" }
            send(null, lastStamp + interval)
            drain(true)
            if (cancelled()) return false

            val track = soundTrack
            if (soundOut >= 0 && track != null) {
                sound.selectTrack(track)
                val buffer = ByteBuffer.allocate(1 shl 20)
                val sample = MediaCodec.BufferInfo()
                while (true) {
                    val size = sound.readSampleData(buffer, 0)
                    if (size < 0) break
                    val key = if (sound.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                    // Sound from before the first picture is dropped, which keeps the two in step.
                    if (sound.sampleTime >= start) {
                        sample.set(0, size, sound.sampleTime - start, key)
                        muxer.writeSampleData(soundOut, buffer, sample)
                    }
                    sound.advance()
                }
            }
            muxer.stop()
            muxing = false
            return true
        } finally {
            runCatching { decoder?.stop() }
            decoder?.release()
            runCatching { encoder?.stop() }
            encoder?.release()
            if (muxing) runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
            video.release()
            sound.release()
        }
    }

    /** H.264 at a bit rate high enough to keep the grain, as far as the phone allows. */
    private fun newEncoder(width: Int, height: Int, rate: Int, rough: Boolean): MediaCodec {
        val mime = MediaFormat.MIMETYPE_VIDEO_AVC
        fun format() = MediaFormat.createVideoFormat(mime, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_FRAME_RATE, rate)
            // Rare full frames let compression damage build up before it clears.
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, if (rough) 3 else 1)
            setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709)
            setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
            setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
        }
        val name = checkNotNull(MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(
            MediaFormat.createVideoFormat(mime, width, height))) { "This phone cannot encode ${width}x$height video" }
        val codec = MediaCodec.createByCodecName(name)
        val limits = codec.codecInfo.getCapabilitiesForType(mime).videoCapabilities!!.bitrateRange
        val wanted = (width.toLong() * height * rate * if (rough) 0.06 else 0.9).toLong().coerceAtMost(80_000_000L).toInt()
        codec.configure(format().apply { setInteger(MediaFormat.KEY_BIT_RATE, limits.clamp(wanted)) },
            null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        return codec
    }

    private external fun toBitmap(
        y: ByteBuffer, u: ByteBuffer, v: ByteBuffer, yRow: Int, uRow: Int, vRow: Int,
        yStep: Int, uStep: Int, vStep: Int, left: Int, top: Int, rotation: Int, bt709: Boolean, full: Boolean,
        target: Bitmap,
    )
    private external fun toPlanes(
        source: Bitmap, y: ByteBuffer, u: ByteBuffer, v: ByteBuffer, yRow: Int, uRow: Int, vRow: Int,
        yStep: Int, uStep: Int, vStep: Int,
    )
    private external fun finish(
        bitmap: Bitmap, stock: Int, balance: Boolean, first: Boolean, exposure: Float, effects: FloatArray, frame: Int,
    )
}

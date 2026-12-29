package com.sobbify.filmforge

import android.content.Context
import android.graphics.Bitmap
import android.media.ThumbnailUtils
import android.net.Uri
import android.os.Handler
import android.os.Looper
import com.sobbify.filmforge.framer.Box
import com.sobbify.filmforge.framer.Reframe
import java.util.concurrent.Executors

/** What the camera shows for the latest shot. */
data class Shot(val original: Uri, val developed: Uri, val stock: Stock, val thumbnail: Bitmap)

/**
 * Develops camera shots one at a time in the background. It outlives the camera screen, so a
 * shot still finishes if the person switches away.
 */
object Lab {
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    var pending = 0
        private set
    var latest: Shot? = null
        private set
    var onChange: ((error: String?) -> Unit)? = null

    /** Straightening trims the edges, so the crop is carried into the trimmed picture. */
    private fun geometry(width: Int, height: Int, reframe: Reframe): Geometry {
        val kept = if (reframe.straighten == 0f) 1f else CropMath.straightenScale(width, height, reframe.straighten)
        fun move(v: Float) = ((v - 0.5f) / kept + 0.5f).coerceIn(0f, 1f)
        val c = reframe.crop
        val crop = if (c == Box.FULL) Crop() else Crop(move(c.left), move(c.top), move(c.right), move(c.bottom))
        return Geometry(straighten = reframe.straighten, crop = crop)
    }

    /** Call on the main thread. */
    fun develop(
        context: Context, jpeg: ByteArray, stock: Stock, longSide: Int, style: Style, reframe: Reframe? = null,
    ) {
        val staged = Focus.active(context)
        val app = context.applicationContext
        pending++
        onChange?.invoke(null)
        worker.execute {
            var error: String? = null
            var shot: Shot? = null
            try {
                val stamp = Photos.stamp()
                // Original: the camera's own file, at full size and never re-encoded.
                val untouched = stock.index < 0 && style.neutral
                val result = if (untouched) null else {
                    // Without a film the picture keeps the camera's full size.
                    val source = Photos.decode(jpeg, if (stock.index < 0) 8192 else longSide)
                    // The camera has already metered the shot, so the result matches the viewfinder.
                    val developed = Film.develop(source, stock, FilmSettings(autoExposure = false))
                    if (stock.autoWhiteBalance || !style.neutral) {
                        Film.finish(developed, style.finishing(stock.autoWhiteBalance))
                    } else {
                        developed.bitmap
                    }
                }
                val name = Photos.newName(stock.id, stamp)
                // The suggested frame is always a second file, so the whole picture is kept.
                val framed = reframe?.let {
                    val whole = result ?: Photos.decode(jpeg, 8192)
                    Photos.apply(whole, geometry(whole.width, whole.height, it), 8192)
                }
                val framedName = Photos.newName("${stock.id}_framed", stamp)
                val originalName = Photos.newName("original", stamp)

                if (staged) {
                    if (result == null) Focus.stage(app, name, false) { it.write(jpeg) } else {
                        Focus.stage(app, originalName, true) { it.write(jpeg) }
                        Focus.stage(app, name, false) { result.compress(Bitmap.CompressFormat.JPEG, 95, it) }
                    }
                    framed?.let { f -> Focus.stage(app, framedName, false) { f.compress(Bitmap.CompressFormat.JPEG, 95, it) } }
                    // In case the hour ended while this was developing.
                    Focus.release(app)
                } else {
                    var original: Uri
                    var uri: Uri
                    if (result == null) {
                        uri = Photos.saveJpeg(app, jpeg, name)
                        original = uri
                    } else {
                        original = Photos.saveOriginal(app, jpeg, originalName)
                        uri = Photos.save(app, result, name)
                    }
                    framed?.let { uri = Photos.save(app, it, framedName) }
                    val seen = framed ?: result ?: Photos.decode(jpeg, 960)
                    shot = Shot(original, uri, stock, ThumbnailUtils.extractThumbnail(seen, 480, 480))
                }
            } catch (e: OutOfMemoryError) {
                error = "Not enough memory. Try a smaller size."
            } catch (e: Exception) {
                error = e.message ?: "Could not develop the photo"
            }
            main.post {
                pending--
                shot?.let { latest = it }
                onChange?.invoke(error)
            }
        }
    }
}

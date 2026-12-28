package com.sobbify.filmforge

import android.content.Context
import android.graphics.Bitmap
import android.media.ThumbnailUtils
import android.net.Uri
import android.os.Handler
import android.os.Looper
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

    /** Call on the main thread. */
    fun develop(context: Context, jpeg: ByteArray, stock: Stock, longSide: Int, style: Style) {
        val app = context.applicationContext
        pending++
        onChange?.invoke(null)
        worker.execute {
            var error: String? = null
            var shot: Shot? = null
            try {
                val stamp = Photos.stamp()
                if (stock.index < 0 && style.neutral) {
                    // Original: the camera's own file, at full size and never re-encoded.
                    val uri = Photos.saveJpeg(app, jpeg, Photos.newName(stock.id, stamp))
                    shot = Shot(uri, uri, stock, ThumbnailUtils.extractThumbnail(Photos.decode(jpeg, 960), 480, 480))
                } else {
                val original = Photos.saveOriginal(app, jpeg, Photos.newName("original", stamp))
                // Without a film the picture keeps the camera's full size.
                val source = Photos.decode(jpeg, if (stock.index < 0) 8192 else longSide)
                // The camera has already metered the shot, so the result matches the viewfinder.
                val developed = Film.develop(source, stock, FilmSettings(autoExposure = false))
                val result = if (stock.autoWhiteBalance || !style.neutral) {
                    Film.finish(developed, style.finishing(stock.autoWhiteBalance))
                } else {
                    developed.bitmap
                }
                val uri = Photos.save(app, result, Photos.newName(stock.id, stamp))
                shot = Shot(original, uri, stock, ThumbnailUtils.extractThumbnail(result, 480, 480))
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

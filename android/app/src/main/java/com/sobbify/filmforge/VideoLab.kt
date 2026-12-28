package com.sobbify.filmforge

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.widget.Toast
import java.util.concurrent.Executors

/** Develops clips one at a time, and keeps going with the screen off. */
object VideoLab {
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var cancel = false

    var pending = 0
        private set
    /** What to show while working, or null when idle. */
    var status: String? = null
        private set
    var onChange: (() -> Unit)? = null

    fun cancelAll() {
        cancel = true
    }

    /** Call on the main thread. */
    fun develop(context: Context, source: Uri, stock: Stock, look: VideoLook) {
        val app = context.applicationContext
        if (pending == 0) cancel = false
        pending++
        status = "Developing video"
        onChange?.invoke()
        // Without the service the work still runs, only less safely in the background.
        runCatching { app.startForegroundService(Intent(app, VideoService::class.java)) }
        worker.execute {
            val lock = app.getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "filmforge:video")
            var message: String? = null
            try {
                lock.acquire(6 * 60 * 60 * 1000L)
                val began = SystemClock.elapsedRealtime()
                var shown = -1
                val saved = VideoFrames.develop(app, source, stock, look, { cancel }) { done ->
                    val percent = (done * 100).toInt()
                    if (percent != shown) {
                        shown = percent
                        val spent = (SystemClock.elapsedRealtime() - began) / 1000
                        val left = if (percent < 3) "" else {
                            val seconds = spent * (100 - percent) / percent
                            if (seconds < 90) ", ${seconds}s left" else ", ${seconds / 60} min left"
                        }
                        main.post {
                            status = "Developing video $percent%$left"
                            onChange?.invoke()
                        }
                    }
                }
                if (saved != null) message = "Video saved to Movies/FilmForge"
            } catch (e: OutOfMemoryError) {
                message = "Not enough memory for this video"
            } catch (e: Exception) {
                message = e.message ?: "Could not develop the video"
            } finally {
                if (lock.isHeld) lock.release()
            }
            main.post {
                pending--
                if (pending == 0) {
                    status = null
                    VideoService.running?.stopSelf()
                }
                message?.let { Toast.makeText(app, it, Toast.LENGTH_LONG).show() }
                onChange?.invoke()
            }
        }
    }
}

/** Holds the app in the foreground while a clip develops. */
class VideoService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel("video", "Video developing", NotificationManager.IMPORTANCE_LOW))
        val notice = Notification.Builder(this, "video")
            .setSmallIcon(R.drawable.ic_film)
            .setContentTitle("Developing your video")
            .setOngoing(true)
            .build()
        runCatching { startForeground(1, notice) }.onFailure { stopSelf() }
        running = this
        // The work may already be over. Stopping is only safe once in the foreground.
        if (VideoLab.pending == 0) stopSelf()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running = null
        super.onDestroy()
    }

    companion object {
        var running: VideoService? = null
            private set
    }
}

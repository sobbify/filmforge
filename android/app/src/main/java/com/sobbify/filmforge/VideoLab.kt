package com.sobbify.filmforge

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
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
        VideoNotices.show(app, -1, "Starting")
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
                            VideoNotices.show(app, percent, "$percent%$left")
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
                VideoNotices.finish(app, message, pending == 0)
                onChange?.invoke()
            }
        }
    }
}

/** The notifications: progress while a clip develops, then one when it is ready. */
object VideoNotices {
    const val PROGRESS = 1
    private const val DONE = 2
    const val CANCEL = "com.sobbify.filmforge.CANCEL_VIDEO"

    private fun manager(context: Context): NotificationManager {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("video", "Video progress", NotificationManager.IMPORTANCE_LOW))
        manager.createNotificationChannel(NotificationChannel("ready", "Video ready", NotificationManager.IMPORTANCE_DEFAULT))
        return manager
    }

    private fun open(context: Context, screen: Class<*>) = PendingIntent.getActivity(
        context, screen.name.hashCode(),
        Intent(context, screen).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE,
    )

    /** [percent] below zero shows a bar with no amount. */
    fun progress(context: Context, percent: Int, detail: String): Notification {
        manager(context)
        val cancel = PendingIntent.getService(
            context, 0, Intent(context, VideoService::class.java).setAction(CANCEL), PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = Notification.Builder(context, "video")
            .setSmallIcon(R.drawable.ic_film)
            .setContentTitle("Developing your video")
            .setContentText(detail)
            .setProgress(100, percent.coerceAtLeast(0), percent < 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open(context, CameraActivity::class.java))
            .addAction(Notification.Action.Builder(null as Icon?, "Cancel", cancel).build())
        // Without this Android may wait ten seconds before showing it.
        if (Build.VERSION.SDK_INT >= 31) builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        return builder.build()
    }

    fun show(context: Context, percent: Int, detail: String) =
        manager(context).notify(PROGRESS, progress(context, percent, detail))

    /** Removes the progress and, when there is something to say, reports how it ended. */
    fun finish(context: Context, message: String?, idle: Boolean) {
        val manager = manager(context)
        if (idle) manager.cancel(PROGRESS)
        if (message == null) return
        manager.notify(DONE, Notification.Builder(context, "ready")
            .setSmallIcon(R.drawable.ic_film)
            .setContentTitle(message)
            .setContentIntent(open(context, GalleryActivity::class.java))
            .setAutoCancel(true)
            .build())
    }
}

/** Holds the app in the foreground while a clip develops. */
class VideoService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == VideoNotices.CANCEL) {
            VideoLab.cancelAll()
            if (VideoLab.pending == 0) stopSelf()
            return START_NOT_STICKY
        }
        runCatching { startForeground(VideoNotices.PROGRESS, VideoNotices.progress(this, -1, "Starting")) }
            .onFailure { stopSelf() }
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

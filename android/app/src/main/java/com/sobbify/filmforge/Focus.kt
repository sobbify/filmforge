package com.sobbify.filmforge

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.provider.Settings
import java.io.File
import java.util.concurrent.Executors

/**
 * No distractions: for an hour pictures cannot be opened, and new shots wait in a folder private
 * to the app, which no gallery or other app can read. They are published when the hour is over.
 */
object Focus {
    private const val LENGTH = 60 * 60 * 1000L
    private val worker = Executors.newSingleThreadExecutor()

    private fun prefs(context: Context) = context.getSharedPreferences("focus", Context.MODE_PRIVATE)

    private fun boot(context: Context) = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0)

    /** Milliseconds left, 0 when not running. Changing the phone's clock does not shorten it. */
    fun remaining(context: Context): Long {
        val p = prefs(context)
        val until = p.getLong("until", 0)
        if (until == 0L) return 0
        val left = if (p.getInt("boot", -1) == boot(context)) {
            LENGTH - (SystemClock.elapsedRealtime() - p.getLong("started", 0))
        } else {
            until - System.currentTimeMillis()
        }
        return left.coerceIn(0, LENGTH)
    }

    fun active(context: Context) = remaining(context) > 0

    fun start(context: Context) {
        if (active(context)) return
        prefs(context).edit()
            .putLong("until", System.currentTimeMillis() + LENGTH)
            .putLong("started", SystemClock.elapsedRealtime())
            .putInt("boot", boot(context))
            .commit()
        val wake = PendingIntent.getBroadcast(
            context, 0, Intent(context, FocusOver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        // Inexact, so it needs no permission. Opening the app releases them too.
        context.getSystemService(AlarmManager::class.java)
            .set(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + LENGTH + 1000, wake)
    }

    private fun folder(context: Context) = File(context.noBackupFilesDir, "staging")

    fun waiting(context: Context) = folder(context).listFiles { f -> f.name.endsWith(".jpg") }?.size ?: 0

    /** Holds a finished picture, or a camera original, until the hour is over. */
    fun stage(context: Context, name: String, original: Boolean, write: (java.io.OutputStream) -> Unit) {
        val into = if (original) File(folder(context), "originals") else folder(context)
        into.mkdirs()
        val part = File(into, "$name.part")
        part.outputStream().use(write)
        check(part.renameTo(File(into, name))) { "Could not keep the picture" }
    }

    /** Publishes everything held, once the hour is over. */
    fun release(context: Context, done: () -> Unit = {}) {
        val app = context.applicationContext
        worker.execute {
            if (!active(app)) {
                val root = folder(app)
                for ((from, original) in listOf(File(root, "originals") to true, root to false)) {
                    for (file in from.listFiles { f -> f.name.endsWith(".jpg") }.orEmpty().sortedBy { it.name }) {
                        // A picture that cannot be published stays put and is tried again.
                        runCatching {
                            val bytes = file.readBytes()
                            if (original) Photos.saveOriginal(app, bytes, file.name) else Photos.saveJpeg(app, bytes, file.name)
                            file.delete()
                        }
                    }
                }
            }
            done()
        }
    }
}

class FocusOver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        Focus.release(context) { pending.finish() }
    }
}

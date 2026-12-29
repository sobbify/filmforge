package com.sobbify.filmforge

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.util.Size
import android.view.Gravity
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.FrameLayout
import android.widget.VideoView
import com.sobbify.filmforge.Ui.dp
import com.sobbify.filmforge.Ui.icon
import com.sobbify.filmforge.Ui.label
import com.sobbify.filmforge.Ui.mono
import com.sobbify.filmforge.Ui.serif
import com.sobbify.filmforge.Ui.rounded
import com.sobbify.filmforge.Ui.setContentInsideBars

/** Every FilmForge picture. Tap to view, long press to select several, then delete. */
class GalleryActivity : Activity() {
    private var items = listOf<Uri>()
    private val selected = LinkedHashSet<Uri>()
    private var viewing: Uri? = null

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        if (viewing != null) {
            viewing = null
            show()
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    override fun onResume() {
        super.onResume()
        // Reached from a notification, say: the lock holds here too.
        if (Focus.active(this)) {
            android.widget.Toast.makeText(this, "No distractions is on. Pictures open later.", android.widget.Toast.LENGTH_SHORT).show()
            return finish()
        }
        reload()
        Focus.release(this) { runOnUiThread { if (!isFinishing) reload() } }
    }

    private fun reload() {
        val found = Photos.finished(this)
        items = found
        selected.retainAll(found.toSet())
        if (viewing !in found) viewing = null
        show()
    }

    private fun show() {
        val screen = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val open = viewing
        // Back on the left, the title beside it, actions in the top right corner.
        fun header(title: String, vararg actions: View) = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), 0, dp(8), 0)
            addView(icon(R.drawable.ic_back, "Back") { if (viewing != null) { viewing = null; show() } else finish() })
            addView(label(title, 28f).apply { typeface = serif(); setPadding(dp(8), 0, 0, 0) },
                LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            actions.forEach { addView(it) }
        }
        if (open != null) {
            screen.addView(header(""), LinearLayout.LayoutParams(MATCH_PARENT, dp(64)))
            val video = Photos.isVideo(open)
            val picture: View = if (video) {
                VideoView(this).apply {
                    setVideoURI(open)
                    setOnPreparedListener { it.isLooping = true; start() }
                    setOnClickListener { if (isPlaying) pause() else start() }
                }
            } else {
                ZoomView(this).apply { runCatching { setImageBitmap(Photos.decode(context, open, 3072)) } }
            }
            screen.addView(FrameLayout(this).apply {
                addView(picture, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER))
            }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            val dock = LinearLayout(this).apply {
                background = rounded(Ui.SURFACE, 40)
                setPadding(dp(8), dp(4), dp(8), dp(4))
                fun action(name: String, res: Int, run: () -> Unit) = addView(
                    Ui.Tile(context, res, name).apply { minimumWidth = 0; setOnClickListener { run() } },
                    LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f),
                )
                if (!video) action("Edit", R.drawable.ic_edit) { startActivity(Intent(context, EditorActivity::class.java).setData(open)) }
                action("Share", R.drawable.ic_share) {
                    val send = Intent(Intent.ACTION_SEND).setType(if (video) "video/*" else "image/*").putExtra(Intent.EXTRA_STREAM, open)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    startActivity(Intent.createChooser(send, "Share"))
                }
                action("Delete", R.drawable.ic_delete) { confirm(listOf(open)) }
            }
            screen.addView(dock, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                setMargins(dp(24), dp(12), dp(24), dp(12))
            })
        } else {
            val actions = ArrayList<View>()
            if (selected.isNotEmpty()) {
                actions.add(label("${selected.size}", 14f, Ui.ACCENT).apply { typeface = mono() })
                actions.add(icon(R.drawable.ic_delete, "Delete selected") { confirm(selected.toList()) })
            }
            actions.add(icon(R.drawable.ic_open, "Import a photo") {
                startActivity(Intent(this, EditorActivity::class.java))
            })
            screen.addView(header("Gallery", *actions.toTypedArray()), LinearLayout.LayoutParams(MATCH_PARENT, dp(72)))
            if (items.isEmpty()) {
                screen.addView(label("Nothing here yet.", 22f, Ui.MUTED).apply {
                    typeface = serif()
                    gravity = Gravity.CENTER
                }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            } else {
                val grid = GridView(this).apply {
                    numColumns = 3
                    horizontalSpacing = dp(6)
                    verticalSpacing = dp(6)
                    setPadding(dp(8), 0, dp(8), dp(8))
                    clipToPadding = false
                    adapter = Thumbs()
                    setOnItemClickListener { _, _, i, _ ->
                        if (selected.isEmpty()) viewing = items[i] else toggle(items[i])
                        show()
                    }
                    setOnItemLongClickListener { _, _, i, _ -> toggle(items[i]); show(); true }
                }
                screen.addView(grid, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            }
        }
        setContentInsideBars(screen)
    }

    private fun toggle(uri: Uri) {
        if (!selected.remove(uri)) selected.add(uri)
    }

    private fun confirm(uris: List<Uri>) {
        // Android 11+ shows its own confirmation, which also covers files from an earlier install.
        if (Build.VERSION.SDK_INT >= 30) {
            val request = MediaStore.createDeleteRequest(contentResolver, uris)
            startIntentSenderForResult(request.intentSender, 1, null, 0, 0, 0)
            return
        }
        AlertDialog.Builder(this).setMessage("Delete ${uris.size} item(s)?")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Delete") { _, _ ->
                uris.forEach { runCatching { contentResolver.delete(it, null, null) } }
                reload()
            }.show()
    }

    private inner class Thumbs : BaseAdapter() {
        override fun getCount() = items.size
        override fun getItem(i: Int) = items[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun getView(i: Int, old: android.view.View?, parent: ViewGroup): ImageView {
            val view = old as? ImageView ?: ImageView(this@GalleryActivity).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                layoutParams = AbsListView.LayoutParams(MATCH_PARENT, dp(140))
                background = rounded(Ui.SURFACE, 16)
                clipToOutline = true
            }
            view.setImageBitmap(runCatching { contentResolver.loadThumbnail(items[i], Size(300, 300), null) }.getOrNull())
            view.contentDescription = if (Photos.isVideo(items[i])) "Video" else "Photo"
            val chosen = items[i] in selected
            view.alpha = if (chosen) 0.55f else 1f
            view.foreground = when {
                chosen -> GradientDrawable().apply {
                    cornerRadius = dp(16).toFloat()
                    setStroke(dp(3), Ui.ACCENT)
                }
                // A red dot marks the videos.
                Photos.isVideo(items[i]) -> android.graphics.drawable.LayerDrawable(arrayOf(Ui.circle(Ui.ACCENT))).apply {
                    setLayerSize(0, dp(10), dp(10))
                    setLayerGravity(0, Gravity.BOTTOM or Gravity.END)
                    setLayerInset(0, 0, 0, dp(10), dp(10))
                }
                else -> null
            }
            return view
        }
    }
}

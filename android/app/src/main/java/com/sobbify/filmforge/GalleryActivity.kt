package com.sobbify.filmforge

import android.app.Activity
import android.app.AlertDialog
import android.content.ContentUris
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
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import com.sobbify.filmforge.Ui.dp
import com.sobbify.filmforge.Ui.icon
import com.sobbify.filmforge.Ui.label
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
        reload()
    }

    private fun reload() {
        val base = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val found = ArrayList<Uri>()
        contentResolver.query(base, arrayOf(MediaStore.Images.Media._ID),
            "${MediaStore.Images.Media.RELATIVE_PATH} LIKE ? AND ${MediaStore.Images.Media.RELATIVE_PATH} NOT LIKE ?",
            arrayOf("Pictures/FilmForge%", "%Originals%"), // only finished pictures
            "${MediaStore.Images.Media.DATE_ADDED} DESC")?.use {
            while (it.moveToNext()) found.add(ContentUris.withAppendedId(base, it.getLong(0)))
        }
        items = found
        selected.retainAll(found.toSet())
        if (viewing !in found) viewing = null
        show()
    }

    private fun show() {
        val screen = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val open = viewing
        fun header(title: String, action: View?) = FrameLayout(this).apply {
            setPadding(dp(8), 0, dp(8), 0)
            addView(icon(R.drawable.ic_back, "Back") { if (viewing != null) { viewing = null; show() } else finish() },
                FrameLayout.LayoutParams(dp(48), dp(48), Gravity.START or Gravity.CENTER_VERTICAL))
            addView(label(title, 20f).apply { typeface = Typeface.SERIF },
                FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
            action?.let { addView(it, FrameLayout.LayoutParams(WRAP_CONTENT, dp(48), Gravity.END or Gravity.CENTER_VERTICAL)) }
        }
        if (open != null) {
            screen.addView(header("", null), LinearLayout.LayoutParams(MATCH_PARENT, dp(64)))
            val picture = ImageView(this)
            runCatching { picture.setImageBitmap(Photos.decode(this, open, 3072)) }
            picture.zoomable()
            screen.addView(picture, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            val dock = LinearLayout(this).apply {
                background = rounded(Ui.SURFACE, 40)
                setPadding(dp(8), dp(4), dp(8), dp(4))
                fun action(name: String, res: Int, run: () -> Unit) = addView(
                    Ui.Tile(context, res, name).apply { minimumWidth = 0; setOnClickListener { run() } },
                    LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f),
                )
                action("Edit", R.drawable.ic_edit) { startActivity(Intent(context, EditorActivity::class.java).setData(open)) }
                action("Share", R.drawable.ic_share) {
                    val send = Intent(Intent.ACTION_SEND).setType("image/*").putExtra(Intent.EXTRA_STREAM, open)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    startActivity(Intent.createChooser(send, "Share photo"))
                }
                action("Delete", R.drawable.ic_delete) { confirm(listOf(open)) }
            }
            screen.addView(dock, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                setMargins(dp(24), dp(12), dp(24), dp(12))
            })
        } else {
            val delete = if (selected.isEmpty()) null else LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(label("${selected.size}", 15f, Ui.ACCENT))
                addView(icon(R.drawable.ic_delete, "Delete selected") { confirm(selected.toList()) })
            }
            screen.addView(header("Gallery", delete), LinearLayout.LayoutParams(MATCH_PARENT, dp(64)))
            if (items.isEmpty()) {
                screen.addView(label("No photos yet.", 22f, Ui.MUTED).apply {
                    typeface = Typeface.SERIF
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
        AlertDialog.Builder(this).setMessage("Delete ${uris.size} photo(s)?")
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
            val chosen = items[i] in selected
            view.alpha = if (chosen) 0.55f else 1f
            view.foreground = if (!chosen) null else GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setStroke(dp(3), Ui.ACCENT)
            }
            return view
        }
    }
}

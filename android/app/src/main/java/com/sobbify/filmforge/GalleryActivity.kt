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
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import com.sobbify.filmforge.Ui.dp
import com.sobbify.filmforge.Ui.icon
import com.sobbify.filmforge.Ui.label
import com.sobbify.filmforge.Ui.row
import com.sobbify.filmforge.Ui.setContentInsideBars

/** Every FilmForge picture. Tap to view, long press to select several, then delete. */
class GalleryActivity : Activity() {
    private var items = listOf<Uri>()
    private val selected = LinkedHashSet<Uri>()
    private var viewing: Uri? = null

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
        if (open != null) {
            screen.addView(row(
                icon(R.drawable.ic_back, "Back") { viewing = null; show() },
                icon(R.drawable.ic_edit, "Edit") { startActivity(Intent(this, EditorActivity::class.java).setData(open)) },
                icon(R.drawable.ic_share, "Share") {
                    val send = Intent(Intent.ACTION_SEND).setType("image/*").putExtra(Intent.EXTRA_STREAM, open)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    startActivity(Intent.createChooser(send, "Share photo"))
                },
                icon(R.drawable.ic_delete, "Delete") { confirm(listOf(open)) },
            ))
            val picture = ImageView(this)
            runCatching { picture.setImageBitmap(Photos.decode(this, open, 3072)) }
            picture.zoomable()
            screen.addView(picture, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        } else {
            screen.addView(row(
                icon(R.drawable.ic_back, "Back") { finish() },
                icon(R.drawable.ic_delete, "Delete selected") { if (selected.isNotEmpty()) confirm(selected.toList()) }
                    .apply { text = if (selected.isEmpty()) "" else " ${selected.size}" },
            ))
            if (items.isEmpty()) screen.addView(label("No photos yet.", 15f))
            val grid = GridView(this).apply {
                numColumns = 3
                horizontalSpacing = dp(3)
                verticalSpacing = dp(3)
                adapter = Thumbs()
                setOnItemClickListener { _, _, i, _ ->
                    if (selected.isEmpty()) viewing = items[i] else toggle(items[i])
                    show()
                }
                setOnItemLongClickListener { _, _, i, _ -> toggle(items[i]); show(); true }
            }
            screen.addView(grid, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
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
                layoutParams = AbsListView.LayoutParams(MATCH_PARENT, dp(124))
            }
            view.setImageBitmap(runCatching { contentResolver.loadThumbnail(items[i], Size(300, 300), null) }.getOrNull())
            view.alpha = if (items[i] in selected) 0.35f else 1f
            return view
        }
    }
}

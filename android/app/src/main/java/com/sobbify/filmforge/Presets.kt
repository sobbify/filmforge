package com.sobbify.filmforge

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.ThumbnailUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.sobbify.filmforge.Ui.chip
import com.sobbify.filmforge.Ui.dp
import com.sobbify.filmforge.Ui.label
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/** Full-screen stock chooser: one card per film, with numbered colour swatches underneath. */
@SuppressLint("ClickableViewAccessibility")
fun Activity.showPresets(sample: Bitmap, current: Int, pick: (Stock) -> Unit) {
    val dialog = Dialog(this, android.R.style.Theme_Black_NoTitleBar)
    val wide = resources.displayMetrics.widthPixels
    val card = (wide * 0.8f).roundToInt()
    val step = card + dp(12)
    var index = current
    val cards = LinearLayout(this).apply { setPadding((wide - card) / 2, 0, (wide - card) / 2, 0) }
    val swatches = LinearLayout(this).apply { setPadding(wide / 2 - dp(32), 0, wide / 2 - dp(32), 0) }
    val strip = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(swatches) }
    val pager = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(cards) }

    fun mark(i: Int) {
        index = i
        for (k in 0 until swatches.childCount) swatches.getChildAt(k).alpha = if (k == i) 1f else 0.45f
        strip.smoothScrollTo(i * dp(72), 0)
    }
    fun go(i: Int) {
        mark(i.coerceIn(0, Film.stocks.size - 1))
        pager.smoothScrollTo(index * step, 0)
    }
    pager.setOnTouchListener { _, e ->
        if (e.actionMasked == MotionEvent.ACTION_UP) {
            val at = pager.scrollX.toFloat() / step
            // A short flick is enough to move one card.
            val next = if (at > index + 0.12f) maxOf(index + 1, at.roundToInt())
                else if (at < index - 0.12f) minOf(index - 1, at.roundToInt()) else index
            pager.post { go(next) }
        }
        false
    }

    val pictures = ArrayList<ImageView>()
    val tiles = ArrayList<View>()
    Film.stocks.forEachIndexed { i, stock ->
        val picture = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        pictures.add(picture)
        val face = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(20))
            background = GradientDrawable().apply { cornerRadius = dp(24).toFloat(); setColor(Color.rgb(242, 242, 242)) }
            addView(picture, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(label(stock.name, 28f, Color.BLACK).apply { typeface = android.graphics.Typeface.SERIF; setPadding(0, dp(16), 0, 0) })
            addView(label(stock.descriptor, 13f, Color.DKGRAY))
            contentDescription = "Use " + stock.name
            setOnClickListener { pick(stock); dialog.dismiss() }
        }
        cards.addView(face, LinearLayout.LayoutParams(card, MATCH_PARENT).apply { marginEnd = dp(12) })
        val tile = label("P ${i + 1}", 12f).apply {
            gravity = Gravity.BOTTOM
            setPadding(dp(8), 0, 0, dp(6))
            contentDescription = stock.name
            setOnClickListener { go(i) }
        }
        tiles.add(tile)
        swatches.addView(tile, LinearLayout.LayoutParams(dp(64), dp(56)).apply { marginEnd = dp(8) })
    }

    val screen = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        fitsSystemWindows = true
        setBackgroundColor(Color.BLACK)
        addView(label("Film", 16f).apply { gravity = Gravity.CENTER; setPadding(0, dp(16), 0, dp(12)) })
        addView(pager, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        addView(strip, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(16) })
        addView(chip("\u2715") { dialog.dismiss() }.apply { contentDescription = "Close" },
            LinearLayout.LayoutParams(dp(56), dp(56)).apply { setMargins(0, dp(12), 0, dp(12)) })
    }
    dialog.setContentView(screen)
    dialog.show()
    pager.post { pager.scrollTo(current * step, 0); mark(current) }

    val worker = Executors.newSingleThreadExecutor()
    val small = ThumbnailUtils.extractThumbnail(sample, 300, 400)
    worker.execute {
        for (stock in Film.stocks) {
            val look = runCatching { Film.develop(small, stock, FilmSettings(grain = 0f)).bitmap }.getOrNull() ?: continue
            val colour = Bitmap.createScaledBitmap(look, 1, 1, true).getPixel(0, 0)
            runOnUiThread {
                pictures[stock.index].setImageBitmap(look)
                tiles[stock.index].background = GradientDrawable().apply { cornerRadius = dp(6).toFloat(); setColor(colour) }
            }
        }
    }
    worker.shutdown()
}

/** Sky, skin, leaves and shade, for when there is no photo yet. */
fun sampleScene(): Bitmap {
    val bitmap = Bitmap.createBitmap(300, 400, Bitmap.Config.ARGB_8888)
    val colours = intArrayOf(0xFF8FBDEB.toInt(), 0xFFF2E6D0.toInt(), 0xFFC98F72.toInt(), 0xFF4F7A45.toInt(), 0xFF2A2422.toInt())
    android.graphics.Canvas(bitmap).drawPaint(android.graphics.Paint().apply {
        shader = android.graphics.LinearGradient(0f, 0f, 120f, 400f, colours, null, android.graphics.Shader.TileMode.CLAMP)
    })
    return bitmap
}

package com.sobbify.filmforge

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.graphics.Bitmap
import android.graphics.Color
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
import com.sobbify.filmforge.Ui.dp
import com.sobbify.filmforge.Ui.icon
import com.sobbify.filmforge.Ui.keepInsideBars
import com.sobbify.filmforge.Ui.label
import com.sobbify.filmforge.Ui.mono
import com.sobbify.filmforge.Ui.serif
import com.sobbify.filmforge.Ui.ripple
import com.sobbify.filmforge.Ui.rounded
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/** Full-screen stock chooser: one card per film, with numbered colour swatches underneath. */
@SuppressLint("ClickableViewAccessibility")
fun Activity.showPresets(sample: Bitmap, current: Int, open: () -> Unit, pick: (Stock) -> Unit) {
    val dialog = Dialog(this, android.R.style.Theme_Black_NoTitleBar)
    val wide = resources.displayMetrics.widthPixels
    val card = (wide * 0.81f).roundToInt()
    val step = card + dp(12)
    var index = current
    val cards = LinearLayout(this).apply { setPadding((wide - card) / 2, 0, (wide - card) / 2, 0) }
    val swatches = LinearLayout(this).apply { setPadding(wide / 2 - dp(30), 0, wide / 2 - dp(30), 0) }
    val strip = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(swatches) }
    val pager = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(cards) }

    fun mark(i: Int) {
        index = i
        for (k in 0 until swatches.childCount) {
            val tile = swatches.getChildAt(k)
            val chosen = k == i
            tile.foreground = if (chosen) rounded(Color.TRANSPARENT, 6, Color.WHITE) else null
            tile.layoutParams = tile.layoutParams.apply { height = dp(if (chosen) 68 else 56) }
        }
        strip.smoothScrollTo(i * dp(68), 0)
    }
    fun go(i: Int) {
        mark(i.coerceIn(0, Film.choices.size - 1))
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
    val colours = ArrayList<View>()
    Film.choices.forEachIndexed { i, stock ->
        val picture = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = rounded(Color.rgb(222, 222, 222), 4)
            clipToOutline = true
        }
        pictures.add(picture)
        val face = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(24), dp(18), dp(18))
            background = ripple(rounded(Ui.PAPER, 28))
            addView(picture, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(label(stock.name, 30f, Ui.INK).apply { typeface = serif(); maxLines = 1; setPadding(0, dp(20), 0, 0) })
            addView(label(stock.descriptor, 14f, Ui.INK).apply { maxLines = 2; setPadding(0, dp(8), 0, 0) })
            addView(label(String.format("%02d / %02d", i + 1, Film.choices.size), 12f, Color.DKGRAY).apply {
                typeface = mono()
                setPadding(0, dp(16), 0, 0)
            })
            contentDescription = "Use " + stock.name
            setOnClickListener { pick(stock); dialog.dismiss() }
        }
        cards.addView(face, LinearLayout.LayoutParams(card, MATCH_PARENT).apply { marginEnd = dp(12) })
        // A swatch: the stock's average colour over a numbered label.
        val colour = View(this).apply { setBackgroundColor(Ui.RAISED) }
        colours.add(colour)
        val number = label(String.format("%02d", i + 1), 11f, Ui.INK).apply {
            typeface = mono()
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), 0, 0, 0)
            setBackgroundColor(Color.rgb(200, 200, 200))
        }
        val tile = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(Color.TRANSPARENT, 6)
            clipToOutline = true
            contentDescription = stock.name
            setOnClickListener { go(i) }
            addView(colour, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(number, LinearLayout.LayoutParams(MATCH_PARENT, dp(22)))
        }
        swatches.addView(tile, LinearLayout.LayoutParams(dp(60), dp(56)).apply { marginEnd = dp(8) })
    }

    // Title on the left; open and close together in the top right.
    val header = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(24), 0, dp(8), 0)
        addView(label("Films", 28f).apply { typeface = serif() }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        addView(icon(R.drawable.ic_open, "Open a photo") { dialog.dismiss(); open() })
        addView(icon(R.drawable.ic_close, "Close") { dialog.dismiss() })
    }
    val screen = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        keepInsideBars()
        addView(header, LinearLayout.LayoutParams(MATCH_PARENT, dp(64)))
        addView(pager, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        addView(strip, LinearLayout.LayoutParams(MATCH_PARENT, dp(72)).apply { topMargin = dp(20); bottomMargin = dp(20) })
    }
    dialog.setContentView(screen)
    dialog.show()
    pager.post { pager.scrollTo(current * step, 0); mark(current) }

    val worker = Executors.newSingleThreadExecutor()
    val small = ThumbnailUtils.extractThumbnail(sample, 300, 400)
    worker.execute {
        for ((at, stock) in Film.choices.withIndex()) {
            val look = runCatching { Film.develop(small, stock, FilmSettings(grain = 0f)).bitmap }.getOrNull() ?: continue
            val colour = Bitmap.createScaledBitmap(look, 1, 1, true).getPixel(0, 0)
            runOnUiThread {
                pictures[at].setImageBitmap(look)
                colours[at].setBackgroundColor(colour)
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

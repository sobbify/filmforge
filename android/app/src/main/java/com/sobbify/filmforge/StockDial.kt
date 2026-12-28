package com.sobbify.filmforge

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.media.ThumbnailUtils
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.OverScroller
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * A dial of film stocks: swipe or tap, and the one in the middle is chosen. Each circle shows
 * [sample] developed in that stock.
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class StockDial(context: Context, sample: Bitmap?, start: Int, private val chosen: (Stock) -> Unit) : View(context) {
    private val stocks = Film.stocks
    private val density = resources.displayMetrics.density
    private val gap = 68 * density
    private val looks = arrayOfNulls<Bitmap>(stocks.size)
    private val scroller = OverScroller(context)
    private var offset = start * gap
    private var index = start
    private var settling = false
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Ui.TEXT
        textSize = 13 * density
        textAlign = Paint.Align.CENTER
        typeface = Typeface.MONOSPACE
        letterSpacing = 0.15f
    }

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean {
            scroller.forceFinished(true)
            return true
        }

        override fun onScroll(first: MotionEvent?, e: MotionEvent, dx: Float, dy: Float): Boolean {
            parent.requestDisallowInterceptTouchEvent(true)
            move(offset + dx)
            return true
        }

        override fun onFling(first: MotionEvent?, e: MotionEvent, vx: Float, vy: Float): Boolean {
            settle(offset - vx * 0.12f)
            return true
        }

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            settle(offset + e.x - width / 2f)
            return true
        }
    })

    init {
        contentDescription = "Film stock " + stocks[start].name
        val source = ThumbnailUtils.extractThumbnail(sample ?: scene(), 96, 96)
        val worker = Executors.newSingleThreadExecutor()
        worker.execute {
            stocks.forEachIndexed { i, stock ->
                runCatching { looks[i] = Film.develop(source, stock, FilmSettings(grain = 0f)).bitmap }
                postInvalidate()
            }
        }
        worker.shutdown()
    }

    /** Sky, skin, leaves and shade, for when there is no photo yet. */
    private fun scene(): Bitmap {
        val bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        val colours = intArrayOf(0xFF8FBDEB.toInt(), 0xFFF2E6D0.toInt(), 0xFFC98F72.toInt(), 0xFF4F7A45.toInt(), 0xFF2A2422.toInt())
        Canvas(bitmap).drawPaint(Paint().apply {
            shader = LinearGradient(0f, 0f, 40f, 96f, colours, null, Shader.TileMode.CLAMP)
        })
        return bitmap
    }

    fun select(next: Int) = settle(next * gap)

    private fun move(to: Float) {
        offset = to.coerceIn(0f, (stocks.size - 1) * gap)
        val now = (offset / gap).roundToInt()
        if (now != index) {
            index = now
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
        invalidate()
    }

    private fun settle(to: Float) {
        val target = (to / gap).roundToInt().coerceIn(0, stocks.size - 1) * gap
        scroller.startScroll(offset.roundToInt(), 0, (target - offset).roundToInt(), 0, 220)
        settling = true
        invalidate()
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            move(scroller.currX.toFloat())
            postInvalidateOnAnimation()
        } else if (settling) {
            settling = false
            move((offset / gap).roundToInt() * gap)
            contentDescription = "Film stock " + stocks[index].name
            chosen(stocks[index])
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val used = gestures.onTouchEvent(event)
        // A slow drag ends without a fling, so snap it here.
        if (event.actionMasked == MotionEvent.ACTION_UP && scroller.isFinished) settle(offset)
        return used || super.onTouchEvent(event)
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) =
        setMeasuredDimension(MeasureSpec.getSize(widthSpec), (100 * density).roundToInt())

    override fun onDraw(canvas: Canvas) {
        canvas.drawText(stocks[index].name.uppercase(), width / 2f, 16 * density, text)
        val cy = 62 * density
        for (i in stocks.indices) {
            val x = width / 2f + i * gap - offset
            if (x < -gap || x > width + gap) continue
            val near = (1 - abs(x - width / 2f) / gap).coerceIn(0f, 1f)
            val radius = (22 + 9 * near) * density
            val look = looks[i]
            paint.style = Paint.Style.FILL
            paint.color = Color.rgb(34, 34, 34)
            if (look != null) {
                paint.shader = BitmapShader(look, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                    setLocalMatrix(Matrix().apply {
                        setScale(2 * radius / look.width, 2 * radius / look.height)
                        postTranslate(x - radius, cy - radius)
                    })
                }
                paint.color = Color.WHITE
            }
            canvas.drawCircle(x, cy, radius, paint)
            paint.shader = null
        }
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2 * density
        paint.color = Ui.TEXT
        canvas.drawCircle(width / 2f, cy, 34 * density, paint)
        paint.style = Paint.Style.FILL
        paint.color = Ui.ACCENT
        canvas.drawCircle(width / 2f, 25 * density, 2.5f * density, paint)
    }
}

package com.sobbify.filmforge

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import com.sobbify.filmforge.Ui.dp
import java.nio.ByteBuffer

/** A colour cast and strength laid over any film. Each value runs from -1 to 1; zero changes nothing. */
data class Style(val warmth: Float = 0f, val tint: Float = 0f, val colour: Float = 0f) {
    val neutral get() = warmth == 0f && tint == 0f && colour == 0f

    /** The same finishing the editor uses, so the viewfinder and the saved picture agree. */
    fun finishing(autoWhiteBalance: Boolean = false) = Finishing(
        autoWhiteBalance = autoWhiteBalance, temperature = warmth * 60, tint = tint * 50, saturation = colour * 60,
    )

    fun apply(picture: Bitmap, stock: Stock): Bitmap =
        if (neutral) picture else Film.finish(Developed(picture, stock, FilmSettings(), 0f), finishing())

    /** A viewfinder colour table with this style run over it. */
    fun apply(table: ByteArray, stock: Stock): ByteArray {
        if (neutral) return table
        val size = Film.LUT_SIZE
        val picture = Bitmap.createBitmap(size * size, size, Bitmap.Config.ARGB_8888)
        picture.copyPixelsFromBuffer(ByteBuffer.wrap(table))
        val out = ByteArray(table.size)
        apply(picture, stock).copyPixelsToBuffer(ByteBuffer.wrap(out))
        return out
    }

    companion object {
        /** The table that changes nothing, for styling the camera's own colours. */
        fun identity(): ByteArray {
            val size = Film.LUT_SIZE
            val out = ByteArray(size * size * size * 4)
            for (g in 0 until size) for (b in 0 until size) for (r in 0 until size) {
                val at = (g * size * size + b * size + r) * 4
                out[at] = (r * 255 / (size - 1)).toByte()
                out[at + 1] = (g * 255 / (size - 1)).toByte()
                out[at + 2] = (b * 255 / (size - 1)).toByte()
                out[at + 3] = -1
            }
            return out
        }
    }
}

/**
 * A square of dots to drag over: left to right goes from cool to warm, bottom to top from
 * green to magenta. Double tap returns to the middle.
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class StylePad(context: Context, private var warmth: Float, private var tint: Float,
               private val changed: (Float, Float) -> Unit) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val across = Paint()
    private val down = Paint()
    private val inset = context.dp(16).toFloat()

    private val taps = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onDoubleTap(e: MotionEvent): Boolean {
            move(0f, 0f)
            return true
        }
    })

    init {
        contentDescription = "Colour pad. Across for warmth, up and down for tint."
    }

    override fun onSizeChanged(w: Int, h: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(w, h, oldWidth, oldHeight)
        across.shader = LinearGradient(0f, 0f, w.toFloat(), 0f,
            Color.argb(150, 70, 140, 255), Color.argb(150, 255, 160, 50), Shader.TileMode.CLAMP)
        down.shader = LinearGradient(0f, 0f, 0f, h.toFloat(),
            Color.argb(110, 255, 60, 170), Color.argb(110, 60, 220, 120), Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val round = context.dp(22).toFloat()
        canvas.drawRoundRect(0f, 0f, w, h, round, round, across)
        canvas.drawRoundRect(0f, 0f, w, h, round, round, down)
        paint.style = Paint.Style.FILL
        paint.color = Color.argb(130, 255, 255, 255)
        for (i in 0..10) for (j in 0..10) {
            val middle = i == 5 || j == 5
            canvas.drawCircle(inset + (w - 2 * inset) * i / 10, inset + (h - 2 * inset) * j / 10,
                context.dp(if (middle) 2 else 1).toFloat(), paint)
        }
        val x = inset + (w - 2 * inset) * (warmth + 1) / 2
        val y = inset + (h - 2 * inset) * (1 - tint) / 2
        paint.color = Color.WHITE
        canvas.drawCircle(x, y, context.dp(13).toFloat(), paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = context.dp(1).toFloat()
        paint.color = Color.argb(90, 0, 0, 0)
        canvas.drawCircle(x, y, context.dp(13).toFloat(), paint)
    }

    private fun move(toWarmth: Float, toTint: Float) {
        warmth = toWarmth
        tint = toTint
        invalidate()
        changed(warmth, tint)
    }

    /** Snaps to nothing near the middle, so it is easy to get back to neutral. */
    private fun snapped(v: Float) = v.coerceIn(-1f, 1f).let { if (it > -0.07f && it < 0.07f) 0f else it }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        parent.requestDisallowInterceptTouchEvent(true)
        if (taps.onTouchEvent(event) && event.actionMasked != MotionEvent.ACTION_DOWN) return true
        if (event.actionMasked == MotionEvent.ACTION_MOVE) {
            move(snapped((event.x - inset) / (width - 2 * inset) * 2 - 1),
                snapped(1 - (event.y - inset) / (height - 2 * inset) * 2))
        }
        return true
    }
}

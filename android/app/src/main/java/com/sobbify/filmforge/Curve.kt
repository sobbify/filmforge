package com.sobbify.filmforge

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import kotlin.math.roundToInt

/** A tone curve through five evenly spaced points, each 0..1. */
object Curve {
    val IDENTITY = listOf(0f, 0.25f, 0.5f, 0.75f, 1f)

    fun at(p: List<Float>, x: Float): Float {
        val i = (x * 4).toInt().coerceIn(0, 3)
        val t = x * 4 - i
        val a = p[maxOf(i - 1, 0)]
        val b = p[i]
        val c = p[i + 1]
        val d = p[minOf(i + 2, 4)]
        val v = b + 0.5f * t * (c - a + t * (2 * a - 5 * b + 4 * c - d + t * (3 * (b - c) + d - a)))
        return v.coerceIn(0f, 1f)
    }

    fun apply(source: Bitmap, p: List<Float>): Bitmap {
        if (p == IDENTITY) return source
        val lut = IntArray(256) { (at(p, it / 255f) * 255).roundToInt() }
        return remap(source, lut, lut, lut)
    }

    fun remap(source: Bitmap, r: IntArray, g: IntArray, b: IntArray): Bitmap {
        val out = source.copy(Bitmap.Config.ARGB_8888, true)
        val row = IntArray(out.width)
        for (y in 0 until out.height) {
            out.getPixels(row, 0, out.width, 0, y, out.width, 1)
            for (i in row.indices) {
                val c = row[i]
                row[i] = Color.argb(Color.alpha(c), r[Color.red(c)], g[Color.green(c)], b[Color.blue(c)])
            }
            out.setPixels(row, 0, out.width, 0, y, out.width, 1)
        }
        return out
    }
}

/** Changes made to the photo before the film sees it, each -1..1. */
data class Prep(val warmth: Float = 0f, val shadows: Float = 0f, val highlights: Float = 0f,
                val autoWb: Boolean = false) {
    /** Gains that pull the average of the unclipped pixels toward grey, held back so sunsets stay warm. */
    private fun greyWorld(source: Bitmap): FloatArray {
        val small = Bitmap.createScaledBitmap(source, 64, 64, true)
        val pixels = IntArray(64 * 64)
        small.getPixels(pixels, 0, 64, 0, 0, 64, 64)
        val sum = DoubleArray(3)
        for (c in pixels) {
            val rgb = intArrayOf(Color.red(c), Color.green(c), Color.blue(c))
            if (rgb.all { it in 8..247 }) for (k in 0..2) sum[k] += rgb[k].toDouble()
        }
        if (sum.any { it == 0.0 }) return floatArrayOf(1f, 1f, 1f)
        val grey = sum.average()
        return FloatArray(3) { Math.pow(grey / sum[it], 0.7).toFloat().coerceIn(0.8f, 1.25f) }
    }

    fun apply(source: Bitmap): Bitmap {
        if (this == Prep()) return source
        fun lut(gain: Float) = IntArray(256) {
            val v = it / 255f
            val toned = v + 0.25f * shadows * (1 - v) * (1 - v) * (1 - v) + 0.25f * highlights * v * v * v
            (toned * gain).coerceIn(0f, 1f).times(255).roundToInt()
        }
        val wb = if (autoWb) greyWorld(source) else floatArrayOf(1f, 1f, 1f)
        return Curve.remap(source, lut(wb[0] * (1 + 0.15f * warmth)), lut(wb[1]), lut(wb[2] * (1 - 0.15f * warmth)))
    }
}

@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class CurveView(context: Context, start: List<Float>, private val changed: (List<Float>) -> Unit) : View(context) {
    private val points = start.toMutableList()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var held = 0
    private val density = resources.displayMetrics.density
    private val pad = 16 * density

    override fun onDraw(canvas: Canvas) {
        val w = width - 2 * pad
        val h = height - 2 * pad
        paint.color = Color.rgb(46, 46, 46)
        paint.strokeWidth = density
        for (i in 0..4) {
            canvas.drawLine(pad + w * i / 4, pad, pad + w * i / 4, pad + h, paint)
            canvas.drawLine(pad, pad + h * i / 4, pad + w, pad + h * i / 4, paint)
        }
        paint.color = Color.WHITE
        paint.strokeWidth = 2 * density
        paint.strokeCap = Paint.Cap.ROUND
        for (i in 0 until 64) {
            canvas.drawLine(pad + w * i / 64, pad + h * (1 - Curve.at(points, i / 64f)),
                pad + w * (i + 1) / 64, pad + h * (1 - Curve.at(points, (i + 1) / 64f)), paint)
        }
        points.forEachIndexed { i, v ->
            paint.color = if (i == held) Ui.ACCENT else Color.WHITE
            canvas.drawCircle(pad + w * i / 4, pad + h * (1 - v), 6 * density, paint)
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        parent.requestDisallowInterceptTouchEvent(true)
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            held = ((e.x - pad) / (width - 2 * pad) * 4).roundToInt().coerceIn(0, 4)
        }
        points[held] = (1 - (e.y - pad) / (height - 2 * pad)).coerceIn(0f, 1f)
        invalidate()
        if (e.actionMasked == MotionEvent.ACTION_UP) changed(points.toList())
        return true
    }
}

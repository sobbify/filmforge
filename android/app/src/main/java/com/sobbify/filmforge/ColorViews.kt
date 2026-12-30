package com.sobbify.filmforge

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import com.sobbify.filmforge.Ui.dp
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

fun hueColour(hue: Float, saturation: Float = 0.8f, value: Float = 0.95f): Int {
    val c = ColorTools.rgbOf((hue % 360 + 360) % 360, saturation, value)
    return Color.rgb((c[0] * 255).toInt(), (c[1] * 255).toInt(), (c[2] * 255).toInt())
}

/**
 * A slider whose track shows what it does. Drag sideways from anywhere on it, so a touch never
 * makes the value jump. Double tap puts it back.
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class ToneSlider(
    context: Context,
    private val name: String,
    private val low: Float,
    private val high: Float,
    private var value: Float,
    private val rest: Float,
    private val track: IntArray,
    private val changed: (Float) -> Unit,
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var downX = 0f
    private var downY = 0f
    private var from = 0f
    private var dragging = false
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val taps = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDoubleTap(e: MotionEvent): Boolean {
            set(rest)
            return true
        }
    })

    init {
        contentDescription = name
    }

    private fun dpf(v: Int) = context.dp(v).toFloat()

    override fun onMeasure(widthSpec: Int, heightSpec: Int) =
        setMeasuredDimension(MeasureSpec.getSize(widthSpec), context.dp(52))

    private fun set(next: Float) {
        var v = next.coerceIn(low, high)
        // A small catch at the resting place, felt as well as seen.
        if (abs(v - rest) < (high - low) * 0.015f) v = rest
        if (v == value) return
        if (v == rest) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        value = v
        changed(v)
        invalidate()
    }

    private fun reading(): String {
        // Wide ranges are degrees; the rest read as Lightroom's -100 to 100.
        if (high - low > 10) return "${value.roundToInt()}°"
        val n = (value * 100).roundToInt()
        return if (low < 0 && n > 0) "+$n" else "$n"
    }

    override fun onDraw(canvas: Canvas) {
        val left = dpf(20)
        val right = width - dpf(20)
        val line = dpf(36)
        paint.shader = null
        paint.textSize = dpf(13)
        paint.typeface = Typeface.DEFAULT
        paint.color = if (value == rest) Ui.MUTED else Ui.TEXT
        paint.textAlign = Paint.Align.LEFT
        canvas.drawText(name, left, dpf(18), paint)
        paint.textAlign = Paint.Align.RIGHT
        paint.typeface = Typeface.MONOSPACE
        canvas.drawText(reading(), right, dpf(18), paint)
        paint.shader = LinearGradient(left, 0f, right, 0f, track, null, Shader.TileMode.CLAMP)
        paint.strokeWidth = dpf(4)
        paint.strokeCap = Paint.Cap.ROUND
        canvas.drawLine(left, line, right, line, paint)
        paint.shader = null
        fun x(v: Float) = left + (right - left) * (v - low) / (high - low)
        paint.color = Ui.MUTED
        canvas.drawCircle(x(rest), line, dpf(2), paint)
        paint.color = Ui.TEXT
        canvas.drawCircle(x(value), line, dpf(9), paint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        taps.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                from = value
                dragging = false
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - downX
                // Only a sideways drag is ours; up and down belongs to the list.
                if (!dragging && abs(dx) > slop && abs(dx) > abs(event.y - downY)) {
                    dragging = true
                    parent.requestDisallowInterceptTouchEvent(true)
                }
                if (dragging) set(from + dx / (width - dpf(40)) * (high - low))
            }
        }
        return true
    }
}

/** A grading wheel: the angle is the hue, the distance from the middle is the strength. */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class ColorWheel(
    context: Context,
    private var hue: Float,
    private var strength: Float,
    private val changed: (Float, Float) -> Unit,
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val taps = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDoubleTap(e: MotionEvent): Boolean {
            set(hue, 0f)
            return true
        }
    })

    private val radius get() = min(width, height) / 2f - context.dp(10)

    private fun set(h: Float, s: Float) {
        hue = h
        strength = s
        changed(h, s)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        paint.style = Paint.Style.FILL
        paint.shader = SweepGradient(cx, cy, IntArray(13) { hueColour(it * 30f) }, null)
        canvas.drawCircle(cx, cy, radius, paint)
        paint.shader = RadialGradient(cx, cy, radius.coerceAtLeast(1f), Color.rgb(60, 60, 60), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        canvas.drawCircle(cx, cy, radius, paint)
        paint.shader = null
        val turn = Math.toRadians(hue.toDouble()).toFloat()
        val x = cx + cos(turn) * strength * radius
        val y = cy + sin(turn) * strength * radius
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = context.dp(1).toFloat()
        paint.color = Color.argb(140, 255, 255, 255)
        canvas.drawLine(cx, cy, x, y, paint)
        paint.strokeWidth = context.dp(3).toFloat()
        paint.color = Color.WHITE
        canvas.drawCircle(x, y, context.dp(8).toFloat(), paint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        parent.requestDisallowInterceptTouchEvent(true)
        taps.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_MOVE) {
            val dx = event.x - width / 2f
            val dy = event.y - height / 2f
            val s = (hypot(dx, dy) / radius).coerceAtMost(1f)
            val h = (Math.toDegrees(atan2(dy, dx).toDouble()).toFloat() + 360) % 360
            set(h, if (s < 0.06f) 0f else s)
        }
        return true
    }
}

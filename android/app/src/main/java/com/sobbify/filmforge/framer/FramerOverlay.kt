package com.sobbify.filmforge.framer

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import com.sobbify.filmforge.Ui
import com.sobbify.filmforge.Ui.dp
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** Thin marks over the viewfinder: the subject, the suggested frame and which way to move. */
class FramerOverlay(context: Context) : View(context) {
    private var state = FramerState()
    private var outlines = true
    private var familiar = false
    private var demonstrate = false
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val shade = Paint().apply { color = Color.argb(110, 0, 0, 0) }
    private val outside = Path()
    /** Where the marker and ring are drawn: they glide to their places. */
    private var eased: FloatArray? = null

    fun show(next: FramerState, settings: FramerSettings, knows: Boolean, demo: Boolean) {
        state = next
        outlines = settings.outlines
        familiar = knows
        demonstrate = demo
        invalidate()
    }

    private fun rect(b: Box) = Upright.toView(b, state.degrees).let {
        RectF(it.left * width, it.top * height, it.right * width, it.bottom * height)
    }

    override fun onDraw(canvas: Canvas) {
        val unit = context.dp(1).toFloat()
        val subject = state.subject
        if (outlines && subject != null) {
            corners(canvas, rect(subject.box), Color.argb(200, 255, 255, 255), unit * 1.5f)
            subject.face?.let {
                line.color = Color.argb(140, 255, 255, 255)
                line.strokeWidth = unit
                canvas.drawOval(rect(it), line)
            }
            for (other in state.others.take(3)) corners(canvas, rect(other.box), Color.argb(90, 255, 255, 255), unit)
        }

        // Once a topic is familiar, the frame is only shown when asked for.
        // One thing at a time: the guided target replaces the suggested frame.
        val crop = state.crop?.takeIf { state.guidance == null }?.takeIf { state.locked || demonstrate || !familiar }
        if (crop != null && crop != Box.FULL) {
            val r = rect(crop)
            outside.reset()
            outside.fillType = Path.FillType.EVEN_ODD
            outside.addRect(0f, 0f, width.toFloat(), height.toFloat(), Path.Direction.CW)
            outside.addRect(r, Path.Direction.CW)
            canvas.drawPath(outside, shade)
            line.color = if (state.locked) Ui.ACCENT else Color.argb(220, 255, 255, 255)
            line.strokeWidth = unit * if (state.locked) 2f else 1f
            canvas.drawRect(r, line)
        }

        // Auto level: a reference line that shows the slope being taken out of the copy.
        if (state.tilt != 0f) {
            val turn = Math.toRadians(-state.tilt.toDouble() + state.degrees).toFloat()
            val half = width * 0.18f
            line.color = Ui.ACCENT
            line.strokeWidth = unit * 1.5f
            canvas.drawLine(width / 2f - cos(turn) * half, height / 2f - sin(turn) * half,
                width / 2f + cos(turn) * half, height / 2f + sin(turn) * half, line)
        }

        // Leading lines, each with a soft dark edge so that it reads on bright scenes.
        for (l in state.lines) {
            val x1 = Upright.toViewX(l.x1, l.y1, state.degrees) * width
            val y1 = Upright.toViewY(l.x1, l.y1, state.degrees) * height
            val x2 = Upright.toViewX(l.x2, l.y2, state.degrees) * width
            val y2 = Upright.toViewY(l.x2, l.y2, state.degrees) * height
            line.color = Color.argb(90, 0, 0, 0)
            line.strokeWidth = unit * 4
            canvas.drawLine(x1, y1, x2, y2, line)
            line.color = Ui.ACCENT
            line.strokeWidth = unit * 2
            canvas.drawLine(x1, y1, x2, y2, line)
        }

        val g = state.guidance
        if (g == null) eased = null else {
            fun at(x: Float, y: Float) = Upright.toViewX(x, y, state.degrees) * width to
                Upright.toViewY(x, y, state.degrees) * height
            // Faint thirds, so the placement makes sense.
            line.color = Color.argb(55, 255, 255, 255)
            line.strokeWidth = unit
            for (t in 1..2) {
                canvas.drawLine(width * t / 3f, 0f, width * t / 3f, height.toFloat(), line)
                canvas.drawLine(0f, height * t / 3f, width.toFloat(), height * t / 3f, line)
            }
            val (tx, ty) = at(g.target.first, g.target.second)
            val (ax, ay) = at(g.anchor.first, g.anchor.second)
            val goal = floatArrayOf(ax, ay, tx, ty)
            val now = eased ?: goal.copyOf().also { eased = it }
            var moving = false
            for (i in 0..3) {
                now[i] += (goal[i] - now[i]) * 0.3f
                if (kotlin.math.abs(goal[i] - now[i]) > 1f) moving = true
            }
            val locked = g.step != Step.AIM
            line.color = if (locked) Ui.ACCENT else Color.argb(220, 255, 255, 255)
            line.strokeWidth = unit * if (locked) 3f else 1.5f
            // The ring closes in as the marker arrives.
            val away = hypot(now[0] - now[2], now[1] - now[3])
            canvas.drawCircle(now[2], now[3], unit * 18 + minOf(away * 0.08f, unit * 14), line)
            canvas.drawCircle(now[0], now[1], unit * 6, line)
            if (moving) postInvalidateOnAnimation()
        }

        val tip = state.tip
        if (tip != null && subject != null && state.guidance == null && demonstrate &&
            hypot(tip.moveX, tip.moveY) > 0.04f) {
            val face = subject.face ?: subject.box
            val x = face.cx
            val y = face.cy
            val x2 = (x + tip.moveX).coerceIn(0.03f, 0.97f)
            val y2 = (y + tip.moveY).coerceIn(0.03f, 0.97f)
            val ax = Upright.toViewX(x, y, state.degrees) * width
            val ay = Upright.toViewY(x, y, state.degrees) * height
            val bx = Upright.toViewX(x2, y2, state.degrees) * width
            val by = Upright.toViewY(x2, y2, state.degrees) * height
            line.color = Ui.ACCENT
            line.strokeWidth = unit * 2
            canvas.drawLine(ax, ay, bx, by, line)
            val angle = atan2(by - ay, bx - ax)
            for (side in listOf(-0.5f, 0.5f)) {
                canvas.drawLine(bx, by, bx - cos(angle + side) * unit * 12, by - sin(angle + side) * unit * 12, line)
            }
            canvas.drawCircle(bx, by, unit * 16, line)
        }
    }

    private fun corners(canvas: Canvas, r: RectF, color: Int, width: Float) {
        line.color = color
        line.strokeWidth = width
        val l = minOf(context.dp(16).toFloat(), r.width() / 3, r.height() / 3)
        for ((x, dx) in listOf(r.left to l, r.right to -l)) for ((y, dy) in listOf(r.top to l, r.bottom to -l)) {
            canvas.drawLine(x, y, x + dx, y, line)
            canvas.drawLine(x, y, x, y + dy, line)
        }
    }
}

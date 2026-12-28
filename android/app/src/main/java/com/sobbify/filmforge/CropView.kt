package com.sobbify.filmforge

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import com.sobbify.filmforge.Ui.dp
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

/** A picture with a crop frame: drag a corner to resize it, or inside to move it. */
class CropView(context: Context, private val onCrop: (Crop) -> Unit) : View(context) {
    private var image: Bitmap? = null
    private var crop = Crop()
    /** width / height in pixels, or null for any shape. */
    private var aspect: Float? = null

    private val bounds = RectF()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private var corner: Corner? = null
    private var moving = false
    private var lastX = 0f
    private var lastY = 0f

    fun show(bitmap: Bitmap, crop: Crop, aspect: Float?) {
        image = bitmap
        this.crop = crop
        this.aspect = aspect
        invalidate()
    }

    private fun frame() = RectF(
        bounds.left + crop.left * bounds.width(), bounds.top + crop.top * bounds.height(),
        bounds.left + crop.right * bounds.width(), bounds.top + crop.bottom * bounds.height(),
    )

    override fun onDraw(canvas: Canvas) {
        val bitmap = image ?: return
        val margin = context.dp(18).toFloat()
        val scale = min((width - 2 * margin) / bitmap.width, (height - 2 * margin) / bitmap.height)
        val w = bitmap.width * scale
        val h = bitmap.height * scale
        bounds.set((width - w) / 2, (height - h) / 2, (width + w) / 2, (height + h) / 2)
        paint.style = Paint.Style.FILL
        canvas.drawBitmap(bitmap, null, bounds, paint)

        val f = frame()
        paint.color = Color.argb(160, 0, 0, 0)
        canvas.drawRect(bounds.left, bounds.top, bounds.right, f.top, paint)
        canvas.drawRect(bounds.left, f.bottom, bounds.right, bounds.bottom, paint)
        canvas.drawRect(bounds.left, f.top, f.left, f.bottom, paint)
        canvas.drawRect(f.right, f.top, bounds.right, f.bottom, paint)

        paint.style = Paint.Style.STROKE
        paint.color = Color.argb(120, 255, 255, 255)
        paint.strokeWidth = context.dp(1).toFloat()
        for (i in 1..2) {
            canvas.drawLine(f.left + f.width() * i / 3, f.top, f.left + f.width() * i / 3, f.bottom, paint)
            canvas.drawLine(f.left, f.top + f.height() * i / 3, f.right, f.top + f.height() * i / 3, paint)
        }
        paint.color = Color.WHITE
        paint.strokeWidth = context.dp(1).toFloat()
        canvas.drawRect(f, paint)
        // Thick white brackets on the corners and a short bar on each side.
        paint.strokeWidth = context.dp(4).toFloat()
        paint.strokeCap = Paint.Cap.ROUND
        val arm = context.dp(20).toFloat()
        for (x in floatArrayOf(f.left, f.right)) for (y in floatArrayOf(f.top, f.bottom)) {
            canvas.drawLine(x, y, x + if (x == f.left) arm else -arm, y, paint)
            canvas.drawLine(x, y, x, y + if (y == f.top) arm else -arm, paint)
        }
        for (y in floatArrayOf(f.top, f.bottom)) canvas.drawLine(f.centerX() - arm / 2, y, f.centerX() + arm / 2, y, paint)
        for (x in floatArrayOf(f.left, f.right)) canvas.drawLine(x, f.centerY() - arm / 2, x, f.centerY() + arm / 2, paint)
        paint.strokeCap = Paint.Cap.BUTT
        paint.style = Paint.Style.FILL
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val bitmap = image ?: return false
        if (bounds.width() <= 0) return false
        val f = frame()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent.requestDisallowInterceptTouchEvent(true)
                val reach = context.dp(32).toFloat()
                corner = Corner.entries.minByOrNull { distance(f, it, event) }?.takeIf { distance(f, it, event) < reach }
                moving = corner == null && f.contains(event.x, event.y)
                lastX = event.x
                lastY = event.y
            }
            MotionEvent.ACTION_MOVE -> {
                val held = corner
                if (held != null) {
                    val relative = aspect?.let { it * bitmap.height / bitmap.width }
                    val x = (event.x - bounds.left) / bounds.width()
                    val y = (event.y - bounds.top) / bounds.height()
                    crop = CropMath.drag(crop, held, x, y, relative)
                } else if (moving) {
                    crop = CropMath.move(crop, (event.x - lastX) / bounds.width(), (event.y - lastY) / bounds.height())
                }
                lastX = event.x
                lastY = event.y
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (corner != null || moving) onCrop(crop)
                corner = null
                moving = false
            }
        }
        return true
    }

    private fun distance(f: RectF, corner: Corner, event: MotionEvent): Float {
        val x = if (corner == Corner.TOP_LEFT || corner == Corner.BOTTOM_LEFT) f.left else f.right
        val y = if (corner == Corner.TOP_LEFT || corner == Corner.TOP_RIGHT) f.top else f.bottom
        return hypot(abs(event.x - x), abs(event.y - y))
    }
}

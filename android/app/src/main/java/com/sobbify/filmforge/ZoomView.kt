package com.sobbify.filmforge

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Matrix
import android.graphics.drawable.Drawable
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.ViewConfiguration
import android.widget.ImageView
import kotlin.math.abs
import kotlin.math.min

/**
 * A photo that zooms about the fingers. Pinch or double tap to zoom, drag to move, and hold
 * still to report [onHold]. The picture never leaves a gap it could fill.
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class ZoomView(context: Context) : ImageView(context) {
    var onHold: (Boolean) -> Unit = {}

    private var zoom = 1f
    private var left0 = 0f
    private var top0 = 0f
    private var shownWidth = 0
    private var shownHeight = 0
    private var downX = 0f
    private var downY = 0f
    private var holding = false
    private var glide: ValueAnimator? = null
    private val slop = ViewConfiguration.get(context).scaledTouchSlop

    private val startHold = Runnable {
        holding = true
        onHold(true)
    }

    private val pinch = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            zoomTo(zoom * detector.scaleFactor, detector.focusX, detector.focusY)
            return true
        }
    }).apply { isQuickScaleEnabled = false }

    private val taps = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true

        override fun onScroll(first: MotionEvent?, now: MotionEvent, dx: Float, dy: Float): Boolean {
            left0 -= dx
            top0 -= dy
            place()
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            val target = if (zoom > 1.05f) 1f else 3f
            val x = e.x
            val y = e.y
            glide?.cancel()
            glide = ValueAnimator.ofFloat(zoom, target).apply {
                duration = 220
                addUpdateListener { zoomTo(it.animatedValue as Float, x, y) }
                start()
            }
            return true
        }
    }).apply { setIsLongpressEnabled(false) }

    init {
        scaleType = ScaleType.MATRIX
    }

    /** Back to showing the whole picture. */
    fun fit() {
        zoom = 1f
        place()
    }

    /** Scales by keeping the point under ([x], [y]) where it is. */
    private fun zoomTo(value: Float, x: Float, y: Float) {
        val next = value.coerceIn(1f, MAX_ZOOM)
        val by = next / zoom
        left0 = x - (x - left0) * by
        top0 = y - (y - top0) * by
        zoom = next
        place()
    }

    private fun place() {
        val picture = drawable ?: return
        if (width == 0 || height == 0 || shownWidth <= 0 || shownHeight <= 0) return
        val scale = zoom * min(width.toFloat() / picture.intrinsicWidth, height.toFloat() / picture.intrinsicHeight)
        val w = picture.intrinsicWidth * scale
        val h = picture.intrinsicHeight * scale
        left0 = if (w <= width) (width - w) / 2 else left0.coerceIn(width - w, 0f)
        top0 = if (h <= height) (height - h) / 2 else top0.coerceIn(height - h, 0f)
        imageMatrix = Matrix().apply {
            setScale(scale, scale)
            postTranslate(left0, top0)
        }
    }

    // A new render of the same picture keeps the zoom; a picture of another size starts fitted.
    override fun setImageDrawable(picture: Drawable?) {
        super.setImageDrawable(picture)
        if (picture == null) return
        if (picture.intrinsicWidth != shownWidth || picture.intrinsicHeight != shownHeight) {
            shownWidth = picture.intrinsicWidth
            shownHeight = picture.intrinsicHeight
            zoom = 1f
        }
        place()
    }

    override fun onSizeChanged(w: Int, h: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(w, h, oldWidth, oldHeight)
        zoom = 1f
        place()
    }

    private fun endHold() {
        removeCallbacks(startHold)
        if (holding) onHold(false)
        holding = false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent.requestDisallowInterceptTouchEvent(true)
                glide?.cancel()
                downX = event.x
                downY = event.y
                postDelayed(startHold, 260)
            }
            MotionEvent.ACTION_MOVE ->
                if (!holding && (abs(event.x - downX) > slop || abs(event.y - downY) > slop)) removeCallbacks(startHold)
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> endHold()
        }
        pinch.onTouchEvent(event)
        taps.onTouchEvent(event)
        return true
    }

    private companion object {
        const val MAX_ZOOM = 8f
    }
}

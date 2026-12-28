package com.sobbify.filmforge

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View

/** Pinch to zoom and drag to pan. [hold] reports a finger held on the unzoomed picture. */
@SuppressLint("ClickableViewAccessibility")
fun View.zoomable(hold: (Boolean) -> Unit = {}) {
    var x = 0f
    var y = 0f
    val pinch = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            scaleX = (scaleX * d.scaleFactor).coerceIn(1f, 8f)
            scaleY = scaleX
            if (scaleX == 1f) { translationX = 0f; translationY = 0f }
            return true
        }
    })
    setOnTouchListener { _, e ->
        pinch.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { x = e.rawX; y = e.rawY; if (scaleX == 1f) hold(true) }
            MotionEvent.ACTION_POINTER_DOWN -> hold(false)
            MotionEvent.ACTION_MOVE -> {
                if (e.pointerCount == 1 && scaleX > 1f) {
                    val mx = width * (scaleX - 1) / 2
                    val my = height * (scaleY - 1) / 2
                    translationX = (translationX + e.rawX - x).coerceIn(-mx, mx)
                    translationY = (translationY + e.rawY - y).coerceIn(-my, my)
                }
                x = e.rawX; y = e.rawY
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> hold(false)
        }
        true
    }
}

package com.sobbify.filmforge

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** A crop in fractions of the picture, 0..1. */
data class Crop(val left: Float = 0f, val top: Float = 0f, val right: Float = 1f, val bottom: Float = 1f) {
    val width get() = right - left
    val height get() = bottom - top
    val isFull get() = left <= 0f && top <= 0f && right >= 1f && bottom >= 1f
}

/** Applied in this order: quarter turns, mirror, straighten, crop. */
data class Geometry(
    val quarterTurns: Int = 0,
    val mirrored: Boolean = false,
    val straighten: Float = 0f,
    val crop: Crop = Crop(),
)

enum class Corner { TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT }

object CropMath {
    private const val MIN_SIZE = 0.1f

    /**
     * How much of a width x height picture stays, per side, after turning it by [degrees] and
     * trimming to the largest rectangle of the same shape that has no empty corners.
     */
    fun straightenScale(width: Int, height: Int, degrees: Float): Float {
        val a = Math.toRadians(abs(degrees).toDouble())
        val ratio = max(width, height).toDouble() / min(width, height)
        return (1.0 / (cos(a) + ratio * sin(a))).toFloat()
    }

    /** The largest centred crop with the given width / height in pixels. */
    fun centred(imageWidth: Int, imageHeight: Int, aspect: Float): Crop {
        val relative = aspect * imageHeight / imageWidth // width / height in fraction units
        val w = if (relative >= 1f) 1f else relative
        val h = if (relative >= 1f) 1f / relative else 1f
        return Crop((1 - w) / 2, (1 - h) / 2, (1 + w) / 2, (1 + h) / 2)
    }

    fun move(crop: Crop, dx: Float, dy: Float): Crop {
        val x = dx.coerceIn(-crop.left, 1 - crop.right)
        val y = dy.coerceIn(-crop.top, 1 - crop.bottom)
        return Crop(crop.left + x, crop.top + y, crop.right + x, crop.bottom + y)
    }

    /**
     * Drags one corner to (x, y) with the opposite corner held still. [relativeAspect] is
     * width / height in fraction units; null leaves the shape free.
     */
    fun drag(crop: Crop, corner: Corner, x: Float, y: Float, relativeAspect: Float?): Crop {
        val left = corner == Corner.TOP_LEFT || corner == Corner.BOTTOM_LEFT
        val top = corner == Corner.TOP_LEFT || corner == Corner.TOP_RIGHT
        val anchorX = if (left) crop.right else crop.left
        val anchorY = if (top) crop.bottom else crop.top
        val roomX = if (left) anchorX else 1 - anchorX
        val roomY = if (top) anchorY else 1 - anchorY
        var w = (if (left) anchorX - x else x - anchorX).coerceIn(min(MIN_SIZE, roomX), roomX)
        var h = (if (top) anchorY - y else y - anchorY).coerceIn(min(MIN_SIZE, roomY), roomY)
        if (relativeAspect != null) {
            w = min(max(w, h * relativeAspect), min(roomX, roomY * relativeAspect))
            h = w / relativeAspect
        }
        val newLeft = if (left) anchorX - w else anchorX
        val newTop = if (top) anchorY - h else anchorY
        return Crop(newLeft, newTop, newLeft + w, newTop + h)
    }
}

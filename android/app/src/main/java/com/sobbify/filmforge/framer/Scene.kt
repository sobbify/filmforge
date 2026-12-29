package com.sobbify.filmforge.framer

import kotlin.math.max
import kotlin.math.min

/*
 * Plain data shared by the models and the composition engine. Nothing in this file, Analysis,
 * Composer or Coach touches Android, so they can be tested on any JVM.
 *
 * Coordinates are fractions of the picture as the photographer sees it: 0,0 is top left of the
 * upright photo, whichever way the phone is held.
 */

data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = right - left
    val height get() = bottom - top
    val area get() = max(0f, width) * max(0f, height)
    val cx get() = (left + right) / 2
    val cy get() = (top + bottom) / 2

    fun overlap(o: Box) =
        max(0f, min(right, o.right) - max(left, o.left)) * max(0f, min(bottom, o.bottom) - max(top, o.top))

    fun iou(o: Box): Float {
        val both = overlap(o)
        val all = area + o.area - both
        return if (all <= 0f) 0f else both / all
    }

    fun clamped() = Box(left.coerceIn(0f, 1f), top.coerceIn(0f, 1f), right.coerceIn(0f, 1f), bottom.coerceIn(0f, 1f))

    fun towards(o: Box, t: Float) = Box(
        left + (o.left - left) * t, top + (o.top - top) * t,
        right + (o.right - right) * t, bottom + (o.bottom - bottom) * t,
    )

    companion object {
        val FULL = Box(0f, 0f, 1f, 1f)
    }
}

enum class Kind { PERSON, ANIMAL, OBJECT, SHAPE }

/** [facing] is -1 (towards the left edge) to 1 (towards the right), 0 when straight on or unknown. */
data class Subject(
    val box: Box,
    val kind: Kind,
    val name: String,
    val score: Float,
    val face: Box? = null,
    val facing: Float = 0f,
)

/** An upright picture in ARGB. The buffer is reused between frames. */
class Picture(val width: Int, val height: Int, val pixels: IntArray)

/** How much each cell of a size x size grid stands out, 0..1. */
class Saliency(val size: Int, val values: FloatArray) {
    fun at(x: Float, y: Float) =
        values[(y * size).toInt().coerceIn(0, size - 1) * size + (x * size).toInt().coerceIn(0, size - 1)]
}

/** The replaceable part that looks at pixels. Calls are slow and come from one thread. */
interface VisionModel {
    /** People, animals and everyday objects. */
    fun detect(picture: Picture): List<Subject>

    /** What stands out, for subjects the detector has no name for. Null if unsupported. */
    fun saliency(picture: Picture): Saliency?

    fun close()
}

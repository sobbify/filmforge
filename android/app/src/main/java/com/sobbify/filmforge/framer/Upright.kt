package com.sobbify.filmforge.framer

/**
 * Converts between the portrait viewfinder and the picture as the photographer sees it, when the
 * phone is turned [degrees] clockwise from portrait. All values are fractions.
 */
object Upright {
    fun toViewX(x: Float, y: Float, degrees: Int) = when (degrees) {
        90 -> y
        180 -> 1 - x
        270 -> 1 - y
        else -> x
    }

    fun toViewY(x: Float, y: Float, degrees: Int) = when (degrees) {
        90 -> 1 - x
        180 -> 1 - y
        270 -> x
        else -> y
    }

    fun fromView(x: Float, y: Float, degrees: Int): Pair<Float, Float> = when (degrees) {
        90 -> (1 - y) to x
        180 -> (1 - x) to (1 - y)
        270 -> y to (1 - x)
        else -> x to y
    }

    fun toView(b: Box, degrees: Int): Box {
        val x1 = toViewX(b.left, b.top, degrees)
        val y1 = toViewY(b.left, b.top, degrees)
        val x2 = toViewX(b.right, b.bottom, degrees)
        val y2 = toViewY(b.right, b.bottom, degrees)
        return Box(minOf(x1, x2), minOf(y1, y2), maxOf(x1, x2), maxOf(y1, y2))
    }
}

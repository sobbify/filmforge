package com.sobbify.filmforge

import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GeometryTest {
    private fun Crop.inside() = left >= -1e-4f && top >= -1e-4f && right <= 1.0001f && bottom <= 1.0001f &&
        width > 0 && height > 0

    @Test
    fun straightenedCropHasNoEmptyCorners() {
        for ((w, h) in listOf(4000 to 3000, 3000 to 4000, 1000 to 1000)) for (degrees in -45..45) {
            val s = CropMath.straightenScale(w, h, degrees.toFloat())
            val a = Math.toRadians(kotlin.math.abs(degrees).toDouble())
            assertTrue(s * w * cos(a) + s * h * sin(a) <= w + 0.01)
            assertTrue(s * w * sin(a) + s * h * cos(a) <= h + 0.01)
        }
    }

    @Test
    fun centredCropHasTheAskedShape() {
        for ((w, h) in listOf(4000 to 3000, 3000 to 4000)) for (aspect in listOf(1f, 0.8f, 16f / 9, 9f / 16)) {
            val crop = CropMath.centred(w, h, aspect)
            assertTrue(crop.inside())
            assertEquals(aspect, crop.width * w / (crop.height * h), 0.001f)
        }
    }

    @Test
    fun draggingAndMovingStayInside() {
        val start = Crop(0.2f, 0.2f, 0.8f, 0.8f)
        for (corner in Corner.entries) for (x in listOf(-1f, 0f, 0.5f, 1f, 2f)) for (y in listOf(-1f, 0.5f, 2f)) {
            assertTrue(CropMath.drag(start, corner, x, y, null).inside())
            val locked = CropMath.drag(start, corner, x, y, 1.5f)
            assertTrue(locked.inside())
            assertEquals(1.5f, locked.width / locked.height, 0.001f)
        }
        val moved = CropMath.move(start, 5f, -5f)
        assertTrue(moved.inside())
        assertEquals(start.width, moved.width, 0.001f)
    }
}

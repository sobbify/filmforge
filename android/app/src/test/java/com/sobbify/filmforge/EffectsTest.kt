package com.sobbify.filmforge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EffectsTest {
    private val grey = 0xff808080.toInt()
    private fun flat(colour: Int = grey) = IntArray(120 * 120) { colour }

    @Test
    fun offMeansUntouched() {
        val pixels = flat()
        Effects.apply(pixels, 120, 120, Halftone(), Grain())
        assertTrue(pixels.all { it == grey })
    }

    @Test
    fun grainNeverTintsAndKeepsTheBrightness() {
        val pixels = flat()
        Effects.apply(pixels, 120, 120, Halftone(), Grain(amount = 1f))
        assertTrue(pixels.all { (it shr 16 and 255) == (it and 255) && (it shr 8 and 255) == (it and 255) })
        assertTrue(pixels.distinct().size > 20)
        assertEquals(128.0, pixels.map { (it and 255).toDouble() }.average(), 6.0)
    }

    @Test
    fun halftoneTurnsGreyIntoDots() {
        val pixels = flat()
        Effects.apply(pixels, 120, 120, Halftone(amount = 1f, size = 1f), Grain())
        val ink = pixels.count { (it and 255) < 40 }
        val paper = pixels.count { (it and 255) > 215 }
        assertTrue(ink > pixels.size / 4 && paper > pixels.size / 8)
        val white = flat(-1)
        Effects.apply(white, 120, 120, Halftone(amount = 1f, colour = true), Grain())
        assertTrue(white.all { it == -1 })
    }

    @Test
    fun theGradientMapSendsBlackAndWhiteToItsEnds() {
        val map = GradientMap.PRESETS.first { it.name == "Cyanotype" }.copy(amount = 1f)
        val pixels = intArrayOf(0xff000000.toInt(), -1)
        ColorTools.apply(pixels, 2, 1, ColorEdit(map = map), null)
        assertEquals(0xff000000.toInt() or map.dark, pixels[0])
        assertEquals(0xff000000.toInt() or map.light, pixels[1])
    }
}

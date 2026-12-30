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

    @Test
    fun stopsAndMidpointsShapeTheGradient() {
        val map = GradientMap("t", listOf(Stop(1f, 0xffffff), Stop(0f, 0x000000, 0.25f)))
        assertEquals(128, map.rgbAt(0.25f) and 255)
        assertEquals(map.rgbAt(0.25f), map.copy(reverse = true).rgbAt(0.75f))
        assertEquals(map.table()[1023], 0xffffff)
    }

    @Test
    fun aSavedGradientComesBackTheSame() {
        val map = GradientMap.random(3, 0.5f, 0.8f)
        val back = GradientMap.decode(map.encode())!!
        for (i in 0..20) assertEquals(map.rgbAt(i / 20f), back.rgbAt(i / 20f))
    }

    @Test
    fun temperatureWarmsOrCoolsARandomGradient() {
        fun lean(temperature: Float) = (0 until 40).sumOf { seed ->
            val map = GradientMap.random(seed, temperature, 0.5f)
            (0..10).sumOf { val c = map.rgbAt(it / 10f); (c shr 16 and 255) - (c and 255) }
        }
        assertTrue(lean(1f) > 0 && lean(-1f) < 0)
        for (seed in 0 until 200) assertTrue(GradientMap.random(seed, 0f, 1f).stops.size in 2..12)
    }
}

package com.sobbify.filmforge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ColorToolsTest {
    private val red = 0xffcc3333.toInt()
    private val blue = 0xff3355cc.toInt()
    private val grey = 0xff808080.toInt()

    private fun run(edit: ColorEdit, vararg pixels: Int, matte: Matte? = null) =
        pixels.copyOf().also { ColorTools.apply(it, it.size, 1, edit, matte) }

    private fun chroma(p: Int): Int {
        val c = intArrayOf((p shr 16) and 255, (p shr 8) and 255, p and 255)
        return c.max() - c.min()
    }

    @Test
    fun nothingSetChangesNothing() {
        assertTrue(ColorEdit().neutral)
        assertEquals(red, run(ColorEdit(), red)[0])
    }

    @Test
    fun theMixerTouchesOnlyItsOwnColour() {
        val bands = ColorEdit.DEFAULT_BANDS.map { if (it.name == "Red") it.copy(saturation = -1f) else it }
        val out = run(ColorEdit(bands), red, blue, grey)
        assertTrue(chroma(out[0]) < 20)
        assertTrue(chroma(out[1]) > 140)
        assertEquals(grey, out[2])
    }

    @Test
    fun aChosenColourWorksLikeAGroup() {
        val own = Band("Mine", 225f, saturation = -1f, custom = true)
        val out = run(ColorEdit(ColorEdit.DEFAULT_BANDS + own), blue, red)
        assertTrue(chroma(out[0]) < 40)
        assertEquals(chroma(red), chroma(out[1]), 3)
    }

    private fun assertEquals(a: Int, b: Int, slack: Int) = assertTrue(kotlin.math.abs(a - b) <= slack)

    @Test
    fun shadowTintLeavesHighlightsAlone() {
        val edit = ColorEdit(grade = Grade(shadows = Wheel(220f, 1f)))
        val out = run(edit, 0xff202020.toInt(), 0xffe0e0e0.toInt())
        assertTrue((out[0] and 255) > ((out[0] shr 16) and 255))
        assertEquals(0xffe0e0e0.toInt(), out[1])
    }

    @Test
    fun masksApplyWhereTheyShould() {
        val radial = Mask(MaskKind.RADIAL, x = 0f, y = 0.5f, size = 0.3f, feather = 0f)
        assertEquals(1f, ColorTools.weight(radial, 0.1f, 0.5f, 1f, 0f, 0f, 0f, null))
        assertEquals(0f, ColorTools.weight(radial, 0.9f, 0.5f, 1f, 0f, 0f, 0f, null))
        assertEquals(1f, ColorTools.weight(radial.copy(invert = true), 0.9f, 0.5f, 1f, 0f, 0f, 0f, null))
        val line = Mask(MaskKind.LINEAR, size = 0.2f)
        assertEquals(1f, ColorTools.weight(line, 0.5f, 0.1f, 1f, 0f, 0f, 0f, null))
        assertEquals(0f, ColorTools.weight(line, 0.5f, 0.9f, 1f, 0f, 0f, 0f, null))
    }

    @Test
    fun theSubjectMaskFollowsTheMatte() {
        val matte = Matte(2, floatArrayOf(1f, 0f, 1f, 0f))
        val edit = ColorEdit(masks = listOf(Mask(MaskKind.BACKGROUND, exposure = 1f)))
        val out = run(edit, grey, grey, matte = matte)
        assertEquals(grey, out[0])
        assertTrue((out[1] and 255) > 200)
    }

    private fun assertEquals(a: Float, b: Float) = assertEquals(a, b, 1e-4f)

    @Test
    fun thePhotosOwnColoursAreFound() {
        val hues = ColorTools.mainHues(IntArray(100) { if (it < 70) blue else red })
        assertEquals(2, hues.size)
        assertEquals(225f, hues[0], 6f)
    }

    @Test
    fun aHiddenMaskDoesNothingAndTheHistogramCountsThePicture() {
        val edit = ColorEdit(masks = listOf(Mask(MaskKind.LUMINANCE, size = 1f, value = 0.5f, exposure = 1f, off = true)))
        assertEquals(grey, run(edit, grey)[0])
        val bins = ColorTools.histogram(intArrayOf(grey, grey, -1), false)
        assertEquals(3f, bins.sum(), 1e-4f)
        assertTrue(ColorTools.histogram(intArrayOf(grey), true).all { it == 0f })
    }
}

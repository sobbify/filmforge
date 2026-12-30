package com.sobbify.filmforge

import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** One colour group of the mixer. The three amounts run from -1 to 1. */
data class Band(val name: String, val hue: Float, val shift: Float = 0f, val saturation: Float = 0f,
                val luminance: Float = 0f, val custom: Boolean = false) {
    val neutral get() = shift == 0f && saturation == 0f && luminance == 0f
}

/** A tint for one tonal range. */
data class Wheel(val hue: Float = 0f, val strength: Float = 0f, val luminance: Float = 0f) {
    val neutral get() = strength == 0f && luminance == 0f
}

data class Grade(val shadows: Wheel = Wheel(220f), val midtones: Wheel = Wheel(30f), val highlights: Wheel = Wheel(45f),
                 val global: Wheel = Wheel(), val balance: Float = 0f) {
    val neutral get() = shadows.neutral && midtones.neutral && highlights.neutral && global.neutral
}

enum class MaskKind(val title: String) {
    SUBJECT("Subject"), BACKGROUND("Background"), LINEAR("Linear"), RADIAL("Radial"), BRUSH("Brush"),
    LUMINANCE("Brightness"), COLOUR("Colour")
}

/** A brush dab, in fractions of the picture. */
data class Dab(val x: Float, val y: Float)

/**
 * A region and what to do inside it. Places are fractions of the picture, so a mask made on the
 * preview lands in the same spot on the full export.
 */
data class Mask(
    val kind: MaskKind,
    val x: Float = 0.5f, val y: Float = 0.5f,
    /** Radius, gradient width, brush width or range width, as a fraction. */
    val size: Float = 0.3f,
    val feather: Float = 0.5f,
    /** Turn of a linear mask in degrees; the hue or brightness a range mask picks. */
    val value: Float = 0f,
    val invert: Boolean = false,
    /** Switched off without being thrown away. */
    val off: Boolean = false,
    val dabs: List<Dab> = emptyList(),
    val exposure: Float = 0f, val contrast: Float = 0f, val saturation: Float = 0f, val warmth: Float = 0f,
) {
    val neutral get() = off || exposure == 0f && contrast == 0f && saturation == 0f && warmth == 0f

    companion object {
        fun new(kind: MaskKind) = when (kind) {
            MaskKind.LINEAR -> Mask(kind, size = 0.4f)
            MaskKind.BRUSH -> Mask(kind, size = 0.08f)
            MaskKind.LUMINANCE -> Mask(kind, size = 0.25f, value = 0.8f)
            MaskKind.COLOUR -> Mask(kind, size = 0.2f, value = 210f)
            else -> Mask(kind)
        }
    }
}

data class ColorEdit(val bands: List<Band> = DEFAULT_BANDS, val grade: Grade = Grade(), val masks: List<Mask> = emptyList(),
                     val map: GradientMap = GradientMap(), val halftone: Halftone = Halftone(), val grain: Grain = Grain()) {
    /** Nothing to do before the curve. Halftone and grain are applied after it. */
    val neutral get() = bands.all { it.neutral } && grade.neutral && map.amount == 0f && masks.all { it.neutral }

    companion object {
        val DEFAULT_BANDS = listOf(
            Band("Red", 0f), Band("Orange", 30f), Band("Yellow", 60f), Band("Green", 120f),
            Band("Aqua", 180f), Band("Blue", 220f), Band("Purple", 270f), Band("Magenta", 320f),
        )
    }
}

/** A square grid saying how much of each spot is the subject. */
class Matte(private val side: Int, private val values: FloatArray) {
    fun at(x: Float, y: Float): Float {
        val fx = (x * side - 0.5f).coerceIn(0f, side - 1f)
        val fy = (y * side - 0.5f).coerceIn(0f, side - 1f)
        val x0 = fx.toInt()
        val y0 = fy.toInt()
        val x1 = min(x0 + 1, side - 1)
        val y1 = min(y0 + 1, side - 1)
        val top = values[y0 * side + x0] + (values[y0 * side + x1] - values[y0 * side + x0]) * (fx - x0)
        val bottom = values[y1 * side + x0] + (values[y1 * side + x1] - values[y1 * side + x0]) * (fx - x0)
        return smooth((top + (bottom - top) * (fy - y0) - 0.25f) / 0.5f)
    }
}

private fun smooth(t: Float): Float {
    val c = t.coerceIn(0f, 1f)
    return c * c * (3 - 2 * c)
}

/** Colour mixer, colour grading and masks, on ARGB pixels. Nothing here touches Android. */
object ColorTools {
    private const val GRID = 33

    fun hueOf(r: Float, g: Float, b: Float): Float {
        val high = maxOf(r, g, b)
        val d = high - minOf(r, g, b)
        if (d == 0f) return 0f
        val h = when (high) {
            r -> (g - b) / d
            g -> (b - r) / d + 2
            else -> (r - g) / d + 4
        } * 60
        return (h + 360) % 360
    }

    fun rgbOf(h: Float, s: Float, v: Float): FloatArray {
        fun part(n: Float): Float {
            val k = (n + h / 60) % 6
            return v - v * s * max(0f, minOf(k, 4 - k, 1f))
        }
        return floatArrayOf(part(5f), part(3f), part(1f))
    }

    private fun apart(a: Float, b: Float) = abs((a - b + 540) % 360 - 180)

    private fun luma(r: Float, g: Float, b: Float) = 0.2126f * r + 0.7152f * g + 0.0722f * b

    /** The mixer and then the grade, for one colour. */
    fun colour(edit: ColorEdit, red: Float, green: Float, blue: Float): FloatArray {
        var r = red
        var g = green
        var b = blue
        val high = maxOf(r, g, b)
        val chroma = high - minOf(r, g, b)
        if (chroma > 0f) {
            var hue = hueOf(r, g, b)
            var sat = chroma / high
            var shift = 0f
            var more = 0f
            var light = 0f
            for (band in edit.bands) {
                if (band.neutral) continue
                val d = apart(hue, band.hue)
                // A chosen colour is matched more tightly than the broad groups.
                val width = if (band.custom) 28f else 45f
                if (d >= width) continue
                val w = 0.5f + 0.5f * cos(Math.PI.toFloat() * d / width)
                shift += w * band.shift
                more += w * band.saturation
                light += w * band.luminance
            }
            // Greys have no real hue, so they are left alone.
            val hold = smooth(chroma * 6)
            hue = (hue + shift.coerceIn(-1f, 1f) * 40 * hold + 360) % 360
            sat = (sat * (1 + more.coerceIn(-1f, 1f) * hold)).coerceIn(0f, 1f)
            val rgb = rgbOf(hue, sat, high)
            val gain = light.coerceIn(-1f, 1f) * 0.45f * hold
            r = rgb[0] + if (gain > 0) (1 - rgb[0]) * gain * chroma else rgb[0] * gain
            g = rgb[1] + if (gain > 0) (1 - rgb[1]) * gain * chroma else rgb[1] * gain
            b = rgb[2] + if (gain > 0) (1 - rgb[2]) * gain * chroma else rgb[2] * gain
        }
        val grade = edit.grade
        if (!grade.neutral) {
            val y = (luma(r, g, b) - grade.balance * 0.25f).coerceIn(0f, 1f)
            val low = (1 - smooth(y / 0.55f))
            val top = smooth((y - 0.45f) / 0.55f)
            val mid = (1 - low - top).coerceAtLeast(0f)
            fun add(wheel: Wheel, weight: Float) {
                if (wheel.neutral || weight == 0f) return
                val tint = rgbOf(wheel.hue, 1f, 1f)
                val grey = luma(tint[0], tint[1], tint[2])
                val amount = wheel.strength * weight * 0.25f
                val lift = wheel.luminance * weight * 0.25f
                r += (tint[0] - grey) * amount + lift
                g += (tint[1] - grey) * amount + lift
                b += (tint[2] - grey) * amount + lift
            }
            add(grade.shadows, low)
            add(grade.midtones, mid)
            add(grade.highlights, top)
            add(grade.global, 1f)
        }
        return floatArrayOf(r.coerceIn(0f, 1f), g.coerceIn(0f, 1f), b.coerceIn(0f, 1f))
    }

    /** How strongly [mask] applies at a spot, 0..1. [aspect] is width over height. */
    fun weight(mask: Mask, x: Float, y: Float, aspect: Float, r: Float, g: Float, b: Float, matte: Matte?): Float {
        // Distances are measured in long sides, so circles stay round.
        val sx = if (aspect >= 1) 1f else aspect
        val sy = if (aspect >= 1) 1 / aspect else 1f
        val dx = (x - mask.x) * sx
        val dy = (y - mask.y) * sy
        val soft = max(0.02f, mask.feather)
        val w = when (mask.kind) {
            MaskKind.SUBJECT -> matte?.at(x, y) ?: 0f
            MaskKind.BACKGROUND -> matte?.let { 1 - it.at(x, y) } ?: 0f
            MaskKind.RADIAL -> 1 - smooth((hypot(dx, dy) / max(0.01f, mask.size) - (1 - soft)) / soft)
            MaskKind.LINEAR -> {
                val turn = mask.value * Math.PI.toFloat() / 180
                // Full above the line, fading out across it.
                1 - smooth((dx * sin(turn) + dy * cos(turn)) / max(0.01f, mask.size) + 0.5f)
            }
            MaskKind.BRUSH -> {
                var best = 0f
                for (d in mask.dabs) {
                    val far = hypot((x - d.x) * sx, (y - d.y) * sy) / mask.size
                    if (far < 1) best = max(best, 1 - smooth((far - (1 - soft)) / soft))
                    if (best >= 1) break
                }
                best
            }
            MaskKind.LUMINANCE -> 1 - smooth((abs(luma(r, g, b) - mask.value) - mask.size) / (soft * 0.3f))
            MaskKind.COLOUR -> {
                val chroma = maxOf(r, g, b) - minOf(r, g, b)
                (1 - smooth((apart(hueOf(r, g, b), mask.value) - mask.size * 120) / (soft * 40))) * smooth(chroma * 6)
            }
        }
        return if (mask.invert) 1 - w else w
    }

    /** Edits [pixels] in place. */
    fun apply(pixels: IntArray, width: Int, height: Int, edit: ColorEdit, matte: Matte?) {
        if (edit.neutral) return
        // The mixer and grade depend only on colour, so they are worked out once over a grid.
        val table = if (edit.bands.all { it.neutral } && edit.grade.neutral) null else FloatArray(GRID * GRID * GRID * 3).also { t ->
            var i = 0
            for (r in 0 until GRID) for (g in 0 until GRID) for (b in 0 until GRID) {
                colour(edit, r / (GRID - 1f), g / (GRID - 1f), b / (GRID - 1f)).copyInto(t, i)
                i += 3
            }
        }
        val masks = edit.masks.filterNot { it.neutral }
        // The gradient map is read per pixel from its own fine table: the colour grid would blur its stops.
        val amount = edit.map.amount
        val ramp = if (amount > 0f) edit.map.table() else null
        val cores = Runtime.getRuntime().availableProcessors().coerceIn(1, 8)
        val pool = Executors.newFixedThreadPool(cores)
        try {
            (0 until cores).map { part ->
                pool.submit {
                    val rgb = FloatArray(3)
                    for (y in height * part / cores until height * (part + 1) / cores) for (x in 0 until width) {
                        val at = y * width + x
                        val p = pixels[at]
                        rgb[0] = ((p shr 16) and 255) / 255f
                        rgb[1] = ((p shr 8) and 255) / 255f
                        rgb[2] = (p and 255) / 255f
                        if (table != null) lookup(table, rgb)
                        if (ramp != null) {
                            val c = ramp[(luma(rgb[0], rgb[1], rgb[2]) * (ramp.size - 1) + 0.5f).toInt().coerceIn(0, ramp.size - 1)]
                            for (k in 0..2) rgb[k] += (((c shr (16 - k * 8)) and 255) / 255f - rgb[k]) * amount
                        }
                        for (mask in masks) {
                            val w = weight(mask, (x + 0.5f) / width, (y + 0.5f) / height, width.toFloat() / height,
                                rgb[0], rgb[1], rgb[2], matte)
                            if (w > 0f) adjust(mask, w, rgb)
                        }
                        pixels[at] = (p and (0xff shl 24)) or (byte(rgb[0]) shl 16) or (byte(rgb[1]) shl 8) or byte(rgb[2])
                    }
                }
            }.forEach { it.get() }
        } finally {
            pool.shutdown()
        }
    }

    private fun byte(v: Float) = (v * 255 + 0.5f).toInt().coerceIn(0, 255)

    private fun adjust(mask: Mask, w: Float, rgb: FloatArray) {
        val gain = 1 + (if (mask.exposure >= 0) mask.exposure else mask.exposure * 0.5f) * w
        val warm = mask.warmth * 0.12f * w
        for (c in 0..2) rgb[c] = rgb[c] * gain
        rgb[0] += warm
        rgb[2] -= warm
        val y = luma(rgb[0], rgb[1], rgb[2])
        val sat = 1 + mask.saturation * w
        val con = 1 + mask.contrast * 0.6f * w
        for (c in 0..2) rgb[c] = ((y + (rgb[c] - y) * sat - 0.5f) * con + 0.5f).coerceIn(0f, 1f)
    }

    /** Trilinear reading of the colour grid. */
    private fun lookup(table: FloatArray, rgb: FloatArray) {
        val r = rgb[0] * (GRID - 1)
        val g = rgb[1] * (GRID - 1)
        val b = rgb[2] * (GRID - 1)
        val r0 = min(r.toInt(), GRID - 2)
        val g0 = min(g.toInt(), GRID - 2)
        val b0 = min(b.toInt(), GRID - 2)
        val fr = r - r0
        val fg = g - g0
        val fb = b - b0
        val at = ((r0 * GRID + g0) * GRID + b0) * 3
        val dr = GRID * GRID * 3
        val dg = GRID * 3
        for (c in 0..2) {
            val i = at + c
            val a = table[i] + (table[i + 3] - table[i]) * fb
            val bb = table[i + dg] + (table[i + dg + 3] - table[i + dg]) * fb
            val cc = table[i + dr] + (table[i + dr + 3] - table[i + dr]) * fb
            val d = table[i + dr + dg] + (table[i + dr + dg + 3] - table[i + dr + dg]) * fb
            val low = a + (bb - a) * fg
            rgb[c] = low + (cc + (d - cc) * fg - low) * fr
        }
    }

    /** How a picture spreads over brightness, or over hue weighted by how colourful it is. */
    fun histogram(pixels: IntArray, hues: Boolean, size: Int = 48): FloatArray {
        val bins = FloatArray(size)
        for (p in pixels) {
            val r = ((p shr 16) and 255) / 255f
            val g = ((p shr 8) and 255) / 255f
            val b = (p and 255) / 255f
            if (hues) {
                val chroma = maxOf(r, g, b) - minOf(r, g, b)
                if (chroma > 0.08f) bins[min(size - 1, (hueOf(r, g, b) / 360 * size).toInt())] += chroma
            } else bins[min(size - 1, (luma(r, g, b) * size).toInt())] += 1f
        }
        return bins
    }

    /** The colours a picture is mostly made of, as hues, strongest first. */
    fun mainHues(pixels: IntArray, count: Int = 6): List<Float> {
        val bins = FloatArray(36)
        for (p in pixels) {
            val r = ((p shr 16) and 255) / 255f
            val g = ((p shr 8) and 255) / 255f
            val b = (p and 255) / 255f
            val chroma = maxOf(r, g, b) - minOf(r, g, b)
            if (chroma > 0.12f) bins[(hueOf(r, g, b) / 10).toInt() % 36] += chroma
        }
        val found = ArrayList<Float>()
        for (i in bins.indices.sortedByDescending { bins[it] }) {
            val hue = i * 10f + 5
            if (bins[i] < pixels.size * 0.0005f || found.size == count) break
            if (found.none { apart(it, hue) < 25 }) found.add(hue)
        }
        return found
    }
}

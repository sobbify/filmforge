package com.sobbify.filmforge

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** A printer's dot screen. [size] and [angle] are the dot spacing and the screen's turn. */
data class Halftone(val amount: Float = 0f, val size: Float = 0.3f, val angle: Float = 45f, val colour: Boolean = false)

/** Grain that only lightens and darkens, never tints. The controls follow Lightroom's. */
data class Grain(val amount: Float = 0f, val size: Float = 0.25f, val roughness: Float = 0.5f)

/** The effects that depend on where a pixel is. Nothing here touches Android. */
object Effects {
    fun apply(pixels: IntArray, width: Int, height: Int, halftone: Halftone, grain: Grain, ink: Int = 0, paper: Int = 0xffffff) {
        if (halftone.amount > 0f) screen(pixels, width, height, halftone, ink, paper)
        if (grain.amount > 0f) grains(pixels, width, height, grain)
    }

    private fun channel(p: Int, c: Int) = ((p shr (16 - c * 8)) and 255) / 255f

    private fun screen(pixels: IntArray, width: Int, height: Int, set: Halftone, ink: Int, paper: Int) {
        val source = pixels.copyOf()
        // Spacing follows the picture, so the preview and the export show the same dots.
        val cell = max(2f, max(width, height) * (0.004f + set.size * 0.022f))
        // One black screen, or cyan, magenta and yellow at angles that do not beat together.
        val turns = if (set.colour) floatArrayOf(-30f, 30f, -45f) else floatArrayOf(0f)
        val cosines = FloatArray(turns.size) { cos((set.angle + turns[it]) * Math.PI.toFloat() / 180) }
        val sines = FloatArray(turns.size) { sin((set.angle + turns[it]) * Math.PI.toFloat() / 180) }
        val dot = FloatArray(3)
        for (y in 0 until height) for (x in 0 until width) {
            val at = y * width + x
            for (s in turns.indices) {
                val c = cosines[s]
                val n = sines[s]
                val u = (x * c + y * n) / cell
                val v = (y * c - x * n) / cell
                var cover = 0f
                // A dot can spill into the next cell, so the neighbours are looked at too.
                for (dv in -1..1) for (du in -1..1) {
                    val cu = floor(u) + du + 0.5f
                    val cv = floor(v) + dv + 0.5f
                    val px = ((cu * c - cv * n) * cell).toInt().coerceIn(0, width - 1)
                    val py = ((cu * n + cv * c) * cell).toInt().coerceIn(0, height - 1)
                    val p = source[py * width + px]
                    val dark = if (set.colour) 1 - channel(p, s)
                    else 1 - (0.2126f * channel(p, 0) + 0.7152f * channel(p, 1) + 0.0722f * channel(p, 2))
                    val d = dark.coerceIn(0f, 1f)
                    // A dot's area matches the tone; the last bit of growth closes the gaps in solid black.
                    val radius = (sqrt(d / Math.PI.toFloat()) + 0.143f * d * d * d * d) * cell
                    if (radius > 0.3f) cover = max(cover, (radius - hypot(u - cu, v - cv) * cell + 0.5f).coerceIn(0f, 1f))
                }
                dot[s] = cover
            }
            val p = source[at]
            var out = p and (0xff shl 24)
            for (k in 0..2) {
                val printed = if (set.colour) 1 - dot[k]
                else channel(paper, k) + (channel(ink, k) - channel(paper, k)) * dot[0]
                val value = channel(p, k) + (printed - channel(p, k)) * set.amount
                out = out or ((value * 255 + 0.5f).toInt().coerceIn(0, 255) shl (16 - k * 8))
            }
            pixels[at] = out
        }
    }

    /** A repeatable number in -1..1 for a whole-number place. */
    private fun random(x: Int, y: Int, seed: Int): Float {
        var h = x * 374761393 + y * 668265263 + seed * 1442695041
        h = (h xor (h ushr 13)) * 1274126177
        return ((h xor (h ushr 16)) and 0xffff) / 32767.5f - 1
    }

    private fun noise(x: Float, y: Float, seed: Int): Float {
        val x0 = floor(x).toInt()
        val y0 = floor(y).toInt()
        val fx = x - x0
        val fy = y - y0
        val sx = fx * fx * (3 - 2 * fx)
        val sy = fy * fy * (3 - 2 * fy)
        val top = random(x0, y0, seed) + (random(x0 + 1, y0, seed) - random(x0, y0, seed)) * sx
        val low = random(x0, y0 + 1, seed) + (random(x0 + 1, y0 + 1, seed) - random(x0, y0 + 1, seed)) * sx
        return top + (low - top) * sy
    }

    private fun grains(pixels: IntArray, width: Int, height: Int, grain: Grain) {
        val cell = max(width, height) / 2400f * (1 + grain.size * 5)
        // Grain finer than a pixel averages away in a real downscale, so it is weakened to match.
        val step = max(1f, cell)
        val strength = grain.amount * 0.32f * min(1f, cell + 0.25f)
        for (y in 0 until height) for (x in 0 until width) {
            val at = y * width + x
            val p = pixels[at]
            val u = x / step
            val v = y / step
            val even = noise(u, v, 1)
            // Roughness adds clumps and pits at two other sizes.
            val rough = (noise(u * 0.45f, v * 0.45f, 2) + noise(u * 1.9f, v * 1.9f, 3)) * 0.8f
            val n = even + (rough - even * 0.4f) * grain.roughness
            val light = 0.2126f * channel(p, 0) + 0.7152f * channel(p, 1) + 0.0722f * channel(p, 2)
            // Strongest in the middle tones, as on film.
            val shift = (n * strength * (1 - abs(light - 0.5f) * 1.2f).coerceAtLeast(0.25f) * 255).toInt()
            val r = (((p shr 16) and 255) + shift).coerceIn(0, 255)
            val g = (((p shr 8) and 255) + shift).coerceIn(0, 255)
            val b = ((p and 255) + shift).coerceIn(0, 255)
            pixels[at] = (p and (0xff shl 24)) or (r shl 16) or (g shl 8) or b
        }
    }
}

package com.sobbify.filmforge

import kotlin.math.ln
import kotlin.math.pow
import kotlin.random.Random

/** A colour at a place along the gradient. [mid] is where the blend towards the next stop is half done. */
data class Stop(val at: Float, val rgb: Int, val mid: Float = 0.5f)

/** Colours that the picture's brightness is mapped onto. Stops keep their order of creation. */
data class GradientMap(val name: String = "Sepia", val stops: List<Stop> = SEPIA, val amount: Float = 0f,
                       val reverse: Boolean = false) {
    private val sorted get() = stops.sortedBy { it.at }

    /** The colours at the dark and light ends, as RGB without alpha. */
    val dark get() = rgbAt(0f)
    val light get() = rgbAt(1f)

    fun rgbAt(y: Float): Int {
        val line = sorted
        val at = (if (reverse) 1 - y else y).coerceIn(0f, 1f)
        val after = line.indexOfFirst { it.at >= at }
        if (after == 0) return line.first().rgb
        if (after < 0) return line.last().rgb
        val a = line[after - 1]
        val b = line[after]
        var t = if (b.at > a.at) (at - a.at) / (b.at - a.at) else 1f
        // Bends the blend so that the half-way colour falls on the midpoint.
        t = t.pow(ln(0.5f) / ln(a.mid.coerceIn(0.05f, 0.95f)))
        var out = 0
        for (shift in intArrayOf(16, 8, 0)) {
            val from = (a.rgb shr shift) and 255
            val to = (b.rgb shr shift) and 255
            out = out or ((from + (to - from) * t + 0.5f).toInt() shl shift)
        }
        return out
    }

    /** The whole gradient sampled, so that sharp stops stay sharp. */
    fun table(size: Int = 1024) = IntArray(size) { rgbAt(it / (size - 1f)) }

    /** For saving as a preset: name|position,colour,midpoint;... */
    fun encode() = name.replace("|", " ").replace("\n", " ") + "|" +
        sorted.joinToString(";") { "${it.at},${it.rgb},${it.mid}" } + "|" + reverse

    companion object {
        private val SEPIA = listOf(Stop(0f, 0x1b120c), Stop(0.5f, 0x8a6a4a), Stop(1f, 0xf6ead2))

        private fun even(name: String, vararg colours: Int) =
            GradientMap(name, colours.mapIndexed { i, c -> Stop(i / (colours.size - 1f), c) })

        val PRESETS = listOf(
            GradientMap(),
            even("Noir", 0x000000, 0xffffff),
            even("Cyanotype", 0x071a3a, 0x2f6c9e, 0xe9f4f6),
            even("Sunset", 0x21083d, 0xd9465a, 0xffd98a),
            even("Forest", 0x0a1f17, 0x4d7a52, 0xeef0c9),
            even("Neon", 0x14004a, 0xd100a8, 0x3ffbe0),
            even("Teal & orange", 0x06222b, 0x1f7a80, 0xe08a4a, 0xffe9c9),
            even("Infrared", 0x0b0033, 0x7a0f6b, 0xff4d2e, 0xffd23f, 0xfffbe6),
        )

        fun decode(text: String): GradientMap? = runCatching {
            val (name, line, reverse) = text.split("|")
            val stops = line.split(";").map {
                val (at, rgb, mid) = it.split(",")
                Stop(at.toFloat(), rgb.toInt(), mid.toFloat())
            }
            GradientMap(name, stops, 1f, reverse.toBoolean()).takeIf { stops.size >= 2 }
        }.getOrNull()

        /**
         * A new gradient. [temperature] runs from -1, cool, to 1, warm. [wildness] from 0 to 1 takes it
         * from a few related tones, dark to light, to many unrelated colours in any order.
         */
        fun random(seed: Int, temperature: Float, wildness: Float): GradientMap {
            val random = Random(seed)
            val count = 2 + random.nextInt(2) + (wildness * 4).toInt()
            val base = random.nextFloat() * 360
            val home = if (temperature >= 0) 30f else 220f
            val pull = kotlin.math.abs(temperature).coerceAtMost(1f)
            val stops = List(count) { i ->
                var hue = base + (random.nextFloat() - 0.5f) * (40 + wildness * 320)
                // Turn the short way round the wheel towards warm or cool.
                hue += (((home - hue) % 360 + 540) % 360 - 180) * pull * 0.85f
                val place = i / (count - 1f)
                val ordered = 0.08f + place * 0.86f
                val light = ordered + (random.nextFloat() - ordered) * ((wildness - 0.4f) / 0.6f).coerceIn(0f, 1f)
                val strength = 0.25f + random.nextFloat() * (0.35f + wildness * 0.4f)
                val c = ColorTools.rgbOf((hue % 360 + 360) % 360, strength.coerceAtMost(1f), light.coerceIn(0f, 1f))
                // A light end also needs less colour, or it can never look bright.
                val lift = if (wildness < 0.6f) place * place * light * 0.6f else 0f
                fun byte(v: Float) = ((v + (light - v) * lift) * 255 + 0.5f).toInt().coerceIn(0, 255)
                val jitter = if (i == 0 || i == count - 1) 0f else (random.nextFloat() - 0.5f) * 0.6f / (count - 1)
                Stop((place + jitter).coerceIn(0f, 1f), (byte(c[0]) shl 16) or (byte(c[1]) shl 8) or byte(c[2]),
                    0.5f + (random.nextFloat() - 0.5f) * wildness * 0.6f)
            }
            return GradientMap("Random", stops, 1f)
        }
    }
}

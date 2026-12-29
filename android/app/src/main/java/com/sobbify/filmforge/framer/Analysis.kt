package com.sobbify.filmforge.framer

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** A standing-out area of the saliency map. */
data class Region(val box: Box, val weight: Float, val cells: Int)

/** Measurements taken from the pixels themselves. */
data class Look(
    val brightness: Float = 0.5f,
    /** How mirror-like left and right are, 0..1. */
    val symmetry: Float = 0f,
    /** Share of busy detail around, not on, the subject. */
    val clutter: Float = 0f,
    /** Where strong slanted lines meet, if several agree. */
    val leadTo: Pair<Float, Float>? = null,
    /** A small blown-out disc: the sun or a lamp. */
    val sun: Pair<Float, Float>? = null,
    /** Height of the line where the sky ends, if one is clear. */
    val horizon: Float? = null,
    /** True when that line is jagged, as rooftops and hills are. */
    val skyline: Boolean = false,
    /** How much is going on above it, 0..1. */
    val skyDetail: Float = 0f,
)

object Analysis {
    private const val W = 96

    fun look(picture: Picture, subject: Box?): Look {
        val w = W
        val h = max(8, W * picture.height / picture.width)
        val luma = FloatArray(w * h)
        var total = 0f
        for (y in 0 until h) for (x in 0 until w) {
            val p = picture.pixels[(y * picture.height / h) * picture.width + x * picture.width / w]
            val v = (0.299f * ((p shr 16) and 255) + 0.587f * ((p shr 8) and 255) + 0.114f * (p and 255)) / 255f
            luma[y * w + x] = v
            total += v
        }
        var difference = 0f
        var spread = 0f
        val mean = total / (w * h)
        for (y in 0 until h) for (x in 0 until w) {
            difference += abs(luma[y * w + x] - luma[y * w + (w - 1 - x)])
            spread += abs(luma[y * w + x] - mean)
        }
        // A blank wall mirrors itself perfectly, which says nothing.
        val symmetry = if (spread / (w * h) < 0.06f) 0f else (1f - difference / spread * 0.9f).coerceIn(0f, 1f)

        var busy = 0
        var around = 0
        // Votes for lines through each edge pixel, grouped by angle and distance from the centre.
        val angles = 36
        val reach = sqrt((w * w + h * h).toFloat()) / 2
        val bins = 48
        val votes = IntArray(angles * bins)
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            val i = y * w + x
            val gx = luma[i + 1] - luma[i - 1]
            val gy = luma[i + w] - luma[i - w]
            val strength = abs(gx) + abs(gy)
            val inside = subject != null && (x.toFloat() / w) in subject.left..subject.right &&
                (y.toFloat() / h) in subject.top..subject.bottom
            if (!inside) {
                around++
                if (strength > 0.14f) busy++
            }
            if (strength < 0.18f) continue
            val normal = (atan2(gy, gx) + PI.toFloat()) % PI.toFloat()
            val a = (normal / PI.toFloat() * angles).toInt().coerceAtMost(angles - 1)
            val t = (a + 0.5f) / angles * PI.toFloat()
            val rho = (x - w / 2f) * kotlin.math.cos(t) + (y - h / 2f) * kotlin.math.sin(t)
            val r = ((rho / reach + 1) / 2 * bins).toInt().coerceIn(0, bins - 1)
            votes[a * bins + r]++
        }
        val edge = skyEdge(luma, w, h)
        return Look(
            mean, symmetry, if (around == 0) 0f else busy.toFloat() / around, meeting(votes, angles, bins, reach, w, h),
            sun(luma, w, h), edge?.first, edge?.second ?: false, edge?.third ?: 0f,
        )
    }

    /** The one small, nearly white, roughly round patch, if there is exactly that. */
    private fun sun(luma: FloatArray, w: Int, h: Int): Pair<Float, Float>? {
        var count = 0
        var sx = 0
        var sy = 0
        var x1 = w
        var x2 = 0
        var y1 = h
        var y2 = 0
        for (y in 0 until h) for (x in 0 until w) if (luma[y * w + x] > 0.97f) {
            count++
            sx += x
            sy += y
            x1 = min(x1, x); x2 = max(x2, x); y1 = min(y1, y); y2 = max(y2, y)
        }
        if (count < 4 || count > w * h / 25) return null
        val bw = x2 - x1 + 1
        val bh = y2 - y1 + 1
        // Scattered glints fill little of their box, strips of window are far from round.
        if (count < bw * bh / 2 || bw > bh * 2 || bh > bw * 2) return null
        return (sx.toFloat() / count + 0.5f) / w to (sy.toFloat() / count + 0.5f) / h
    }

    /**
     * Walks down each column from a bright, smooth top to the first hard step.
     * @return height of that line, whether it is jagged, and the detail above it.
     */
    private fun skyEdge(luma: FloatArray, w: Int, h: Int): Triple<Float, Boolean, Float>? {
        val found = ArrayList<Int>()
        for (x in 0 until w) {
            if (luma[x] < 0.4f) continue
            for (y in 2 until h - 2) {
                if (abs(luma[(y + 2) * w + x] - luma[(y - 1) * w + x]) > 0.18f) {
                    found.add(y + 1)
                    break
                }
            }
        }
        if (found.size < w * 6 / 10) return null
        val sorted = found.sorted()
        val middle = sorted[sorted.size / 2]
        val spread = (sorted[sorted.size * 3 / 4] - sorted[sorted.size / 4]).toFloat() / h
        if (spread > 0.22f || middle < h / 8 || middle > h * 7 / 8) return null
        var busy = 0
        for (y in 1 until middle - 2) for (x in 1 until w) if (abs(luma[y * w + x] - luma[y * w + x - 1]) > 0.06f) busy++
        return Triple(middle.toFloat() / h, spread > 0.04f, busy.toFloat() / (w * max(1, middle)))
    }

    /** The point where the strongest slanted lines cross, when at least three roughly agree. */
    private fun meeting(votes: IntArray, angles: Int, bins: Int, reach: Float, w: Int, h: Int): Pair<Float, Float>? {
        val lines = ArrayList<Pair<Float, Float>>() // angle of the normal, distance from centre
        val order = votes.indices.sortedByDescending { votes[it] }
        for (i in order) {
            if (votes[i] < w / 4 || lines.size == 5) break
            val a = i / bins
            val t = (a + 0.5f) / angles * PI.toFloat()
            val rho = ((i % bins + 0.5f) / bins * 2 - 1) * reach
            val degrees = t * 180 / PI.toFloat()
            // Level and upright lines do not lead the eye anywhere in particular.
            if (degrees < 12 || degrees > 168 || abs(degrees - 90) < 12) continue
            if (lines.any { abs(it.first - t) < 0.3f && abs(it.second - rho) < 8 }) continue
            lines.add(t to rho)
        }
        if (lines.size < 3) return null
        val points = ArrayList<Pair<Float, Float>>()
        for (i in lines.indices) for (j in i + 1 until lines.size) {
            val (t1, r1) = lines[i]
            val (t2, r2) = lines[j]
            val d = kotlin.math.sin(t2 - t1)
            if (abs(d) < 0.3f) continue
            val x = (r1 * kotlin.math.sin(t2) - r2 * kotlin.math.sin(t1)) / d
            val y = (r2 * kotlin.math.cos(t1) - r1 * kotlin.math.cos(t2)) / d
            points.add((x + w / 2f) / w to (y + h / 2f) / h)
        }
        return points.map { p -> p to points.filter { abs(it.first - p.first) < 0.12f && abs(it.second - p.second) < 0.12f } }
            .maxByOrNull { it.second.size }
            ?.takeIf { it.second.size >= 3 }
            ?.let { (_, near) -> near.map { it.first }.average().toFloat() to near.map { it.second }.average().toFloat() }
            ?.takeIf { it.first in 0f..1f && it.second in 0f..1f }
    }

    /** Connected areas of the saliency map, biggest first. */
    fun regions(map: Saliency, threshold: Float = 0.5f): List<Region> {
        val n = map.size
        val seen = BooleanArray(n * n)
        val stack = IntArray(n * n)
        val found = ArrayList<Region>()
        for (start in 0 until n * n) {
            if (seen[start] || map.values[start] < threshold) continue
            var top = 0
            stack[top++] = start
            seen[start] = true
            var x1 = n
            var y1 = n
            var x2 = 0
            var y2 = 0
            var cells = 0
            var weight = 0f
            while (top > 0) {
                val i = stack[--top]
                val x = i % n
                val y = i / n
                x1 = min(x1, x); y1 = min(y1, y); x2 = max(x2, x + 1); y2 = max(y2, y + 1)
                cells++
                weight += map.values[i]
                for (next in intArrayOf(if (x > 0) i - 1 else i, if (x < n - 1) i + 1 else i, i - n, i + n)) {
                    if (next in 0 until n * n && !seen[next] && map.values[next] >= threshold) {
                        seen[next] = true
                        stack[top++] = next
                    }
                }
            }
            if (cells >= n * n / 400) {
                found.add(Region(Box(x1.toFloat() / n, y1.toFloat() / n, x2.toFloat() / n, y2.toFloat() / n), weight, cells))
            }
        }
        return found.sortedByDescending { it.weight }
    }
}

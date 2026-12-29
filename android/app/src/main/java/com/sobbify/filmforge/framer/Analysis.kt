package com.sobbify.filmforge.framer

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** A standing-out area of the saliency map. */
/** A straight line in the picture, as two ends in fractions. */
data class Line(val x1: Float, val y1: Float, val x2: Float, val y2: Float)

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
    /** The lines that lead to [leadTo]. */
    val lines: List<Line> = emptyList(),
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
        // Which way each strong edge runs, for finding lines. Negative means no edge.
        val normals = FloatArray(w * h) { -1f }
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            val i = y * w + x
            // Sobel: steadier directions than plain differences.
            val gx = (luma[i - w + 1] + 2 * luma[i + 1] + luma[i + w + 1] - luma[i - w - 1] - 2 * luma[i - 1] - luma[i + w - 1]) / 4
            val gy = (luma[i + w - 1] + 2 * luma[i + w] + luma[i + w + 1] - luma[i - w - 1] - 2 * luma[i - w] - luma[i - w + 1]) / 4
            val strength = abs(gx) + abs(gy)
            val inside = subject != null && (x.toFloat() / w) in subject.left..subject.right &&
                (y.toFloat() / h) in subject.top..subject.bottom
            if (!inside) {
                around++
                if (strength > 0.14f) busy++
            }
            if (strength > 0.10f) normals[i] = (atan2(gy, gx) + PI.toFloat()) % PI.toFloat()
        }
        val (lead, lines) = leading(normals, w, h)
        val edge = skyEdge(luma, w, h)
        return Look(
            mean, symmetry, if (around == 0) 0f else busy.toFloat() / around, lead,
            sun(picture, luma, w, h), edge?.first, edge?.second ?: false, edge?.third ?: 0f, lines,
        )
    }

    /**
     * The sun: the best of the bright round patches. It has to be among the brightest things in
     * view and clearly brighter than the ring around it, which a white wall or an open sky is not.
     */
    private fun sun(picture: Picture, luma: FloatArray, w: Int, h: Int): Pair<Float, Float>? {
        // A low sun is often orange: bright in red, not in luminance.
        val glow = FloatArray(w * h) { i ->
            val p = picture.pixels[(i / w * picture.height / h) * picture.width + i % w * picture.width / w]
            val red = ((p shr 16) and 255) / 255f
            val green = ((p shr 8) and 255) / 255f
            if (red > 0.95f && green > 0.55f) max(luma[i], (red + green) / 2 + 0.08f) else luma[i]
        }
        val top = glow.max()
        if (top < 0.975f) return null
        val limit = max(0.95f, top - 0.03f)
        val seen = BooleanArray(w * h)
        val stack = IntArray(w * h)
        var best: Pair<Float, Float>? = null
        var bestContrast = 0.22f
        for (start in 0 until w * h) {
            if (seen[start] || glow[start] < limit) continue
            var depth = 0
            stack[depth++] = start
            seen[start] = true
            var count = 0
            var sx = 0
            var sy = 0
            var x1 = w
            var x2 = 0
            var y1 = h
            var y2 = 0
            while (depth > 0) {
                val i = stack[--depth]
                val x = i % w
                val y = i / w
                count++
                sx += x
                sy += y
                x1 = min(x1, x); x2 = max(x2, x); y1 = min(y1, y); y2 = max(y2, y)
                for (n in intArrayOf(if (x > 0) i - 1 else i, if (x < w - 1) i + 1 else i, i - w, i + w)) {
                    if (n in 0 until w * h && !seen[n] && glow[n] >= limit) {
                        seen[n] = true
                        stack[depth++] = n
                    }
                }
            }
            val bw = x2 - x1 + 1
            val bh = y2 - y1 + 1
            // A setting sun may be half hidden, so wider than tall is allowed.
            if (count < 4 || count > w * h / 20 || count < bw * bh / 2 || bw > bh * 3 || bh > bw * 2) continue
            val pad = max(3, max(bw, bh) / 2)
            var ring = 0f
            var cells = 0
            for (y in max(0, y1 - pad)..min(h - 1, y2 + pad)) for (x in max(0, x1 - pad)..min(w - 1, x2 + pad)) {
                if (x in x1..x2 && y in y1..y2) continue
                ring += glow[y * w + x]
                cells++
            }
            if (cells == 0) continue
            val cy = (sy.toFloat() / count + 0.5f) / h
            // Higher in the picture is likelier sky than a reflection or a lamp on a table.
            val contrast = glow[start] - ring / cells + (0.5f - cy) * 0.1f
            if (contrast > bestContrast && cy < 0.72f) {
                bestContrast = contrast
                best = (sx.toFloat() / count + 0.5f) / w to cy
            }
        }
        return best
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

    private class Straight(val cos: Float, val sin: Float, val rho: Float, val support: Int, val line: Line)

    /** Slanted lines that are really there, and the point most of them run towards. */
    private fun leading(normals: FloatArray, w: Int, h: Int): Pair<Pair<Float, Float>?, List<Line>> {
        val angles = 90
        val reach = sqrt((w * w + h * h).toFloat()) / 2
        val bins = 80
        val votes = IntArray(angles * bins)
        val cos = FloatArray(angles) { kotlin.math.cos((it + 0.5f) / angles * PI.toFloat()) }
        val sin = FloatArray(angles) { kotlin.math.sin((it + 0.5f) / angles * PI.toFloat()) }
        for (i in normals.indices) {
            val normal = normals[i]
            if (normal < 0) continue
            val own = (normal / PI.toFloat() * angles).toInt()
            // Each edge votes only near its own direction, which keeps texture from inventing lines.
            for (da in -2..2) {
                val a = (own + da + angles) % angles
                val rho = (i % w - w / 2f) * cos[a] + (i / w - h / 2f) * sin[a]
                votes[a * bins + ((rho / reach + 1) / 2 * bins).toInt().coerceIn(0, bins - 1)]++
            }
        }
        val found = ArrayList<Straight>()
        for (i in votes.indices.sortedByDescending { votes[it] }) {
            if (votes[i] < w / 8 || found.size == 10) break
            val a = i / bins
            val degrees = (a + 0.5f) * 180 / angles
            // Level and upright lines do not lead the eye anywhere in particular.
            if (degrees < 6 || degrees > 174 || abs(degrees - 90) < 6) continue
            val rho = ((i % bins + 0.5f) / bins * 2 - 1) * reach
            if (found.any { abs(it.cos * cos[a] + it.sin * sin[a]) > 0.97f && abs(abs(it.rho) - abs(rho)) < 7 }) continue
            walk(normals, w, h, cos[a], sin[a], rho)?.let {
                // A real line stands apart from its surroundings; texture is just as full beside it.
                val beside = max(along(normals, w, h, cos[a], sin[a], rho - 5), along(normals, w, h, cos[a], sin[a], rho + 5))
                if (along(normals, w, h, cos[a], sin[a], rho) > maxOf(beside + 0.25f, 0.5f)) {
                    found.add(Straight(cos[a], sin[a], rho, it.first, it.second))
                }
            }
        }
        var best: Pair<Float, Float>? = null
        var bestLines = emptyList<Straight>()
        for (i in found.indices) for (j in i + 1 until found.size) {
            val p = found[i]
            val q = found[j]
            val d = p.cos * q.sin - p.sin * q.cos
            if (abs(d) < 0.25f) continue
            val x = (p.rho * q.sin - q.rho * p.sin) / d
            val y = (q.rho * p.cos - p.rho * q.cos) / d
            val fx = x / w + 0.5f
            val fy = y / h + 0.5f
            if (fx !in 0.02f..0.98f || fy !in 0.02f..0.98f) continue
            val through = found.filter { abs(x * it.cos + y * it.sin - it.rho) < 5 }
            // Two lines count only when they close in from opposite slopes, as the sides of a road do.
            val opposed = through.any { it.cos * it.sin > 0 } && through.any { it.cos * it.sin < 0 }
            if (through.size < 3 && !opposed) continue
            if (through.sumOf { it.support } > bestLines.sumOf { it.support }) {
                best = fx to fy
                bestLines = through
            }
        }
        // Every line that is really there is shown, whether or not it meets the others.
        return best to found.map { it.line }
    }

    /** Whether there is an edge running this way at, or next to, step [k] of the line. */
    private fun onLine(normals: FloatArray, w: Int, h: Int, c: Float, s: Float, x: Float, y: Float): Boolean {
        val steep = abs(c) > abs(s)
        for (o in -1..1) {
            val px = x.toInt() + if (steep) o else 0
            val py = y.toInt() + if (steep) 0 else o
            if (px !in 0 until w || py !in 0 until h) continue
            val n = normals[py * w + px]
            if (n >= 0 && abs(kotlin.math.cos(n) * c + kotlin.math.sin(n) * s) > 0.96f) return true
        }
        return false
    }

    /** Share of the line's length, where it crosses the picture, that has edges along it. */
    private fun along(normals: FloatArray, w: Int, h: Int, c: Float, s: Float, rho: Float): Float {
        val steep = abs(c) > abs(s)
        var inside = 0
        var hits = 0
        for (k in 0 until if (steep) h else w) {
            val x = if (steep) (rho - (k - h / 2f) * s) / c + w / 2f else k.toFloat()
            val y = if (steep) k.toFloat() else (rho - (k - w / 2f) * c) / s + h / 2f
            if (x < 0 || x >= w || y < 0 || y >= h) continue
            inside++
            if (onLine(normals, w, h, c, s, x, y)) hits++
        }
        return if (inside < w / 5) 0f else hits.toFloat() / inside
    }

    /** Follows a candidate across the picture and keeps it only if edges really lie along it. */
    private fun walk(normals: FloatArray, w: Int, h: Int, c: Float, s: Float, rho: Float): Pair<Int, Line>? {
        val steep = abs(c) > abs(s)
        var run = 0
        var gap = 0
        var start: Pair<Float, Float>? = null
        var longest = 0
        var ends: Line? = null
        for (k in 0 until if (steep) h else w) {
            val x = if (steep) (rho - (k - h / 2f) * s) / c + w / 2f else k.toFloat()
            val y = if (steep) k.toFloat() else (rho - (k - w / 2f) * c) / s + h / 2f
            if (onLine(normals, w, h, c, s, x, y)) {
                if (start == null) start = x to y
                run++
                gap = 0
                if (run > longest) {
                    longest = run
                    val from = start
                    ends = Line(from.first / w, from.second / h, x / w, y / h)
                }
            } else if (++gap > 4) {
                run = 0
                start = null
            }
        }
        return ends?.takeIf { longest >= w / 6 }?.let { longest to it }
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

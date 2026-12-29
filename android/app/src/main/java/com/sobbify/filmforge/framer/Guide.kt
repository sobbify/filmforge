package com.sobbify.filmforge.framer

import kotlin.math.abs
import kotlin.math.hypot

enum class Step { AIM, SURROUNDINGS, LEVEL, SHOOT }

/** What to draw and say. [anchor] is the thing being placed, [target] is where it belongs. */
data class Guidance(
    val step: Step,
    val text: String,
    val anchor: Pair<Float, Float>,
    val target: Pair<Float, Float>,
    val lines: List<Line> = emptyList(),
)

/**
 * Picks one thing in any scene and offers it several good places. It heads for whichever the
 * photographer is already closest to, and changes its mind when they clearly head for another.
 */
class Guide {
    private var name: String? = null
    private var anchor = 0.5f to 0.5f
    private var target = 0.5f to 0.5f
    private var places: List<Pair<Float, Float>> = emptyList()
    private var aimed = false
    private var lostSince = 0L

    fun reset() {
        name = null
        aimed = false
        lostSince = 0
    }

    /** [places] is only worked out when a lock starts. The first entry wins a near tie. */
    private class Found(val name: String, val at: Pair<Float, Float>, val places: () -> List<Pair<Float, Float>>)

    private val thirds = listOf(1f / 3, 2f / 3)

    /** Everything that could be framed, most wanted first. */
    private fun find(scene: Scene): List<Found> {
        val s = scene.subject
        val sun = scene.look.sun
        val horizon = scene.look.horizon
        val lead = scene.look.leadTo
        // A named subject, then the sun, then where lines lead, then what stands out, then the horizon.
        val all = ArrayList<Found>()
        if (s != null && s.kind != Kind.SHAPE) all.add(subject(scene, s))
        if (sun != null) all.add(Found("sun", sun) {
            val rows = if (horizon != null && horizon > sun.second) listOf(1f / 3, 0.45f) else listOf(1f / 3, 0.5f)
            val columns = if (scene.look.symmetry > 0.72f) listOf(0.5f) else listOf(1f / 3, 2f / 3, 0.5f)
            columns.flatMap { x -> rows.map { y -> x to y } }
        })
        if (lead != null) all.add(Found("vanishing point", lead) {
            if (scene.look.symmetry > 0.72f) listOf(0.5f to lead.second.coerceIn(1f / 3, 2f / 3))
            else thirds.flatMap { x -> thirds.map { y -> x to y } }
        })
        if (s != null && s.kind == Kind.SHAPE) all.add(subject(scene, s))
        if (horizon != null) all.add(Found("horizon", 0.5f to horizon) {
            // Both third lines are good. List first the one that gives room to the busier half.
            val rows = if (scene.look.skyDetail > 0.08f) listOf(2f / 3, 1f / 3) else listOf(1f / 3, 2f / 3)
            rows.map { 0.5f to it }
        })
        return all
    }

    private fun subject(scene: Scene, s: Subject): Found {
        val head = s.face ?: s.box
        val at = head.cx to head.cy
        return Found(if (s.kind == Kind.SHAPE) "subject" else s.name, at) {
            val list = ArrayList<Pair<Float, Float>>()
            // What the composer prefers comes first.
            val crop = Composer.frame(scene, null)?.crop ?: Box.FULL
            list.add(((at.first - crop.left) / crop.width).coerceIn(0.15f, 0.85f) to
                ((at.second - crop.top) / crop.height).coerceIn(0.15f, 0.85f))
            // A turned head wants the space in front of it.
            val columns = when {
                s.facing > 0.3f -> listOf(1f / 3)
                s.facing < -0.3f -> listOf(2f / 3)
                s.box.width > 0.55f || scene.look.symmetry > 0.72f -> listOf(0.5f)
                else -> thirds
            }
            val rows = if (s.face != null || s.kind == Kind.PERSON) listOf(1f / 3) else thirds
            for (x in columns) for (y in rows) list.add(x to y)
            list
        }
    }

    private fun distance(a: Pair<Float, Float>, b: Pair<Float, Float>) =
        hypot(if (name == "horizon") 0f else a.first - b.first, a.second - b.second)

    /** The phone turned between two looks: move the marker with it, in picture fractions. */
    fun nudge(dx: Float, dy: Float) {
        if (name == null) return
        anchor = (anchor.first + dx).coerceIn(0f, 1f) to (anchor.second + dy).coerceIn(0f, 1f)
    }

    fun rescale(ratio: Float) {
        anchor = 0.5f + (anchor.first - 0.5f) * ratio to 0.5f + (anchor.second - 0.5f) * ratio
    }

    /** @param moved how far the picture has shifted since [scene] was captured. */
    fun update(scene: Scene, now: Long, moved: Pair<Float, Float> = 0f to 0f): Guidance? {
        val all = find(scene)
        // Once locked, stay with that thing even if something more interesting turns up.
        var found = if (name == null) all.firstOrNull() else all.firstOrNull { it.name == name }
        if (found == null) {
            if (name == null) return null
            if (lostSince == 0L) lostSince = now
            if (now - lostSince < 4000) return guidance(scene)
            reset()
            found = all.firstOrNull() ?: return null
        }
        lostSince = 0
        val seen = (found.at.first + moved.first).coerceIn(0f, 1f) to (found.at.second + moved.second).coerceIn(0f, 1f)
        if (name == null) {
            name = found.name
            anchor = seen
            places = found.places()
            target = places.minBy { distance(anchor, it) + if (it == places.first()) 0f else 0.05f }
        } else {
            // Ease towards small corrections so the marker does not twitch; follow real jumps at once.
            val t = if (hypot(seen.first - anchor.first, seen.second - anchor.second) > 0.15f) 1f else 0.5f
            anchor = anchor.first + (seen.first - anchor.first) * t to anchor.second + (seen.second - anchor.second) * t
        }
        return guidance(scene)
    }

    /** The current instruction, worked out again from where the marker is now. */
    fun guidance(scene: Scene): Guidance? {
        val what = name ?: return null
        val nearest = places.minBy { distance(anchor, it) }
        if (distance(anchor, nearest) < distance(anchor, target) - 0.1f) target = nearest
        val across = if (what == "horizon") 0f else target.first - anchor.first
        val dy = target.second - anchor.second
        val off = hypot(across, dy)
        aimed = off < if (aimed) 0.13f else 0.08f
        fun say(step: Step, text: String) = Guidance(step, text, anchor, target, scene.look.lines)
        if (!aimed) {
            // To move something right in the picture, the camera turns left.
            val turn = if (abs(across) < 0.05f) null else if (across > 0) "left" else "right"
            val tilt = if (abs(dy) < 0.05f) null else if (dy > 0) "up" else "down"
            val words = listOfNotNull(turn, tilt).joinToString(" and ").ifEmpty { "closer to the ring" }
            val size = if (off < 0.18f) "A touch " else "Ease "
            return say(Step.AIM, "$size$words")
        }
        val horizon = scene.look.horizon
        if (what != "horizon" && horizon != null && abs(horizon - 0.5f) < 0.06f) {
            val line = if (scene.look.skyline) "buildings" else "horizon"
            return say(Step.SURROUNDINGS, "Nice. Try the $line a little off the middle, or just shoot")
        }
        val roll = scene.roll
        if (roll != null && abs(roll) in 1.8f..10f) {
            return say(Step.LEVEL, "Nearly there: level it a touch ${if (roll > 0) "anticlockwise" else "clockwise"}")
        }
        val lead = scene.look.leadTo
        return say(Step.SHOOT, when {
            what == "vanishing point" -> "The lines lead the eye in. Shoot"
            lead != null && hypot(lead.first - anchor.first, lead.second - anchor.second) < 0.18f ->
                "The lines point right at the $what. Shoot"
            lead != null -> "Good. Step sideways if you want the lines to meet the $what"
            abs(target.first - 0.5f) > 0.1f && what != "horizon" -> "On the thirds. Shoot"
            else -> "That's the frame. Shoot"
        })
    }
}

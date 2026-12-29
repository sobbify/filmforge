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
)

/**
 * Picks one thing in any scene, decides where it belongs, and walks the photographer there one
 * step at a time. The target is chosen once and then held, so it does not run away as the phone moves.
 */
class Guide {
    private var name: String? = null
    private var anchor = 0.5f to 0.5f
    private var target = 0.5f to 0.5f
    private var aimed = false
    private var lostSince = 0L

    fun reset() {
        name = null
        aimed = false
        lostSince = 0
    }

    /** [to] is only worked out when a new target is needed. */
    private class Found(val name: String, val at: Pair<Float, Float>, val to: () -> Pair<Float, Float>)

    private fun find(scene: Scene): Found? {
        val s = scene.subject
        val sun = scene.look.sun
        val horizon = scene.look.horizon
        // A named subject first, then the sun, then whatever stands out, then the horizon itself.
        if (s != null && s.kind != Kind.SHAPE) return subject(scene, s)
        if (sun != null) {
            val y = if (horizon != null && horizon > sun.second) 0.4f else 0.5f
            return Found("sun", sun) { 0.5f to y }
        }
        if (horizon != null) {
            // Give the room to whichever half has more going on: the land, or else the sky.
            val to = if (scene.look.skyDetail > 0.08f) 2f / 3 else 1f / 3
            return Found("horizon", 0.5f to horizon) { 0.5f to to }
        }
        if (s != null) return subject(scene, s)
        return null
    }

    private fun subject(scene: Scene, s: Subject): Found {
        val head = s.face ?: s.box
        val at = head.cx to head.cy
        return Found(if (s.kind == Kind.SHAPE) "subject" else s.name, at) {
            // No better crop means it already sits well, so hold it where it is.
            val crop = Composer.frame(scene, null)?.crop ?: Box.FULL
            ((at.first - crop.left) / crop.width).coerceIn(0.15f, 0.85f) to
                ((at.second - crop.top) / crop.height).coerceIn(0.15f, 0.85f)
        }
    }

    /** The phone turned between two looks: move the marker with it, in picture fractions. */
    fun nudge(dx: Float, dy: Float) {
        if (name == null) return
        anchor = (anchor.first + dx).coerceIn(0f, 1f) to (anchor.second + dy).coerceIn(0f, 1f)
    }

    fun rescale(ratio: Float) {
        anchor = 0.5f + (anchor.first - 0.5f) * ratio to 0.5f + (anchor.second - 0.5f) * ratio
    }

    fun update(scene: Scene, now: Long): Guidance? {
        val found = find(scene)
        if (found == null || (name != null && found.name != name)) {
            if (lostSince == 0L) lostSince = now
            // A missed frame or two keeps the lock. Longer than that and we start again.
            if (now - lostSince < 1500) return guidance(scene)
            reset()
        }
        if (found == null) return null
        lostSince = 0
        if (name == null) {
            name = found.name
            target = found.to()
        }
        anchor = found.at
        return guidance(scene)
    }

    /** The current instruction, worked out again from where the marker is now. */
    fun guidance(scene: Scene): Guidance? {
        val what = name ?: return null
        val dx = target.first - anchor.first
        // A horizon only cares about height.
        val across = if (what == "horizon") 0f else dx
        val dy = target.second - anchor.second
        val off = hypot(across, dy)
        // Easy to stay locked, a little harder to get there, so it does not chatter.
        aimed = off < if (aimed) 0.1f else 0.055f
        fun say(step: Step, text: String) = Guidance(step, text, anchor, target)
        if (!aimed) {
            // To move something right in the picture, the camera turns left.
            val turn = if (abs(across) < 0.04f) null else if (across > 0) "left" else "right"
            val tilt = if (abs(dy) < 0.04f) null else if (dy > 0) "up" else "down"
            val words = listOfNotNull(turn?.let { "turn $it" }, tilt?.let { "tilt $it" }).joinToString(" and ")
                .ifEmpty { "nudge it into the ring" }
            return say(Step.AIM, "${words.replaceFirstChar { it.uppercase() }} to place the $what")
        }
        val horizon = scene.look.horizon
        if (what != "horizon" && horizon != null && abs(horizon - 0.5f) < 0.07f) {
            val line = if (scene.look.skyline) "buildings" else "horizon"
            return say(Step.SURROUNDINGS,
                "Locked. Shoot, or crouch or raise the phone to get the $line off the middle")
        }
        val roll = scene.roll
        if (roll != null && abs(roll) in 1.3f..10f) {
            return say(Step.LEVEL, "Locked. Now level: turn ${if (roll > 0) "anticlockwise" else "clockwise"}")
        }
        return say(Step.SHOOT, "Locked on the $what. Shoot")
    }
}

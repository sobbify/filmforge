package com.sobbify.filmforge.framer

import kotlin.math.abs
import kotlin.math.roundToInt

/** A short lesson: the idea, and something to go and do with the camera. */
data class Lesson(val topic: Topic, val idea: String, val exercise: String)

/** What the photographer is told after a shot. */
data class Review(val score: Int, val good: List<String>, val next: Tip?)

object Teaching {
    /** Good shots needed to finish a practice. */
    const val GOAL = 3

    val lessons = listOf(
        Lesson(Topic.PLACEMENT, "A subject a third of the way in leaves room for the place around it. The centre is for calm, formal pictures.",
            "Photograph one person or object with them on the left or right third."),
        Lesson(Topic.HEADROOM, "Eyes about a third from the top usually feel settled. Empty sky above a head shrinks the person.",
            "Take portraits with the eyes near the upper third."),
        Lesson(Topic.LOOK_ROOM, "Leave more space in front of a face than behind it, so the gaze has somewhere to go.",
            "Ask someone to look sideways and give them room on that side."),
        Lesson(Topic.EDGES, "Edges cut things. Keep the whole subject in, or crop so boldly that it looks meant.",
            "Before you shoot, run your eye round all four sides."),
        Lesson(Topic.LEVEL, "A nearly level horizon reads as a mistake. Make it level, or tilt it clearly.",
            "Shoot level pictures with a horizon, table or doorway in them."),
        Lesson(Topic.BACKGROUND, "Anything bright or busy behind the subject competes with it.",
            "Move your feet or crouch until the background is quiet."),
        Lesson(Topic.SPACE, "Empty space helps when it is calm and deliberate. Otherwise, come closer.",
            "Fill more of the frame with your subject."),
    )

    /** 100 means the composer has nothing to add. It is a guide, not a verdict on the picture. */
    fun score(tips: List<Tip>) = (100 - tips.sumOf { it.weight.toDouble() * 35 }.roundToInt()).coerceIn(20, 100)

    /** Things already working, so that the coach does more than find fault. */
    fun strengths(scene: Scene, tips: List<Tip>): List<String> {
        val bad = tips.mapTo(HashSet()) { it.topic }
        val good = ArrayList<String>()
        val roll = scene.roll
        if (roll != null && abs(roll) < 1.3f) good.add("The camera is level.")
        val s = scene.subject ?: return good
        val box = s.box
        val head = s.face ?: box
        if (abs(head.cx - 1f / 3) < 0.08f || abs(head.cx - 2f / 3) < 0.08f) good.add("The subject sits on a third.")
        if (s.face != null && abs(s.face.cy - 1f / 3) < 0.09f) good.add("The face is on the upper third.")
        if (abs(s.facing) > 0.3f && Topic.LOOK_ROOM !in bad) good.add("The face has room to look into.")
        if (Topic.EDGES !in bad && box.left > 0.03f && box.right < 0.97f && box.top > 0.03f) good.add("The subject has air around it.")
        if (scene.look.symmetry > 0.75f && abs(box.cx - 0.5f) < 0.04f) good.add("Strong, centred symmetry.")
        return good
    }

    /** The scene as it looks inside [crop], so that an accepted frame is judged rather than the whole view. */
    fun cropped(scene: Scene, crop: Box): Scene {
        fun move(b: Box) = Box(
            (b.left - crop.left) / crop.width, (b.top - crop.top) / crop.height,
            (b.right - crop.left) / crop.width, (b.bottom - crop.top) / crop.height,
        ).clamped()
        fun move(s: Subject) = s.copy(box = move(s.box), face = s.face?.let { move(it) })
        return scene.copy(
            subject = scene.subject?.let { move(it) },
            others = scene.others.map { move(it) }.filter { it.box.area > 0f },
            regions = scene.regions.map { it.copy(box = move(it.box)) }.filter { it.box.area > 0f },
            // Symmetry and lines were measured on the whole view.
            look = scene.look.copy(symmetry = 0f, leadTo = null),
            aspect = scene.aspect * crop.width / crop.height,
        )
    }

    fun review(scene: Scene): Review {
        val tips = Composer.advise(scene).tips
        return Review(score(tips), strengths(scene, tips).take(2), tips.firstOrNull())
    }

    /** How recent shots have gone, or null before there are enough to say. */
    fun trend(scores: List<Int>): String? {
        if (scores.size < 4) return null
        val recent = scores.takeLast(scores.size / 2).average()
        val before = scores.dropLast(scores.size / 2).average()
        val way = when {
            recent - before > 4 -> "improving"
            before - recent > 4 -> "slipping a little"
            else -> "steady"
        }
        return "Last ${scores.size} shots average ${scores.average().roundToInt()}, $way."
    }

    /** Whether a shot counts towards practising [topic]. */
    fun passes(topic: Topic, scene: Scene): Boolean {
        if (topic == Topic.LEVEL) return scene.roll?.let { abs(it) < 1.3f } == true
        val s = scene.subject ?: return false
        if (Composer.advise(scene).tips.any { it.topic == topic }) return false
        val head = s.face ?: s.box
        return when (topic) {
            Topic.PLACEMENT -> abs(head.cx - 1f / 3) < 0.09f || abs(head.cx - 2f / 3) < 0.09f
            Topic.HEADROOM -> s.face != null && abs(s.face.cy - 1f / 3) < 0.11f
            Topic.LOOK_ROOM -> abs(s.facing) > 0.3f
            Topic.SPACE -> s.box.area > 0.12f
            else -> true
        }
    }
}

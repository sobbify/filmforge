package com.sobbify.filmforge.framer

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

enum class Topic(val title: String) {
    LIGHT("Light"),
    LEVEL("Level"),
    EDGES("Edges"),
    HEADROOM("Headroom"),
    LOOK_ROOM("Looking room"),
    SPACE("Empty space"),
    BACKGROUND("Background"),
    PLACEMENT("Placement"),
    LINES("Leading lines"),
    SYMMETRY("Symmetry"),
}

/** One piece of advice. [moveX] and [moveY] say where the subject should end up, in picture fractions. */
data class Tip(
    val topic: Topic,
    val short: String,
    val noticed: String,
    val why: String,
    val suggestion: String,
    val weight: Float,
    val moveX: Float = 0f,
    val moveY: Float = 0f,
)

data class Scene(
    val subject: Subject?,
    val others: List<Subject>,
    val look: Look,
    val regions: List<Region>,
    /** Degrees the phone is rolled, clockwise positive. Null when pointing up or down. */
    val roll: Float?,
    /** Picture width over height. */
    val aspect: Float,
)

/** A suggested crop, and how much better the composer thinks it is. */
data class Framing(val crop: Box, val gain: Float)

data class Advice(val tips: List<Tip>, val framing: Framing?, val note: String?)

object Composer {
    private const val SUGGEST_AT = 0.13f

    /**
     * @param shape wanted crop width / height in pixels, or null to keep the picture's own.
     */
    fun advise(scene: Scene, shape: Float? = null): Advice {
        if (scene.look.brightness < 0.1f) {
            return Advice(
                listOfNotNull(level(scene), Tip(Topic.LIGHT, "Very dark",
                    "There is very little light in the frame.",
                    "Detail and colour fall apart, and I cannot read the composition reliably.",
                    "Add light, turn towards a window or lamp, or brace the phone.", 0.9f)),
                null, "Too dark to judge framing",
            )
        }
        val tips = ArrayList<Tip>()
        level(scene)?.let(tips::add)
        val s = scene.subject
        if (s != null) subjectTips(scene, s, tips) else if (scene.look.symmetry > 0.75f) {
            tips.add(Tip(Topic.SYMMETRY, "Nice symmetry", "Left and right nearly mirror each other.",
                "Exact symmetry reads as deliberate; a slight offset reads as a mistake.",
                "Stand square to the scene and put the mirror line in the middle.", 0.3f))
        }
        val framing = frame(scene, shape)
        return Advice(tips.sortedByDescending { it.weight }, framing, if (s == null) "No clear subject" else null)
    }

    private fun level(scene: Scene): Tip? {
        val roll = scene.roll ?: return null
        // A large tilt is a choice; a small one is almost always an accident.
        if (abs(roll) < 1.3f || abs(roll) > 10f) return null
        val way = if (roll > 0) "anticlockwise" else "clockwise"
        return Tip(Topic.LEVEL, "Tilted %.0f°".format(abs(roll)),
            "The phone is rolled about %.0f° off level.".format(abs(roll)),
            "A slight slope in the horizon or walls looks accidental and unsettles the frame.",
            "Turn the phone a little $way, or tilt it much further if you want a slanted shot.",
            0.55f + min(abs(roll), 8f) / 40)
    }

    private fun closeUp(s: Subject) = s.box.area > 0.45f

    private fun symmetrical(scene: Scene, s: Subject) = scene.look.symmetry > 0.72f && abs(s.box.cx - 0.5f) < 0.1f

    private fun subjectTips(scene: Scene, s: Subject, tips: MutableList<Tip>) {
        val box = s.box
        val face = s.face
        val name = if (s.kind == Kind.SHAPE) "subject" else s.name
        val head = face ?: box

        if (face != null && (face.left < 0.02f || face.right > 0.98f || face.top < 0.015f)) {
            tips.add(Tip(Topic.EDGES, "Face at the edge", "The face is touching the edge of the frame.",
                "A clipped face pulls the eye out of the picture.",
                "Step back or re-aim so the whole head has a little air.", 0.85f,
                moveX = if (face.left < 0.02f) 0.1f else if (face.right > 0.98f) -0.1f else 0f,
                moveY = if (face.top < 0.015f) 0.08f else 0f))
        } else if (!closeUp(s) && s.kind != Kind.SHAPE) {
            val left = box.left < 0.01f
            val right = box.right > 0.99f
            if (left != right && box.width < 0.6f) {
                tips.add(Tip(Topic.EDGES, "Cut off", "The $name runs out of the ${if (left) "left" else "right"} side.",
                    "A part cut by accident can look like the shot was rushed.",
                    "Include all of it, or crop in boldly so the cut looks meant.", 0.5f,
                    moveX = if (left) 0.12f else -0.12f))
            }
        }

        if (s.kind == Kind.PERSON && !closeUp(s)) {
            val above = head.top
            if (above > 0.34f && box.height < 0.62f && box.area > 0.05f && scene.others.isEmpty()) {
                tips.add(Tip(Topic.HEADROOM, "Lots of headroom", "There is a wide band of space above the head.",
                    "Space that shows nothing makes the person feel small and low in the frame.",
                    "Tilt down a little, unless the sky or wall up there is part of the story.", 0.6f,
                    moveY = -(above - 0.14f)))
            } else if (face != null && face.top in 0.015f..0.035f) {
                tips.add(Tip(Topic.HEADROOM, "Tight headroom", "The top of the head almost meets the edge.",
                    "A sliver of space reads as squeezed.",
                    "Either give a bit more room above or crop into the hair on purpose.", 0.45f, moveY = 0.06f))
            }
        }

        if (abs(s.facing) > 0.3f && !closeUp(s)) {
            val ahead = if (s.facing > 0) 1f - head.right else head.left
            val behind = if (s.facing > 0) head.left else 1f - head.right
            if (ahead < behind * 0.7f) {
                val side = if (s.facing > 0) "right" else "left"
                tips.add(Tip(Topic.LOOK_ROOM, "Room to look", "The face is turned to the $side, with less space there than behind.",
                    "Eyes lead the viewer. Space in front of them feels natural; a near edge feels like a wall.",
                    "Shift the frame $side so the person sits nearer the other side.", 0.65f,
                    moveX = if (s.facing > 0) -min(0.2f, behind - ahead) else min(0.2f, behind - ahead)))
            }
        }

        if (symmetrical(scene, s)) {
            if (abs(box.cx - 0.5f) > 0.035f) {
                tips.add(Tip(Topic.SYMMETRY, "Centre it", "The scene mirrors itself but the $name sits just off the middle.",
                    "In a symmetrical frame a near miss stands out.", "Move until it sits dead centre.", 0.6f,
                    moveX = 0.5f - box.cx))
            }
            return
        }

        val others = scene.others.count { it.box.area > box.area * 0.3f }
        val tiny = box.area < 0.035f
        val onThird = abs(box.cx - 1f / 3) < 0.09f || abs(box.cx - 2f / 3) < 0.09f
        if (tiny && !onThird) {
            tips.add(Tip(Topic.SPACE, "Subject is small", "The $name fills only a small part of the frame.",
                "The viewer may not know what to look at.",
                "Come closer, or keep it small on purpose and set it against calm space to one side.", 0.5f))
        }

        val distraction = scene.regions.firstOrNull { r ->
            r.box.overlap(box) < r.box.area * 0.2f && r.box.area in 0.004f..0.12f && r.weight > 6f &&
                (r.box.left < 0.02f || r.box.right > 0.98f || r.box.top < 0.02f || r.box.bottom > 0.98f)
        }
        if (distraction != null) {
            val left = distraction.box.cx < 0.5f
            tips.add(Tip(Topic.BACKGROUND, "Edge distraction", "Something bright or busy pokes in at the ${if (left) "left" else "right"}.",
                "The eye goes to odd shapes at the border before it settles on your subject.",
                "Recompose to leave it out, or include all of it.", 0.48f, moveX = if (left) -0.1f else 0.1f))
        } else if (scene.look.clutter > 0.3f && box.area < 0.4f) {
            tips.add(Tip(Topic.BACKGROUND, "Busy background", "There is a lot of detail all around the $name.",
                "Detail competes for attention and flattens the sense of depth.",
                "Try another angle, a lower viewpoint, or move closer.", 0.42f))
        }

        val lead = scene.look.leadTo
        if (lead != null && hypot(lead.first - box.cx, lead.second - box.cy) > 0.3f) {
            tips.add(Tip(Topic.LINES, "Follow the lines", "Strong lines in the scene meet away from the $name.",
                "Lines carry the eye; whatever sits where they meet gets noticed first.",
                "Move so the $name sits where the lines point, if that is the story.", 0.4f,
                moveX = (lead.first - box.cx) * 0.6f, moveY = (lead.second - box.cy) * 0.6f))
        }

        // Centred subjects are often right. Only mention placement gently, when nothing supports the centre.
        if (others == 0 && !closeUp(s) && box.width < 0.45f && !tiny && abs(box.cx - 0.5f) < 0.06f && abs(s.facing) < 0.3f) {
            val toRight = scene.regions.sumOf { if (it.box.cx > 0.5f) it.weight.toDouble() else 0.0 }
            val toLeft = scene.regions.sumOf { if (it.box.cx < 0.5f) it.weight.toDouble() else 0.0 }
            val target = if (toRight >= toLeft) 1f / 3 else 2f / 3
            tips.add(Tip(Topic.PLACEMENT, "Try off-centre", "The $name is right in the middle.",
                "The centre is direct and calm. Off to one side gives more sense of place.",
                "Try it a third of the way across, or keep it centred if you want it formal.", 0.3f,
                moveX = target - box.cx))
        }
    }

    /** How good a crop is for this scene. Only differences between crops mean anything. */
    fun score(scene: Scene, crop: Box): Float {
        val s = scene.subject ?: return 0f
        val box = s.box
        val kept = if (box.area > 0f) box.overlap(crop) / box.area else 0f
        // Everything below is measured inside the crop.
        fun x(v: Float) = (v - crop.left) / crop.width
        fun y(v: Float) = (v - crop.top) / crop.height
        val face = s.face
        val head = face ?: box
        val focusX = x(head.cx)
        val focusY = y(if (s.kind == Kind.PERSON) head.cy else box.cy)
        var total = 0f

        // Something that fills the frame belongs in the middle; thirds are for smaller subjects.
        val columns = if (symmetrical(scene, s) || box.width / crop.width > 0.55f) floatArrayOf(0.5f) else floatArrayOf(1f / 3, 0.5f, 2f / 3)
        val across = columns.minOf { abs(focusX - it) + if (it == 0.5f && columns.size > 1) 0.04f else 0f }
        val rows = if (s.kind == Kind.PERSON) floatArrayOf(1f / 3, 0.42f) else floatArrayOf(1f / 3, 0.5f, 2f / 3)
        val down = rows.minOf { abs(focusY - it) }
        total -= across * 0.9f + down * 0.7f

        // A frame edge through the neck, knees or ankles of a person looks like an accident.
        if (s.kind == Kind.PERSON && box.height > 0f) {
            val cut = (crop.bottom - box.top) / box.height
            val neck = face?.let { (it.bottom - box.top) / box.height }
            if ((cut > 0.7f && cut < 0.8f) || (cut > 0.9f && cut < 0.995f) ||
                (neck != null && abs(cut - neck) < 0.05f)
            ) total -= 0.25f
        }

        if (s.kind == Kind.PERSON && !closeUp(s)) {
            val above = y(head.top)
            total -= max(0f, above - 0.24f) * 1.4f + max(0f, 0.05f - above) * 2f
        }
        if (abs(s.facing) > 0.3f) total += (0.5f - focusX) * s.facing * 0.8f

        // Losing part of the subject, or of the other people in the picture, is expensive.
        total -= (1f - kept) * 4f
        for (o in scene.others) if (o.box.area > 0.02f) total -= (1f - o.box.overlap(crop) / o.box.area) * 0.8f

        // A tidier border: distractions cut out entirely help, ones sliced by the edge hurt.
        for (r in scene.regions.drop(1).take(4)) {
            if (r.box.overlap(box) > r.box.area * 0.3f || r.box.area <= 0f) continue
            val inside = r.box.overlap(crop) / r.box.area
            if (inside > 0.1f && inside < 0.9f) total -= 0.12f
            if (inside <= 0.1f) total += 0.08f
        }

        // The subject may grow a little, but cropping costs resolution and context.
        val share = if (crop.area > 0f) box.area / crop.area else 0f
        total += min(share, 0.3f) * 0.5f
        total -= (1f - crop.area) * 0.45f
        return total
    }

    /** The largest box of the wanted shape, centred, as fractions of the picture. */
    fun largest(aspect: Float, shape: Float?): Box {
        val relative = (shape ?: aspect) / aspect
        val w = min(1f, relative)
        val h = min(1f, 1f / relative)
        return Box((1 - w) / 2, (1 - h) / 2, (1 + w) / 2, (1 + h) / 2)
    }

    fun frame(scene: Scene, shape: Float?): Framing? {
        val whole = largest(scene.aspect, shape)
        val main = scene.subject ?: return shape?.let { Framing(whole, 0f) }
        // Several people of similar size are one subject: frame the group, not whoever was picked.
        val company = if (main.kind != Kind.PERSON) emptyList() else
            scene.others.filter { it.kind == Kind.PERSON && it.box.area > main.box.area * 0.35f }
        val s = if (company.isEmpty()) main else main.copy(
            box = company.fold(main.box) { all, o ->
                Box(min(all.left, o.box.left), min(all.top, o.box.top), max(all.right, o.box.right), max(all.bottom, o.box.bottom))
            },
            face = null, facing = 0f,
        )
        @Suppress("NAME_SHADOWING")
        val scene = scene.copy(subject = s, others = scene.others - company.toSet())
        var best = whole
        var bestScore = -Float.MAX_VALUE
        var centred = whole
        var centredScore = -Float.MAX_VALUE
        for (scale in floatArrayOf(1f, 0.92f, 0.84f, 0.76f, 0.68f, 0.6f)) {
            val w = whole.width * scale
            val h = whole.height * scale
            for (i in 0..12) for (j in 0..12) {
                val l = (1f - w) * i / 12
                val t = (1f - h) * j / 12
                val crop = Box(l, t, l + w, t + h)
                val value = score(scene, crop)
                if (value > bestScore) {
                    best = crop
                    bestScore = value
                }
                if (scale == 1f && crop.iou(whole) > centred.iou(whole) - 1e-4f && crop.iou(whole) > 0.97f && value > centredScore) {
                    centred = crop
                    centredScore = value
                }
            }
        }
        // Settle between the grid points, so the frame lands where it should and not merely nearby.
        var step = 0.02f
        repeat(3) {
            val from = best
            for (dx in -1..1) for (dy in -1..1) for (grow in -1..1) {
                val w = from.width * (1 + grow * step)
                val h = from.height * (1 + grow * step)
                if (w > whole.width + 1e-4f || h > whole.height + 1e-4f || w < whole.width * 0.6f - 1e-4f) continue
                val l = (from.cx - w / 2 + dx * step).coerceIn(0f, max(0f, 1f - w))
                val t = (from.cy - h / 2 + dy * step).coerceIn(0f, max(0f, 1f - h))
                val crop = Box(l, t, l + w, t + h)
                val value = score(scene, crop)
                if (value > bestScore) {
                    best = crop
                    bestScore = value
                }
            }
            step /= 2
        }
        val gain = bestScore - score(scene, whole)
        return when {
            gain >= SUGGEST_AT && s.box.area < 0.6f -> Framing(best, gain)
            // A chosen shape is always shown, placed as well as it can be.
            shape != null -> Framing(best, gain)
            else -> null
        }
    }
}

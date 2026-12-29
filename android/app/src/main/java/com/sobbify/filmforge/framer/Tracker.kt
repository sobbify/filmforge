package com.sobbify.filmforge.framer

/** Keeps the same subject from frame to frame, and steadies its box. */
class Tracker {
    private var current: Subject? = null
    private var missed = 0
    private var stronger = 0
    private var chosenByHand = false

    fun reset() {
        current = null
        missed = 0
        stronger = 0
        chosenByHand = false
    }

    /** The zoom changed: move the followed subject with the picture instead of forgetting it. */
    fun rescale(ratio: Float) {
        current = current?.let { s ->
            s.copy(box = AutoZoom.rescale(s.box, ratio), face = s.face?.let { AutoZoom.rescale(it, ratio) })
        }
        missed = 0
    }

    /** The photographer tapped here: follow whatever is under the finger. */
    fun choose(x: Float, y: Float, seen: List<Subject>) {
        val hit = seen.filter { x in it.box.left..it.box.right && y in it.box.top..it.box.bottom }
            .minByOrNull { it.box.area } ?: return
        current = hit
        missed = 0
        chosenByHand = true
    }

    private fun worth(s: Subject): Float {
        val dx = s.box.cx - 0.5f
        val dy = s.box.cy - 0.5f
        val central = 1f - (dx * dx + dy * dy)
        val kind = when (s.kind) {
            Kind.PERSON -> 2.2f
            Kind.ANIMAL -> 1.9f
            Kind.OBJECT -> 1f
            Kind.SHAPE -> 0.8f
        }
        return kind * (kotlin.math.sqrt(s.box.area) + 0.1f) * s.score * central + if (s.face != null) 0.3f else 0f
    }

    /**
     * Holds on to one subject. Another takes over only if it stays far stronger for several looks,
     * or the first has been gone for a while. A subject chosen by tap is never traded away.
     */
    fun update(seen: List<Subject>): Subject? {
        val before = current
        // The detector's names waver (cup, bowl), so go by place, with the name as a tie-breaker.
        fun match(s: Subject, b: Subject) = s.box.iou(b.box) + if (s.name == b.name) 0.15f else 0f
        val same = before?.let { b ->
            seen.filter {
                it.box.iou(b.box) > 0.25f ||
                    (it.name == b.name && kotlin.math.hypot(it.box.cx - b.box.cx, it.box.cy - b.box.cy) < 0.2f)
            }.maxByOrNull { match(it, b) }
        }
        val best = seen.maxByOrNull(::worth)
        if (before != null && same == null) {
            if (++missed <= (if (chosenByHand) 20 else 10)) return before
        }
        if (same != null && !chosenByHand && best != null && best !== same && worth(best) > worth(same) * 1.8f) {
            stronger++
        } else stronger = 0
        val next = if (same != null && stronger < 6) same else best.also {
            chosenByHand = false
            stronger = 0
        }
        missed = 0
        current = next?.let { n ->
            if (before != null && n === same) {
                n.copy(
                    name = before.name, kind = before.kind,
                    box = before.box.towards(n.box, 0.6f), facing = before.facing + (n.facing - before.facing) * 0.5f,
                )
            } else n
        }
        return current
    }
}

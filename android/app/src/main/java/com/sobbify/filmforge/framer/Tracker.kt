package com.sobbify.filmforge.framer

/** Keeps the same subject from frame to frame, and steadies its box. */
class Tracker {
    private var current: Subject? = null
    private var missed = 0
    private var chosenByHand = false

    fun reset() {
        current = null
        missed = 0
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

    fun update(seen: List<Subject>): Subject? {
        val before = current
        val same = before?.let { b ->
            seen.filter { it.name == b.name }.maxByOrNull { it.box.iou(b.box) }?.takeIf { it.box.iou(b.box) > 0.2f }
        }
        val best = seen.maxByOrNull(::worth)
        // Change subject only for a clearly better one, so that advice does not flip about.
        val next = when {
            same != null && (chosenByHand || best == null || worth(best) < worth(same) * 1.35f) -> same
            same == null && before != null && missed < 3 -> {
                missed++
                return before
            }
            else -> best.also { chosenByHand = false }
        }
        missed = 0
        current = next?.let { n ->
            if (before != null && before.name == n.name && before.box.iou(n.box) > 0.4f) {
                n.copy(box = before.box.towards(n.box, 0.6f), facing = before.facing + (n.facing - before.facing) * 0.5f)
            } else n
        }
        return current
    }
}

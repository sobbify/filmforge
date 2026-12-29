package com.sobbify.filmforge.framer

/** What has been shown and learnt, per topic. */
class Progress(val shown: MutableMap<Topic, Int> = HashMap(), val solved: MutableMap<Topic, Int> = HashMap()) {
    /** After fixing something a few times unaided, a short reminder is enough. */
    fun familiar(topic: Topic) = (solved[topic] ?: 0) >= 3
}

/**
 * Decides which single tip is on screen. A tip must hold for a moment before it appears and then
 * stays put for a while, so the advice never flickers.
 */
class Coach(val progress: Progress = Progress()) {
    private val since = HashMap<Topic, Long>()
    private var shown: Tip? = null
    private var shownAt = 0L
    private var goneAt = 0L
    val muted = HashSet<Topic>()
    private val dismissed = HashMap<Topic, Long>()

    var current: Tip? = null
        private set

    /** The topic being practised goes to the front of the queue. */
    var focus: Topic? = null

    fun reset() {
        since.clear()
        shown = null
        current = null
    }

    /** Not now: stay quiet about this for half a minute. */
    fun dismiss(now: Long) {
        current?.let { dismissed[it.topic] = now + 30_000 }
        reset()
    }

    /** @return true when the photographer has just fixed the tip that was showing. */
    fun update(tips: List<Tip>, now: Long): Boolean {
        val live = tips.filter { it.topic !in muted && (dismissed[it.topic] ?: 0) <= now }
            .sortedByDescending { it.weight + if (it.topic == focus) 1f else 0f }
        since.keys.retainAll(live.map { it.topic }.toSet())
        for (t in live) since.putIfAbsent(t.topic, now)
        var solved = false

        val showing = shown
        if (showing != null) {
            val again = live.firstOrNull { it.topic == showing.topic }
            if (again != null) {
                goneAt = 0
                shown = again
                val urgent = live.firstOrNull { it.weight >= again.weight + 0.25f && now - since.getValue(it.topic) >= 1200 }
                if (urgent != null && now - shownAt >= 2500) show(urgent, now)
            } else {
                if (goneAt == 0L) goneAt = now
                if (now - goneAt >= 1200) {
                    // Gone while the subject is still there to judge: it was put right.
                    if (goneAt - shownAt >= 1500 && showing.topic != Topic.LIGHT) {
                        progress.solved.merge(showing.topic, 1, Int::plus)
                        solved = true
                    }
                    shown = null
                }
            }
        }
        if (shown == null) live.firstOrNull { now - since.getValue(it.topic) >= 1200 }?.let { show(it, now) }
        current = shown
        return solved
    }

    private fun show(tip: Tip, now: Long) {
        progress.shown.merge(tip.topic, 1, Int::plus)
        shown = tip
        shownAt = now
        goneAt = 0
    }
}

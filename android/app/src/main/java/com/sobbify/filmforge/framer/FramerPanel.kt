package com.sobbify.filmforge.framer

import android.app.Activity
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import com.sobbify.filmforge.Ui
import com.sobbify.filmforge.Ui.dp
import com.sobbify.filmforge.Ui.label
import com.sobbify.filmforge.Ui.pill
import com.sobbify.filmforge.Ui.rounded
import com.sobbify.filmforge.Ui.sheet
import com.sobbify.filmforge.Ui.sheetRow

/**
 * The words and buttons: a small indicator, one short tip that opens into its explanation, and
 * the accept or refuse row for a suggested frame.
 */
class FramerPanel(
    private val activity: Activity,
    frame: FrameLayout,
    private val overlay: FramerOverlay,
    private val controller: () -> FramerController?,
    private val changed: () -> Unit,
) {
    private var state = FramerState()
    private var open: Tip? = null
    private var demo = false
    private var hidden = false
    private var verdict: Pair<Review, String?>? = null
    private val dismissVerdict = Runnable { verdict = null; draw() }

    private fun dp(v: Int) = activity.dp(v)
    private fun dim() = activity.rounded(Color.argb(200, 20, 20, 20), 18)

    private val badge = activity.label("AI", 12f).apply {
        gravity = Gravity.CENTER
        background = dim()
        contentDescription = "AI Framer settings"
        setOnClickListener { options() }
    }
    private val chip = activity.label("", 13f).apply {
        background = dim()
        setPadding(dp(14), dp(10), dp(14), dp(10))
        setOnClickListener { state.tip?.let { open = it; draw() } }
    }
    private val card = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        isClickable = true
        background = activity.rounded(Color.argb(232, 20, 20, 20), 24)
        setPadding(dp(18), dp(14), dp(18), dp(10))
    }
    private val result = activity.label("", 13f).apply {
        background = activity.rounded(Color.argb(232, 20, 20, 20), 20)
        setPadding(dp(16), dp(12), dp(16), dp(12))
        setOnClickListener { verdict = null; draw() }
    }
    private val actions = LinearLayout(activity).apply { gravity = Gravity.CENTER }
    private val use = activity.pill("Use frame", Ui.PAPER, Ui.INK) { controller()?.accept() }
    private val no = activity.pill("No", Color.argb(200, 20, 20, 20)) { controller()?.refuse() }

    init {
        frame.addView(badge, FrameLayout.LayoutParams(dp(40), dp(32), Gravity.TOP or Gravity.START).apply {
            setMargins(dp(12), dp(12), 0, 0)
        })
        frame.addView(chip, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            setMargins(dp(56), dp(12), dp(56), 0)
        })
        frame.addView(card, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP).apply {
            setMargins(dp(8), dp(52), dp(8), 0)
        })
        frame.addView(result, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM).apply {
            setMargins(dp(8), 0, dp(8), dp(108))
        })
        actions.addView(no, LinearLayout.LayoutParams(WRAP_CONTENT, dp(36)).apply { marginEnd = dp(8) })
        actions.addView(use, LinearLayout.LayoutParams(WRAP_CONTENT, dp(36)))
        frame.addView(actions, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(60)
        })
        draw()
    }

    fun show(next: FramerState) {
        state = next
        draw()
    }

    private var lastStep: Step? = null
    private var praiseUntil = 0L

    /** A small reward for fixing something: a tick under the finger and a word. */
    fun praise() {
        if (hidden) return
        praiseUntil = android.os.SystemClock.elapsedRealtime() + 1500
        chip.performHapticFeedback(android.view.HapticFeedbackConstants.CONTEXT_CLICK)
        chip.postDelayed({ draw() }, 1550)
        draw()
    }

    /** Shows the critique of the last shot for a few seconds. */
    fun review(next: Pair<Review, String?>?) {
        verdict = next ?: return
        result.removeCallbacks(dismissVerdict)
        result.postDelayed(dismissVerdict, 7000)
        draw()
    }

    /** Stays out of the way of the other cards. */
    fun hide(value: Boolean) {
        hidden = value
        draw()
    }

    private fun draw() {
        val c = controller()
        val on = c != null && c.settings.enabled && !hidden
        val tip = state.tip?.takeIf { on && (c!!.settings.mode != Mode.AUTO || it.topic == Topic.LEVEL || it.topic == Topic.LIGHT) }
        if (open != null && (!on || tip == null || tip.topic != open?.topic)) {
            // The advice was followed or went away.
            open = null
            demo = false
        }
        overlay.visibility = if (on) View.VISIBLE else View.GONE
        if (c != null) overlay.show(state, c.settings, state.tip?.let { c.progress().familiar(it.topic) } == true, demo)
        badge.visibility = if (on) View.VISIBLE else View.GONE

        val shown = open
        chip.visibility = if (on && shown == null && (tip != null || state.note != null)) View.VISIBLE else View.GONE
        chip.text = when {
            tip == null -> state.note.orEmpty()
            c?.settings?.mode == Mode.LEARN && !c.progress().familiar(tip.topic) -> "${tip.short}. ${tip.noticed}"
            else -> tip.short
        }
        if (on && shown == null && android.os.SystemClock.elapsedRealtime() < praiseUntil) {
            chip.visibility = View.VISIBLE
            chip.text = "✓ Nicely fixed"
        }
        val guidance = state.guidance
        if (on && shown == null && guidance != null) {
            chip.visibility = View.VISIBLE
            chip.text = guidance.text
            // A tick under the finger the moment it locks.
            if (lastStep == Step.AIM && guidance.step != Step.AIM) {
                chip.performHapticFeedback(android.view.HapticFeedbackConstants.CONTEXT_CLICK)
            }
        }
        lastStep = guidance?.step
        card.visibility = if (on && shown != null) View.VISIBLE else View.GONE
        if (shown != null && card.tag != shown.topic) fill(shown)
        card.tag = shown?.topic
        badge.text = state.score?.toString() ?: "AI"

        val last = verdict
        result.visibility = if (on && shown == null && last != null) View.VISIBLE else View.GONE
        if (last != null) {
            val (review, progress) = last
            result.text = listOfNotNull(
                "Last shot: ${review.score}/100",
                progress,
                review.good.joinToString("\n") { "✓ $it" }.ifEmpty { null },
                review.next?.let { "Next time: ${it.suggestion}" },
            ).joinToString("\n")
        }

        val offer = on && c!!.settings.mode != Mode.LEARN && (state.crop != null || state.straighten != 0f)
        actions.visibility = if (state.guidance != null) View.GONE else if (offer || (on && demo && state.crop != null) || (on && state.locked)) View.VISIBLE else View.GONE
        use.visibility = if (state.locked) View.GONE else View.VISIBLE
        use.text = if (state.crop == null) "Level it" else "Use frame"
        no.text = if (state.locked) "Framed copy on · Clear" else "No"
    }

    private fun fill(tip: Tip) {
        card.removeAllViews()
        fun part(title: String, body: String) {
            card.addView(activity.label(title, 11f, Ui.MUTED))
            card.addView(activity.label(body, 14f).apply { setPadding(0, dp(2), 0, dp(10)) })
        }
        card.addView(activity.label(tip.topic.title, 17f).apply { setPadding(0, 0, 0, dp(10)) })
        part("I noticed", tip.noticed)
        part("Why it matters", tip.why)
        part("Try", tip.suggestion)
        card.addView(LinearLayout(activity).apply {
            gravity = Gravity.END
            addView(activity.pill("Show me", Color.TRANSPARENT) { demo = true; draw() })
            addView(activity.pill("Stop these", Color.TRANSPARENT) { open = null; controller()?.mute(tip.topic, true) })
            addView(activity.pill("Not now", Color.TRANSPARENT) { open = null; demo = false; controller()?.dismiss() })
        })
    }

    private fun lessons() {
        val c = controller() ?: return
        activity.sheet("Lessons") { dialog ->
            val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            Teaching.trend(c.settings.scores)?.let {
                list.addView(activity.label(it, 14f).apply { setPadding(dp(24), dp(4), dp(24), 0) })
            }
            Teaching.lessons.forEach { lesson ->
                val topic = lesson.topic
                val count = c.settings.practised(topic)
                val active = c.settings.practice == topic
                val mark = if (count >= Teaching.GOAL) "  ✓" else if (active) "  · $count of ${Teaching.GOAL}" else ""
                list.addView(activity.label(topic.title + mark, 17f).apply { setPadding(dp(24), dp(14), dp(24), dp(4)) })
                list.addView(activity.label(lesson.idea + "\nTry: " + lesson.exercise, 13f, Ui.MUTED).apply {
                    setPadding(dp(24), 0, dp(24), 0)
                })
                list.addView(activity.sheetRow(if (active) "Stop practising" else "Practise this") {
                    c.practise(if (active) null else topic)
                    dialog.dismiss()
                    changed()
                })
            }
            addView(ScrollView(activity).apply { addView(list) }, LinearLayout.LayoutParams(MATCH_PARENT, activity.resources.displayMetrics.heightPixels * 2 / 3))
        }
    }

    private fun options() {
        val c = controller() ?: return
        activity.sheet("AI Framer") { dialog ->
            val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            fun row(text: String, on: Boolean, pick: () -> Unit) =
                list.addView(activity.sheetRow((if (on) "●  " else "○  ") + text) {
                    pick()
                    dialog.dismiss()
                    changed()
                })
            fun title(text: String) = list.addView(activity.label(text, 12f, Ui.MUTED).apply { setPadding(dp(24), dp(12), 0, dp(4)) })
            title("Mode")
            Mode.values().forEach { m -> row("${m.title}: ${m.about}", c.settings.mode == m) { c.settings.mode = m } }
            title("Crop shape")
            Shape.values().forEach { s -> row(s.title, c.settings.shape == s) { c.settings.shape = s; c.reset() } }
            title("Learn")
            list.addView(activity.sheetRow("Lessons and practice") {
                dialog.dismiss()
                lessons()
            })
            row("Review each shot", c.settings.reviews) { c.settings.reviews = !c.settings.reviews }
            title("Automatic")
            row("Guided shot: pick a target and walk me there", c.settings.guided) { c.settings.guided = !c.settings.guided; c.reset() }
            row("Auto zoom to the subject", c.settings.autoZoom) { c.settings.autoZoom = !c.settings.autoZoom }
            row("Auto level the framed copy", c.settings.autoLevel) { c.settings.autoLevel = !c.settings.autoLevel }
            title("Show")
            row("Subject outlines", c.settings.outlines) { c.settings.outlines = !c.settings.outlines }
            Topic.values().forEach { t ->
                val learnt = if (c.progress().familiar(t)) " · you've got this" else ""
                row(t.title + learnt, !c.settings.muted(t)) { c.mute(t, !c.settings.muted(t)) }
            }
            title("Runs on this phone. Models spot subjects; the advice comes from composition guidelines, so overrule it freely.")
            row("Turn AI Framer off", false) { c.settings.enabled = false }
            addView(ScrollView(activity).apply { addView(list) }, LinearLayout.LayoutParams(MATCH_PARENT, activity.resources.displayMetrics.heightPixels * 2 / 3))
        }
    }
}

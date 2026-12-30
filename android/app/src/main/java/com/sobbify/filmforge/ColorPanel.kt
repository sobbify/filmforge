package com.sobbify.filmforge

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import com.sobbify.filmforge.Ui.choose
import com.sobbify.filmforge.Ui.dp
import com.sobbify.filmforge.Ui.label
import com.sobbify.filmforge.Ui.pill
import com.sobbify.filmforge.Ui.rounded
import com.sobbify.filmforge.Ui.sheet
import com.sobbify.filmforge.Ui.slider
import kotlin.math.hypot
import kotlin.math.min

/** The colour tab: mixer, grading and masks. */
class ColorPanel(
    private val activity: Activity,
    private val read: () -> ColorEdit,
    private val write: (ColorEdit) -> Unit,
    private val hues: () -> List<Float>,
    private val redraw: () -> Unit,
) {
    private enum class Page(val title: String) { MIXER("Mixer"), GRADE("Grade"), MASKS("Masks") }

    private var page = Page.MIXER
    private var band = 0
    private var mixing = 1
    private var range = 0
    private var wheel = 1
    private var chosen = 0
    private var knob = 0

    /** The mask being placed, if the mask page is open. */
    val mask: Mask? get() = if (page == Page.MASKS) read().masks.getOrNull(chosen) else null

    fun changeMask(next: Mask) {
        val edit = read()
        if (chosen !in edit.masks.indices) return
        write(edit.copy(masks = edit.masks.toMutableList().also { it[chosen] = next }))
    }

    private fun chip(text: String, on: Boolean, tap: () -> Unit) =
        activity.pill(text, if (on) Ui.PAPER else Ui.SURFACE, if (on) Ui.INK else Ui.TEXT) { tap() }

    private fun row(views: List<View>) = HorizontalScrollView(activity).apply {
        isHorizontalScrollBarEnabled = false
        addView(LinearLayout(context).apply {
            setPadding(activity.dp(8), 0, activity.dp(8), 0)
            views.forEach {
                addView(it, LinearLayout.LayoutParams(WRAP_CONTENT, activity.dp(36)).apply { marginEnd = activity.dp(6) })
            }
        })
    }

    private fun swatch(hue: Float, on: Boolean, name: String, tap: () -> Unit) = View(activity).apply {
        val rgb = ColorTools.rgbOf(hue, 0.75f, 0.95f)
        background = activity.rounded(Color.rgb((rgb[0] * 255).toInt(), (rgb[1] * 255).toInt(), (rgb[2] * 255).toInt()), 18)
        alpha = if (on) 1f else 0.45f
        contentDescription = name
        minimumWidth = activity.dp(36)
        layoutParams = LinearLayout.LayoutParams(activity.dp(36), activity.dp(36))
        setOnClickListener { tap() }
    }

    private fun slide(into: LinearLayout, name: String, min: Float, max: Float, value: Float, set: (Float) -> Unit) =
        into.addView(activity.slider(name, min, max, value, (max - min) / 100, { String.format("%+.2f", it) }, set))

    fun show(into: LinearLayout) {
        into.addView(row(Page.entries.map { p -> chip(p.title, p == page) { page = p; redraw() } }))
        when (page) {
            Page.MIXER -> mixer(into)
            Page.GRADE -> grade(into)
            Page.MASKS -> masks(into)
        }
    }

    private fun mixer(into: LinearLayout) {
        val edit = read()
        band = band.coerceIn(0, edit.bands.lastIndex)
        val b = edit.bands[band]
        fun set(next: Band) = write(read().let { e -> e.copy(bands = e.bands.toMutableList().also { it[band] = next }) })
        val swatches = edit.bands.mapIndexed { i, it -> swatch(it.hue, i == band, it.name) { band = i; redraw() } }
        into.addView(row(swatches + chip("+ Colour", false) { addColour() }))
        val names = listOf("Hue", "Saturation", "Luminance")
        val value = listOf(b.shift, b.saturation, b.luminance)[mixing]
        slide(into, "${b.name} ${names[mixing].lowercase()}", -1f, 1f, value) {
            val now = read().bands[band]
            set(when (mixing) { 0 -> now.copy(shift = it); 1 -> now.copy(saturation = it); else -> now.copy(luminance = it) })
        }
        val choices = names.mapIndexed { i, n -> chip(n, i == mixing) { mixing = i; redraw() } }
        val remove = if (!b.custom) emptyList() else listOf(chip("Remove", false) {
            write(read().let { e -> e.copy(bands = e.bands.filterIndexed { i, _ -> i != band }) })
            band = 0
            redraw()
        })
        into.addView(row(choices + remove))
    }

    /** Offers the picture's own colours, or any hue from a slider. */
    private fun addColour() {
        fun add(hue: Float) {
            val edit = read()
            val number = edit.bands.count { it.custom } + 1
            write(edit.copy(bands = edit.bands + Band("Colour $number", hue, custom = true)))
            band = edit.bands.size
            redraw()
        }
        activity.sheet("Add a colour") { dialog ->
            var hue = 0f
            val sample = View(context)
            fun paint() {
                val rgb = ColorTools.rgbOf(hue, 0.8f, 0.95f)
                sample.background = activity.rounded(Color.rgb((rgb[0] * 255).toInt(), (rgb[1] * 255).toInt(), (rgb[2] * 255).toInt()), 16)
            }
            paint()
            val found = hues()
            if (found.isNotEmpty()) {
                addView(context.label("From this photo", 13f, Ui.MUTED).apply { setPadding(activity.dp(24), 0, 0, activity.dp(8)) })
                addView(row(found.map { h -> swatch(h, true, "Hue ${h.toInt()}") { dialog.dismiss(); add(h) } }))
            }
            addView(context.slider("Any colour", 0f, 359f, 0f, 1f, { "${it.toInt()}°" }) { hue = it; paint() })
            addView(sample, LinearLayout.LayoutParams(MATCH_PARENT, activity.dp(32)).apply {
                setMargins(activity.dp(24), activity.dp(4), activity.dp(24), activity.dp(8))
            })
            addView(activity.pill("Add", Ui.PAPER, Ui.INK) { dialog.dismiss(); add(hue) },
                LinearLayout.LayoutParams(MATCH_PARENT, activity.dp(44)))
        }
    }

    private fun grade(into: LinearLayout) {
        val grade = read().grade
        val titles = listOf("Shadows", "Midtones", "Highlights", "Global")
        val w = listOf(grade.shadows, grade.midtones, grade.highlights, grade.global)[range]
        fun set(change: (Wheel) -> Wheel) = write(read().let { e ->
            val g = e.grade
            e.copy(grade = when (range) {
                0 -> g.copy(shadows = change(g.shadows))
                1 -> g.copy(midtones = change(g.midtones))
                2 -> g.copy(highlights = change(g.highlights))
                else -> g.copy(global = change(g.global))
            })
        })
        into.addView(row(titles.mapIndexed { i, n -> chip(n, i == range) { range = i; redraw() } }))
        when (wheel) {
            0 -> slide(into, "Tint colour (degrees)", 0f, 359f, w.hue) { v -> set { it.copy(hue = v) } }
            1 -> slide(into, "Tint strength", 0f, 1f, w.strength) { v -> set { it.copy(strength = v) } }
            2 -> slide(into, "Luminance", -1f, 1f, w.luminance) { v -> set { it.copy(luminance = v) } }
            else -> slide(into, "Balance", -1f, 1f, grade.balance) { v -> write(read().let { it.copy(grade = it.grade.copy(balance = v)) }) }
        }
        into.addView(row(listOf("Colour", "Strength", "Luminance", "Balance").mapIndexed { i, n ->
            chip(n, i == wheel) { wheel = i; redraw() }
        }))
    }

    private fun masks(into: LinearLayout) {
        val edit = read()
        chosen = chosen.coerceIn(0, maxOf(0, edit.masks.lastIndex))
        val list = edit.masks.mapIndexed { i, m -> chip("${i + 1} ${m.kind.title}", i == chosen) { chosen = i; redraw() } }
        into.addView(row(list + chip("+ Mask", edit.masks.isEmpty()) {
            activity.choose("New mask", MaskKind.entries.map { it.title }) {
                val now = read()
                write(now.copy(masks = now.masks + Mask.new(MaskKind.entries[it])))
                chosen = now.masks.size
                knob = 0
                redraw()
            }
        }))
        val m = edit.masks.getOrNull(chosen) ?: return
        fun set(change: (Mask) -> Mask) = read().masks.getOrNull(chosen)?.let { changeMask(change(it)) }
        class Knob(val name: String, val min: Float, val max: Float, val value: Float, val next: (Mask, Float) -> Mask)
        val knobs = arrayListOf(
            Knob("Exposure", -1f, 1f, m.exposure) { a, v -> a.copy(exposure = v) },
            Knob("Contrast", -1f, 1f, m.contrast) { a, v -> a.copy(contrast = v) },
            Knob("Saturation", -1f, 1f, m.saturation) { a, v -> a.copy(saturation = v) },
            Knob("Warmth", -1f, 1f, m.warmth) { a, v -> a.copy(warmth = v) },
        )
        val sized = m.kind != MaskKind.SUBJECT && m.kind != MaskKind.BACKGROUND
        if (sized) {
            knobs.add(Knob("Size", 0.02f, 1f, m.size) { a, v -> a.copy(size = v) })
            knobs.add(Knob("Feather", 0f, 1f, m.feather) { a, v -> a.copy(feather = v) })
        }
        when (m.kind) {
            MaskKind.LINEAR -> knobs.add(Knob("Angle", -180f, 180f, m.value) { a, v -> a.copy(value = v) })
            MaskKind.LUMINANCE -> knobs.add(Knob("Brightness", 0f, 1f, m.value) { a, v -> a.copy(value = v) })
            MaskKind.COLOUR -> knobs.add(Knob("Hue", 0f, 359f, m.value) { a, v -> a.copy(value = v) })
            else -> {}
        }
        knob = knob.coerceIn(0, knobs.lastIndex)
        val k = knobs[knob]
        slide(into, k.name, k.min, k.max, k.value) { v -> set { k.next(it, v) } }
        val extra = listOfNotNull(
            chip("Invert", m.invert) { set { it.copy(invert = !it.invert) }; redraw() },
            if (m.kind == MaskKind.BRUSH) chip("Clear", false) { set { it.copy(dabs = emptyList()) } } else null,
            chip("Delete", false) {
                write(read().let { e -> e.copy(masks = e.masks.filterIndexed { i, _ -> i != chosen }) })
                redraw()
            },
        )
        into.addView(row(knobs.mapIndexed { i, it -> chip(it.name, i == knob) { knob = i; redraw() } } + extra))
    }
}

/** Lies over the preview to move a mask with a finger, or to paint one. */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class MaskView(context: Context, private val picture: () -> Pair<Int, Int>?, private val mask: () -> Mask?,
               private val changed: (Mask) -> Unit) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** Where the fitted picture sits: left, top, width, height. */
    private fun frame(): FloatArray? {
        val (w, h) = picture() ?: return null
        if (width == 0 || height == 0) return null
        val scale = min(width.toFloat() / w, height.toFloat() / h)
        return floatArrayOf((width - w * scale) / 2, (height - h * scale) / 2, w * scale, h * scale)
    }

    override fun onDraw(canvas: Canvas) {
        val m = mask() ?: return
        val f = frame() ?: return
        val long = maxOf(f[2], f[3])
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = context.dp(2).toFloat()
        paint.color = Color.WHITE
        val x = f[0] + m.x * f[2]
        val y = f[1] + m.y * f[3]
        when (m.kind) {
            MaskKind.RADIAL -> {
                canvas.drawCircle(x, y, m.size * long, paint)
                canvas.drawCircle(x, y, context.dp(6).toFloat(), paint)
            }
            MaskKind.LINEAR -> {
                canvas.save()
                canvas.rotate(-m.value, x, y)
                canvas.drawLine(x - long, y, x + long, y, paint)
                paint.color = Color.argb(120, 255, 255, 255)
                canvas.drawLine(x - long, y - m.size * long / 2, x + long, y - m.size * long / 2, paint)
                canvas.drawLine(x - long, y + m.size * long / 2, x + long, y + m.size * long / 2, paint)
                canvas.restore()
            }
            MaskKind.BRUSH -> {
                paint.color = Color.argb(90, 255, 255, 255)
                m.dabs.lastOrNull()?.let { canvas.drawCircle(f[0] + it.x * f[2], f[1] + it.y * f[3], m.size * long, paint) }
            }
            else -> {}
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val m = mask() ?: return false
        val f = frame() ?: return false
        if (m.kind != MaskKind.RADIAL && m.kind != MaskKind.LINEAR && m.kind != MaskKind.BRUSH) return false
        parent.requestDisallowInterceptTouchEvent(true)
        if (event.actionMasked != MotionEvent.ACTION_DOWN && event.actionMasked != MotionEvent.ACTION_MOVE) return true
        val x = ((event.x - f[0]) / f[2]).coerceIn(0f, 1f)
        val y = ((event.y - f[1]) / f[3]).coerceIn(0f, 1f)
        if (m.kind == MaskKind.BRUSH) {
            // Dabs closer than a third of the brush add nothing but time.
            val last = m.dabs.lastOrNull()
            val gap = if (last == null) 1f else hypot((x - last.x) * f[2], (y - last.y) * f[3]) / maxOf(f[2], f[3])
            if (gap > m.size / 3 && m.dabs.size < 600) changed(m.copy(dabs = m.dabs + Dab(x, y)))
        } else changed(m.copy(x = x, y = y))
        invalidate()
        return true
    }
}

package com.sobbify.filmforge

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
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
import android.widget.ScrollView
import com.sobbify.filmforge.Ui.choose
import com.sobbify.filmforge.Ui.dp
import com.sobbify.filmforge.Ui.label
import com.sobbify.filmforge.Ui.pill
import com.sobbify.filmforge.Ui.rounded
import com.sobbify.filmforge.Ui.sheet
import kotlin.math.hypot
import kotlin.math.min

/** The colour tab: mixer, grading wheels and masks. */
class ColorPanel(
    private val activity: Activity,
    private val read: () -> ColorEdit,
    private val write: (ColorEdit) -> Unit,
    private val hues: () -> List<Float>,
    private val redraw: () -> Unit,
) {
    private enum class Page(val title: String) { MIXER("Mixer"), GRADE("Grading"), MASKS("Masks") }

    private var page = Page.MIXER
    private var band = 0
    /** 0 is the three-way view, then one wheel for each tonal range. */
    private var range = 0
    private var chosen = 0
    private var scrolled = 0

    /** True while the next tap on the photo picks a colour for the mixer. */
    var picking = false
        private set
    /** Whether the mask is tinted red on the photo. */
    var showTint = true
        private set

    /** The mask being placed, if the mask page is open. */
    val mask: Mask? get() = if (page == Page.MASKS) read().masks.getOrNull(chosen) else null

    fun changeMask(next: Mask) {
        val edit = read()
        if (chosen !in edit.masks.indices) return
        write(edit.copy(masks = edit.masks.toMutableList().also { it[chosen] = next }))
    }

    /** A colour tapped on the photo. */
    fun picked(hue: Float) {
        picking = false
        addBand(hue)
    }

    private fun chip(text: String, on: Boolean, tap: () -> Unit) =
        activity.pill(text, if (on) Ui.PAPER else Ui.SURFACE, if (on) Ui.INK else Ui.TEXT) { tap() }

    private fun row(views: List<View>) = HorizontalScrollView(activity).apply {
        isHorizontalScrollBarEnabled = false
        addView(LinearLayout(context).apply {
            setPadding(activity.dp(12), activity.dp(4), activity.dp(12), activity.dp(4))
            views.forEach {
                val wide = it.layoutParams?.width ?: WRAP_CONTENT
                addView(it, LinearLayout.LayoutParams(wide, activity.dp(36)).apply { marginEnd = activity.dp(8) })
            }
        })
    }

    private fun swatch(hue: Float, on: Boolean, name: String, tap: () -> Unit) = View(activity).apply {
        background = activity.rounded(hueColour(hue), 18).apply {
            if (on) setStroke(activity.dp(3), Color.WHITE)
        }
        contentDescription = name
        layoutParams = LinearLayout.LayoutParams(activity.dp(36), activity.dp(36))
        setOnClickListener { tap() }
    }

    private fun LinearLayout.slide(name: String, low: Float, high: Float, value: Float, rest: Float, track: IntArray,
                                   set: (Float) -> Unit) = addView(ToneSlider(activity, name, low, high, value, rest, track, set))

    private val plain = intArrayOf(Color.rgb(70, 70, 70), Color.rgb(70, 70, 70))
    private val darkToLight = intArrayOf(Color.rgb(20, 20, 20), Color.rgb(235, 235, 235))
    private val coolToWarm = intArrayOf(Color.rgb(70, 130, 230), Color.rgb(240, 190, 60))
    private val spectrum = IntArray(7) { hueColour(it * 60f) }

    /** Page tabs stay put; what is under them scrolls. */
    fun show(into: LinearLayout) {
        into.addView(row(Page.entries.map { p ->
            chip(p.title, p == page) {
                page = p
                picking = false
                scrolled = 0
                redraw()
            }
        }))
        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, activity.dp(12))
        }
        when (page) {
            Page.MIXER -> body.mixer()
            Page.GRADE -> body.grade()
            Page.MASKS -> body.masks()
        }
        into.addView(ScrollView(activity).apply {
            addView(body)
            val keep = scrolled
            post { scrollTo(0, keep) }
            setOnScrollChangeListener { _, _, y, _, _ -> scrolled = y }
        }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
    }

    private fun LinearLayout.mixer() {
        val edit = read()
        band = band.coerceIn(0, edit.bands.lastIndex)
        val b = edit.bands[band]
        fun set(change: (Band) -> Band) =
            write(read().let { e -> e.copy(bands = e.bands.toMutableList().also { it[band] = change(it[band]) }) })
        val swatches = edit.bands.mapIndexed { i, it -> swatch(it.hue, i == band, it.name) { band = i; redraw() } }
        addView(row(swatches + chip("+ Colour", false) { addColour() }))
        if (picking) addView(context.label("Tap a colour on the photo", 13f, Ui.ACCENT).apply {
            setPadding(activity.dp(20), activity.dp(4), 0, 0)
        })
        slide("${b.name} hue", -1f, 1f, b.shift, 0f, intArrayOf(hueColour(b.hue - 40), hueColour(b.hue), hueColour(b.hue + 40))) {
            v -> set { it.copy(shift = v) }
        }
        slide("Saturation", -1f, 1f, b.saturation, 0f, intArrayOf(hueColour(b.hue, 0f, 0.6f), hueColour(b.hue, 1f))) {
            v -> set { it.copy(saturation = v) }
        }
        slide("Luminance", -1f, 1f, b.luminance, 0f, intArrayOf(hueColour(b.hue, 0.9f, 0.25f), hueColour(b.hue, 0.3f, 1f))) {
            v -> set { it.copy(luminance = v) }
        }
        val remove = if (!b.custom) null else chip("Remove colour", false) {
            write(read().let { e -> e.copy(bands = e.bands.filterIndexed { i, _ -> i != band }) })
            band = 0
            redraw()
        }
        val reset = chip("Reset mixer", false) {
            write(read().let { e -> e.copy(bands = e.bands.map { it.copy(shift = 0f, saturation = 0f, luminance = 0f) }) })
            redraw()
        }
        addView(row(listOfNotNull(remove, reset)))
    }

    private fun addBand(hue: Float) {
        val edit = read()
        val number = edit.bands.count { it.custom } + 1
        write(edit.copy(bands = edit.bands + Band("Colour $number", hue, custom = true)))
        band = edit.bands.size
        redraw()
    }

    /** Tap the photo, take one of its main colours, or dial any hue. */
    private fun addColour() {
        activity.sheet("Add a colour") { dialog ->
            var hue = 0f
            val sample = View(context)
            fun paint() {
                sample.background = activity.rounded(hueColour(hue), 16)
            }
            paint()
            addView(activity.pill("Tap it on the photo", Ui.PAPER, Ui.INK) {
                dialog.dismiss()
                picking = true
                redraw()
            }, LinearLayout.LayoutParams(MATCH_PARENT, activity.dp(44)))
            val found = hues()
            if (found.isNotEmpty()) {
                addView(context.label("Main colours in this photo", 13f, Ui.MUTED).apply {
                    setPadding(activity.dp(24), activity.dp(12), 0, activity.dp(4))
                })
                addView(row(found.map { h -> swatch(h, false, "Hue ${h.toInt()}") { dialog.dismiss(); addBand(h) } }))
            }
            slide("Any colour", 0f, 359f, 0f, 0f, spectrum) { hue = it; paint() }
            addView(sample, LinearLayout.LayoutParams(MATCH_PARENT, activity.dp(32)).apply {
                setMargins(activity.dp(24), 0, activity.dp(24), activity.dp(8))
            })
            addView(activity.pill("Add this colour", Ui.SURFACE, Ui.TEXT) { dialog.dismiss(); addBand(hue) },
                LinearLayout.LayoutParams(MATCH_PARENT, activity.dp(44)))
        }
    }

    private fun wheelOf(grade: Grade, i: Int) = listOf(grade.shadows, grade.midtones, grade.highlights, grade.global)[i]

    private fun setWheel(i: Int, change: (Wheel) -> Wheel) = write(read().let { e ->
        val g = e.grade
        e.copy(grade = when (i) {
            0 -> g.copy(shadows = change(g.shadows))
            1 -> g.copy(midtones = change(g.midtones))
            2 -> g.copy(highlights = change(g.highlights))
            else -> g.copy(global = change(g.global))
        })
    })

    private fun wheelView(i: Int, w: Wheel) = ColorWheel(activity, w.hue, w.strength) { h, s ->
        setWheel(i) { it.copy(hue = h, strength = s) }
    }

    private fun LinearLayout.grade() {
        val grade = read().grade
        val titles = listOf("Shadows", "Midtones", "Highlights", "Global")
        addView(row((listOf("3-way") + titles).mapIndexed { i, n -> chip(n, i == range) { range = i; redraw() } }))
        if (range == 0) {
            val three = LinearLayout(activity)
            for (i in 0..2) {
                three.addView(LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    addView(wheelView(i, wheelOf(grade, i)), LinearLayout.LayoutParams(MATCH_PARENT, activity.dp(112)))
                    addView(context.label(titles[i], 12f, Ui.MUTED).apply { gravity = Gravity.CENTER })
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            }
            addView(three)
        } else {
            val i = range - 1
            val w = wheelOf(grade, i)
            addView(wheelView(i, w), LinearLayout.LayoutParams(MATCH_PARENT, activity.dp(176)))
            slide("${titles[i]} luminance", -1f, 1f, w.luminance, 0f, darkToLight) { v -> setWheel(i) { it.copy(luminance = v) } }
        }
        slide("Balance", -1f, 1f, grade.balance, 0f, darkToLight) { v ->
            write(read().let { it.copy(grade = it.grade.copy(balance = v)) })
        }
        addView(row(listOf(chip("Reset grading", false) {
            write(read().copy(grade = Grade()))
            redraw()
        })))
    }

    private fun LinearLayout.masks() {
        val edit = read()
        chosen = chosen.coerceIn(0, maxOf(0, edit.masks.lastIndex))
        val list = edit.masks.mapIndexed { i, m ->
            chip("${i + 1} ${m.kind.title}", i == chosen) { chosen = i; showTint = true; redraw() }
        }
        addView(row(listOf(chip("+ New", edit.masks.isEmpty()) { newMask() }) + list))
        val m = edit.masks.getOrNull(chosen)
        if (m == null) {
            addView(context.label("Edit just one part of the photo. Tap + New to begin.", 14f, Ui.MUTED).apply {
                setPadding(activity.dp(20), activity.dp(16), activity.dp(20), 0)
            })
            return
        }
        val hint = when (m.kind) {
            MaskKind.RADIAL, MaskKind.LINEAR -> "Drag on the photo to move it"
            MaskKind.BRUSH -> "Paint on the photo"
            MaskKind.LUMINANCE -> "Tap the photo to pick a brightness"
            MaskKind.COLOUR -> "Tap the photo to pick a colour"
            else -> "Found by the on-device model"
        }
        addView(context.label(hint, 13f, Ui.MUTED).apply { setPadding(activity.dp(20), activity.dp(2), 0, activity.dp(2)) })
        addView(row(listOfNotNull(
            chip("Show mask", showTint) { showTint = !showTint; redraw() },
            chip("Invert", m.invert) { read().masks.getOrNull(chosen)?.let { changeMask(it.copy(invert = !it.invert)) }; redraw() },
            if (m.kind == MaskKind.BRUSH) chip("Clear", false) {
                read().masks.getOrNull(chosen)?.let { changeMask(it.copy(dabs = emptyList())) }
                redraw()
            } else null,
            chip("Delete", false) {
                write(read().let { e -> e.copy(masks = e.masks.filterIndexed { i, _ -> i != chosen }) })
                redraw()
            },
        )))
        fun knob(name: String, low: Float, high: Float, value: Float, rest: Float, track: IntArray, adjusting: Boolean,
                 next: (Mask, Float) -> Mask) = slide(name, low, high, value, rest, track) { v ->
            // The tint would hide the very change being judged, so adjusting turns it off.
            showTint = !adjusting
            read().masks.getOrNull(chosen)?.let { changeMask(next(it, v)) }
        }
        knob("Exposure", -1f, 1f, m.exposure, 0f, darkToLight, true) { a, v -> a.copy(exposure = v) }
        knob("Contrast", -1f, 1f, m.contrast, 0f, plain, true) { a, v -> a.copy(contrast = v) }
        knob("Saturation", -1f, 1f, m.saturation, 0f, intArrayOf(Color.GRAY, Color.rgb(230, 60, 60)), true) { a, v -> a.copy(saturation = v) }
        knob("Warmth", -1f, 1f, m.warmth, 0f, coolToWarm, true) { a, v -> a.copy(warmth = v) }
        if (m.kind == MaskKind.SUBJECT || m.kind == MaskKind.BACKGROUND) return
        val start = Mask.new(m.kind)
        addView(context.label("Shape", 13f, Ui.TEXT).apply { setPadding(activity.dp(20), activity.dp(12), 0, 0) })
        knob("Size", 0.02f, 1f, m.size, start.size, plain, false) { a, v -> a.copy(size = v) }
        knob("Feather", 0f, 1f, m.feather, start.feather, plain, false) { a, v -> a.copy(feather = v) }
        when (m.kind) {
            MaskKind.LINEAR -> knob("Angle", -180f, 180f, m.value, 0f, plain, false) { a, v -> a.copy(value = v) }
            MaskKind.LUMINANCE -> knob("Brightness", 0f, 1f, m.value, start.value, darkToLight, false) { a, v -> a.copy(value = v) }
            MaskKind.COLOUR -> knob("Hue", 0f, 359f, m.value, start.value, spectrum, false) { a, v -> a.copy(value = v) }
            else -> {}
        }
    }

    private fun newMask() {
        activity.choose("New mask", MaskKind.entries.map { it.title }) {
            val now = read()
            write(now.copy(masks = now.masks + Mask.new(MaskKind.entries[it])))
            chosen = now.masks.size
            showTint = true
            scrolled = 0
            redraw()
        }
    }
}

/** Lies over the preview: shows the mask in red, moves or paints it, and picks colours. */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class MaskView(
    context: Context,
    private val picture: () -> Bitmap?,
    private val panel: () -> ColorPanel,
    private val matte: () -> Matte?,
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private var tinted: Bitmap? = null
    private var tintedFor: List<Any?> = emptyList()
    private var sample: Pair<Bitmap, IntArray>? = null

    /** Where the fitted picture sits: left, top, width, height. */
    private fun frame(): FloatArray? {
        val p = picture() ?: return null
        if (width == 0 || height == 0) return null
        val scale = min(width.toFloat() / p.width, height.toFloat() / p.height)
        return floatArrayOf((width - p.width * scale) / 2, (height - p.height * scale) / 2, p.width * scale, p.height * scale)
    }

    private fun small(source: Bitmap): Pair<Bitmap, IntArray> {
        sample?.let { if (it.second.isNotEmpty() && tintedFor.firstOrNull() === source) return it }
        val scale = 144f / maxOf(source.width, source.height)
        val s = Bitmap.createScaledBitmap(source, maxOf(1, (source.width * scale).toInt()), maxOf(1, (source.height * scale).toInt()), true)
        val pixels = IntArray(s.width * s.height)
        s.getPixels(pixels, 0, s.width, 0, 0, s.width, s.height)
        return (s to pixels).also { sample = it }
    }

    /** The mask as a see-through red picture, rebuilt only when something changed. */
    private fun tint(m: Mask): Bitmap? {
        val source = picture() ?: return null
        val found = matte()
        val key = listOf(source, m, found)
        if (key == tintedFor) return tinted
        if (tintedFor.firstOrNull() !== source) sample = null
        val (s, pixels) = small(source)
        val w = s.width
        val h = s.height
        val red = IntArray(w * h) { i ->
            val p = pixels[i]
            val a = ColorTools.weight(m, (i % w + 0.5f) / w, (i / w + 0.5f) / h, w.toFloat() / h,
                ((p shr 16) and 255) / 255f, ((p shr 8) and 255) / 255f, (p and 255) / 255f, found)
            Color.argb((a * 130).toInt(), 230, 40, 50)
        }
        tintedFor = key
        return Bitmap.createBitmap(red, w, h, Bitmap.Config.ARGB_8888).also { tinted = it }
    }

    override fun onDraw(canvas: Canvas) {
        val m = panel().mask ?: return
        val f = frame() ?: return
        if (panel().showTint) tint(m)?.let {
            canvas.drawBitmap(it, null, android.graphics.RectF(f[0], f[1], f[0] + f[2], f[1] + f[3]), paint)
        }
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
                canvas.drawCircle(x, y, context.dp(6).toFloat(), paint)
                paint.color = Color.argb(120, 255, 255, 255)
                canvas.drawLine(x - long, y - m.size * long / 2, x + long, y - m.size * long / 2, paint)
                canvas.drawLine(x - long, y + m.size * long / 2, x + long, y + m.size * long / 2, paint)
                canvas.restore()
            }
            else -> {}
        }
        paint.style = Paint.Style.FILL
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val tools = panel()
        val m = tools.mask
        if (!tools.picking && m == null) return false
        if (!tools.picking && (m!!.kind == MaskKind.SUBJECT || m.kind == MaskKind.BACKGROUND)) return false
        val f = frame() ?: return false
        parent.requestDisallowInterceptTouchEvent(true)
        val action = event.actionMasked
        if (action != MotionEvent.ACTION_DOWN && action != MotionEvent.ACTION_MOVE) return true
        val x = ((event.x - f[0]) / f[2]).coerceIn(0f, 1f)
        val y = ((event.y - f[1]) / f[3]).coerceIn(0f, 1f)
        fun colourAt(): Triple<Float, Float, Float>? {
            val p = picture()?.let { it.getPixel((x * (it.width - 1)).toInt(), (y * (it.height - 1)).toInt()) } ?: return null
            return Triple(Color.red(p) / 255f, Color.green(p) / 255f, Color.blue(p) / 255f)
        }
        if (tools.picking) {
            if (action == MotionEvent.ACTION_DOWN) colourAt()?.let { tools.picked(ColorTools.hueOf(it.first, it.second, it.third)) }
        } else when (m!!.kind) {
            MaskKind.BRUSH -> {
                // Dabs closer than a third of the brush add nothing but time.
                val last = m.dabs.lastOrNull()
                val gap = if (last == null) 1f else hypot((x - last.x) * f[2], (y - last.y) * f[3]) / maxOf(f[2], f[3])
                if (gap > m.size / 3 && m.dabs.size < 600) tools.changeMask(m.copy(dabs = m.dabs + Dab(x, y)))
            }
            MaskKind.LUMINANCE -> colourAt()?.let {
                tools.changeMask(m.copy(value = 0.2126f * it.first + 0.7152f * it.second + 0.0722f * it.third))
            }
            MaskKind.COLOUR -> colourAt()?.let { tools.changeMask(m.copy(value = ColorTools.hueOf(it.first, it.second, it.third))) }
            else -> tools.changeMask(m.copy(x = x, y = y))
        }
        invalidate()
        return true
    }
}

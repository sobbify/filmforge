package com.sobbify.filmforge

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.text.InputFilter
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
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
    private val pixels: () -> IntArray,
    private val thumbnail: (Mask) -> Bitmap?,
) {
    private enum class Page(val title: String) { MIXER("Mixer"), GRADE("Grading"), MASKS("Masks"), EFFECTS("Effects") }

    private var page = Page.MIXER
    private var band = 0
    /** 0 is the three-way view, then one wheel for each tonal range. */
    private var range = 0
    private var chosen = 0
    private var chosenStop = 0
    private var temperature = 0f
    private var wildness = 0.35f
    private var open = false
    private var adjusting = false
    private var scrolled = 0

    /** True while the next tap on the photo picks a colour for the mixer. */
    var picking = false
        private set
    /** Whether the mask is tinted red on the photo. */
    var showTint = true
        private set

    /** The mask being placed, if the mask page is open. */
    val mask: Mask? get() = if (page == Page.MASKS && open) read().masks.getOrNull(chosen) else null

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
            Page.EFFECTS -> body.effects()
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

    private fun LinearLayout.title(text: String) = addView(context.label(text, 14f, Ui.TEXT).apply {
        setPadding(activity.dp(20), activity.dp(12), 0, activity.dp(4))
    })

    private fun LinearLayout.effects() {
        val edit = read()
        fun setTone(change: (Halftone) -> Halftone) = write(read().let { it.copy(halftone = change(it.halftone)) })
        fun setGrain(change: (Grain) -> Grain) = write(read().let { it.copy(grain = change(it.grain)) })

        gradientMap()

        title("Halftone")
        val tone = edit.halftone
        addView(row(listOf(
            chip("One ink", !tone.colour) { setTone { it.copy(colour = false) }; redraw() },
            chip("Colour print", tone.colour) { setTone { it.copy(colour = true) }; redraw() },
        )))
        slide("Halftone", 0f, 1f, tone.amount, 0f, plain) { v -> setTone { it.copy(amount = v) } }
        slide("Dot size", 0f, 1f, tone.size, 0.3f, plain) { v -> setTone { it.copy(size = v) } }
        slide("Screen angle", 0f, 90f, tone.angle, 45f, plain) { v -> setTone { it.copy(angle = v) } }

        title("Monochrome grain")
        val grain = edit.grain
        slide("Amount", 0f, 1f, grain.amount, 0f, plain) { v -> setGrain { it.copy(amount = v) } }
        slide("Size", 0f, 1f, grain.size, 0.25f, plain) { v -> setGrain { it.copy(size = v) } }
        slide("Roughness", 0f, 1f, grain.roughness, 0.5f, plain) { v -> setGrain { it.copy(roughness = v) } }
        addView(row(listOf(chip("Reset effects", false) {
            write(read().copy(map = GradientMap(), halftone = Halftone(), grain = Grain()))
            redraw()
        })))
    }

    private fun opaque(rgb: Int) = rgb or (0xff shl 24)

    private fun setMap(change: (GradientMap) -> GradientMap) = write(read().let { it.copy(map = change(it.map)) })

    private val saved get() = activity.getSharedPreferences("gradients", Context.MODE_PRIVATE)

    private fun presets() = saved.getString("list", "").orEmpty().split("\n").mapNotNull { GradientMap.decode(it) }

    private fun store(list: List<GradientMap>) =
        saved.edit().putString("list", list.joinToString("\n") { it.encode() }).apply()

    private fun presetChip(preset: GradientMap, on: Boolean, tap: () -> Unit) = chip(preset.name, on, tap).apply {
        background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
            IntArray(16) { opaque(preset.rgbAt(it / 15f)) }).apply {
            cornerRadius = activity.dp(18).toFloat()
            if (on) setStroke(activity.dp(3), Color.WHITE)
        }
        setTextColor(Color.WHITE)
        setShadowLayer(4f, 0f, 0f, Color.BLACK)
    }

    private fun LinearLayout.gradientMap() {
        val map = read().map
        title("Gradient map")
        val own = presets()
        fun use(preset: GradientMap) {
            setMap { preset.copy(amount = if (it.amount == 0f) 1f else it.amount) }
            chosenStop = 0
            redraw()
        }
        val all = GradientMap.PRESETS + own
        addView(row(all.mapIndexed { i, preset ->
            presetChip(preset, map.amount > 0f && map.stops == preset.stops && map.reverse == preset.reverse) { use(preset) }.apply {
                // Your own presets can be thrown away with a long press.
                val mine = i - GradientMap.PRESETS.size
                if (mine >= 0) setOnLongClickListener {
                    activity.choose(preset.name, listOf("Delete preset")) {
                        store(own.filterIndexed { j, _ -> j != mine })
                        redraw()
                    }
                    true
                }
            }
        }))
        slide("Map strength", 0f, 1f, map.amount, 0f, plain) { v -> setMap { it.copy(amount = v) } }

        chosenStop = chosenStop.coerceIn(0, map.stops.lastIndex)
        addView(GradientBar(activity, map, chosenStop, { next, i ->
            chosenStop = i
            write(read().copy(map = next))
        }, { redraw() }))
        addView(context.label("Tap to add a stop. Drag it far down to remove it.", 12f, Ui.MUTED).apply {
            setPadding(activity.dp(20), 0, activity.dp(20), activity.dp(4))
        })
        val stop = map.stops[chosenStop]
        fun setStop(change: (Stop) -> Stop) = setMap { m ->
            m.copy(name = "Custom", amount = if (m.amount == 0f) 1f else m.amount,
                stops = m.stops.mapIndexed { i, s -> if (i == chosenStop) change(s) else s })
        }
        addView(row(listOfNotNull(
            chip("Stop colour #%06X".format(stop.rgb), false) { pickColour("Stop", stop.rgb) { rgb -> setStop { it.copy(rgb = rgb) }; redraw() } },
            chip("Hex", false) { typeHex(stop.rgb) { rgb -> setStop { it.copy(rgb = rgb) }; redraw() } },
            if (map.stops.size > 2) chip("Delete stop", false) {
                setMap { m -> m.copy(name = "Custom", stops = m.stops.filterIndexed { i, _ -> i != chosenStop }) }
                chosenStop = 0
                redraw()
            } else null,
        )))
        slide("Stop position", 0f, 1f, stop.at, stop.at, plain) { v -> setStop { it.copy(at = v) } }
        addView(row(listOf(
            chip("Reverse", map.reverse) { setMap { it.copy(reverse = !it.reverse, amount = if (it.amount == 0f) 1f else it.amount) }; redraw() },
            chip("Space evenly", false) {
                setMap { m ->
                    val order = m.stops.indices.sortedBy { m.stops[it].at }
                    m.copy(stops = m.stops.mapIndexed { i, s -> s.copy(at = order.indexOf(i) / (m.stops.size - 1f), mid = 0.5f) })
                }
                redraw()
            },
            chip("Save preset", false) {
                val now = read().map
                store(own + now.copy(name = "Mine ${own.size + 1}"))
                redraw()
            },
        )))

        title("Random")
        slide("Temperature (cool to warm)", -1f, 1f, temperature, 0f, coolToWarm) { temperature = it }
        slide("Wildness", 0f, 1f, wildness, 0.35f, plain) { wildness = it }
        addView(activity.pill("Randomise", Ui.PAPER, Ui.INK) {
            use(GradientMap.random(kotlin.random.Random.nextInt(), temperature, wildness))
        }, LinearLayout.LayoutParams(MATCH_PARENT, activity.dp(44)).apply {
            setMargins(activity.dp(16), activity.dp(4), activity.dp(16), activity.dp(4))
        })
    }

    private fun typeHex(start: Int, done: (Int) -> Unit) {
        val field = EditText(activity).apply {
            setText("%06X".format(start))
            isSingleLine = true
            filters = arrayOf(InputFilter.LengthFilter(7))
        }
        AlertDialog.Builder(activity).setTitle("Hex colour").setView(field)
            .setPositiveButton("Use") { _, _ ->
                val text = field.text.toString().trim().removePrefix("#")
                val rgb = text.takeIf { it.length == 6 }?.toIntOrNull(16)
                if (rgb != null) done(rgb)
            }
            .setNegativeButton("Cancel", null).show()
    }

    /** A wheel for hue and strength, with a slider for how light the colour is. */
    private fun pickColour(name: String, start: Int, done: (Int) -> Unit) {
        activity.sheet("$name colour") { dialog ->
            val hsv = FloatArray(3).also { Color.colorToHSV(opaque(start), it) }
            val sample = View(context)
            fun paint() {
                sample.background = activity.rounded(Color.HSVToColor(hsv), 16)
            }
            paint()
            addView(ColorWheel(activity, hsv[0], hsv[1]) { h, s -> hsv[0] = h; hsv[1] = s; paint() },
                LinearLayout.LayoutParams(MATCH_PARENT, activity.dp(200)))
            slide("Lightness", 0f, 1f, hsv[2], hsv[2], darkToLight) { hsv[2] = it; paint() }
            addView(sample, LinearLayout.LayoutParams(MATCH_PARENT, activity.dp(32)).apply {
                setMargins(activity.dp(24), 0, activity.dp(24), activity.dp(8))
            })
            addView(activity.pill("Use", Ui.PAPER, Ui.INK) { dialog.dismiss(); done(Color.HSVToColor(hsv) and 0xffffff) },
                LinearLayout.LayoutParams(MATCH_PARENT, activity.dp(44)))
        }
    }

    private val icons = mapOf(
        MaskKind.SUBJECT to "◉", MaskKind.BACKGROUND to "◎", MaskKind.LINEAR to "▤", MaskKind.RADIAL to "◯",
        MaskKind.BRUSH to "✎", MaskKind.LUMINANCE to "◐", MaskKind.COLOUR to "◍",
    )

    /** The list of masks, or one mask opened up. */
    private fun LinearLayout.masks() {
        val edit = read()
        chosen = chosen.coerceIn(0, maxOf(0, edit.masks.lastIndex))
        val m = edit.masks.getOrNull(chosen)
        if (!open || m == null) return maskList(edit.masks)
        header(m)
        if (adjusting) adjustPage(m) else selectPage(m)
    }

    private fun LinearLayout.maskList(masks: List<Mask>) {
        masks.forEachIndexed { i, m ->
            val card = LinearLayout(activity).apply {
                gravity = Gravity.CENTER_VERTICAL
                background = activity.rounded(Ui.SURFACE, 14)
                setPadding(activity.dp(10), activity.dp(8), activity.dp(6), activity.dp(8))
                addView(ImageView(context).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    setImageBitmap(thumbnail(m))
                }, LinearLayout.LayoutParams(activity.dp(48), activity.dp(48)))
                addView(context.label("${m.kind.title} ${i + 1}" + if (m.off) "  (off)" else "", 15f).apply {
                    setPadding(activity.dp(12), 0, 0, 0)
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(chip(if (m.off) "Show" else "Hide", false) {
                    chosen = i
                    changeMask(m.copy(off = !m.off))
                    redraw()
                })
                addView(chip("⋯", false) {
                    activity.choose("${m.kind.title} ${i + 1}", listOf("Duplicate", "Delete")) { pick ->
                        val now = read()
                        val list = now.masks.toMutableList()
                        if (pick == 0) list.add(i + 1, list[i]) else list.removeAt(i)
                        write(now.copy(masks = list))
                        redraw()
                    }
                })
                setOnClickListener {
                    chosen = i
                    open = true
                    adjusting = false
                    showTint = true
                    scrolled = 0
                    redraw()
                }
            }
            addView(card, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                setMargins(activity.dp(12), activity.dp(4), activity.dp(12), activity.dp(4))
            })
        }
        addView(context.label(if (masks.isEmpty()) "Edit one part of the photo" else "Add another", 14f, Ui.MUTED).apply {
            setPadding(activity.dp(20), activity.dp(10), 0, activity.dp(4))
        })
        MaskKind.entries.chunked(4).forEach { line ->
            val tiles = LinearLayout(activity)
            line.forEach { kind ->
                tiles.addView(context.label("${icons[kind]}\n${kind.title}", 12f).apply {
                    gravity = Gravity.CENTER
                    background = activity.rounded(Ui.SURFACE, 14)
                    setOnClickListener { add(kind) }
                }, LinearLayout.LayoutParams(0, activity.dp(62), 1f).apply { setMargins(activity.dp(4), activity.dp(4), activity.dp(4), activity.dp(4)) })
            }
            repeat(4 - line.size) { tiles.addView(View(activity), LinearLayout.LayoutParams(0, 1, 1f).apply { setMargins(activity.dp(4), 0, activity.dp(4), 0) }) }
            addView(tiles, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(activity.dp(8), 0, activity.dp(8), 0) })
        }
    }

    private fun add(kind: MaskKind) {
        val now = read()
        write(now.copy(masks = now.masks + Mask.new(kind)))
        chosen = now.masks.size
        open = true
        adjusting = false
        showTint = true
        scrolled = 0
        redraw()
    }

    private fun LinearLayout.header(m: Mask) {
        fun go(toAdjust: Boolean) {
            adjusting = toAdjust
            // Seeing the selection matters while making it, the result while adjusting.
            showTint = !toAdjust
            scrolled = 0
            redraw()
        }
        addView(row(listOf(
            chip("‹ Masks", false) { open = false; scrolled = 0; redraw() },
            chip("1 · Select", !adjusting) { go(false) },
            chip("2 · Adjust", adjusting) { go(true) },
            chip("Overlay", showTint) { showTint = !showTint; redraw() },
        )))
    }

    private fun LinearLayout.selectPage(m: Mask) {
        val hint = when (m.kind) {
            MaskKind.RADIAL, MaskKind.LINEAR -> "Drag on the photo to place it"
            MaskKind.BRUSH -> "Paint on the photo"
            MaskKind.LUMINANCE -> "Tap the photo, or drag the band below"
            MaskKind.COLOUR -> "Tap the photo, or drag the band below"
            else -> "Found by the on-device model"
        }
        addView(context.label("${m.kind.title}: $hint", 13f, Ui.MUTED).apply {
            setPadding(activity.dp(20), activity.dp(4), activity.dp(20), activity.dp(4))
        })
        fun set(change: (Mask) -> Mask) {
            showTint = true
            read().masks.getOrNull(chosen)?.let { changeMask(change(it)) }
        }
        val start = Mask.new(m.kind)
        when (m.kind) {
            MaskKind.LUMINANCE -> {
                addView(RangeBar(activity, ColorTools.histogram(pixels(), false), m.value, m.size, m.feather, false) { c, h ->
                    set { it.copy(value = c, size = h) }
                })
                addView(row(listOf("Shadows" to 0.1f, "Midtones" to 0.5f, "Highlights" to 0.88f).map { (name, at) ->
                    chip(name, false) { set { it.copy(value = at, size = if (at == 0.5f) 0.2f else 0.18f) }; redraw() }
                }))
            }
            MaskKind.COLOUR -> addView(RangeBar(activity, ColorTools.histogram(pixels(), true), m.value / 360, m.size / 3,
                m.feather, true) { c, h -> set { it.copy(value = c * 360, size = h * 3) } })
            MaskKind.LINEAR -> {
                slide("Width", 0.02f, 1f, m.size, start.size, plain) { v -> set { it.copy(size = v) } }
                slide("Angle", -180f, 180f, m.value, 0f, plain) { v -> set { it.copy(value = v) } }
            }
            MaskKind.RADIAL, MaskKind.BRUSH ->
                slide("Size", 0.02f, 1f, m.size, start.size, plain) { v -> set { it.copy(size = v) } }
            else -> {}
        }
        if (m.kind == MaskKind.RADIAL || m.kind == MaskKind.BRUSH || m.kind == MaskKind.LUMINANCE || m.kind == MaskKind.COLOUR) {
            slide("Feather", 0f, 1f, m.feather, start.feather, plain) { v -> set { it.copy(feather = v) } }
        }
        addView(row(listOfNotNull(
            chip("Invert", m.invert) { set { it.copy(invert = !it.invert) }; redraw() },
            if (m.kind == MaskKind.BRUSH) chip("Clear", false) { set { it.copy(dabs = emptyList()) }; redraw() } else null,
        )))
    }

    private fun LinearLayout.adjustPage(m: Mask) {
        fun knob(name: String, value: Float, track: IntArray, next: (Mask, Float) -> Mask) =
            slide(name, -1f, 1f, value, 0f, track) { v ->
                // The tint would hide the very change being judged.
                showTint = false
                read().masks.getOrNull(chosen)?.let { changeMask(next(it, v)) }
            }
        knob("Exposure", m.exposure, darkToLight) { a, v -> a.copy(exposure = v) }
        knob("Contrast", m.contrast, plain) { a, v -> a.copy(contrast = v) }
        knob("Saturation", m.saturation, intArrayOf(Color.GRAY, Color.rgb(230, 60, 60))) { a, v -> a.copy(saturation = v) }
        knob("Warmth", m.warmth, coolToWarm) { a, v -> a.copy(warmth = v) }
        addView(row(listOf(chip("Reset", false) {
            read().masks.getOrNull(chosen)?.let { changeMask(it.copy(exposure = 0f, contrast = 0f, saturation = 0f, warmth = 0f)) }
            redraw()
        })))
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

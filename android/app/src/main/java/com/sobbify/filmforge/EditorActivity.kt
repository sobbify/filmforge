package com.sobbify.filmforge

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import com.sobbify.filmforge.framer.OnnxVision
import com.sobbify.filmforge.framer.Picture
import com.sobbify.filmforge.Ui.choose
import com.sobbify.filmforge.Ui.dp
import com.sobbify.filmforge.Ui.icon
import com.sobbify.filmforge.Ui.label
import com.sobbify.filmforge.Ui.pill
import com.sobbify.filmforge.Ui.ripple
import com.sobbify.filmforge.Ui.rounded
import com.sobbify.filmforge.Ui.setContentInsideBars
import com.sobbify.filmforge.Ui.sheet
import com.sobbify.filmforge.Ui.sheetRow
import com.sobbify.filmforge.Ui.slider
import java.util.concurrent.Executors
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** Develops any photo: film settings, adjustments and crop tools. The source file is never changed. */
class EditorActivity : Activity() {
    /** In the order the picture passes through them. */
    private enum class Tab(val icon: Int) {
        CROP(R.drawable.ic_crop), PREP(R.drawable.ic_prep), FILM(R.drawable.ic_film),
        ADJUST(R.drawable.ic_tune), COLOR(R.drawable.ic_saturation), CURVE(R.drawable.ic_curve)
    }

    /** Everything that decides what the picture looks like. */
    private data class Edit(val geometry: Geometry, val stock: Stock, val film: FilmSettings, val finishing: Finishing,
                            val curve: List<Float> = Curve.IDENTITY, val prep: Prep = Prep(),
                            val color: ColorEdit = ColorEdit())

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()

    private lateinit var picture: ZoomView
    private lateinit var cropView: CropView
    private lateinit var spinner: ProgressBar
    private lateinit var panel: LinearLayout
    private lateinit var maskView: MaskView
    private val colorPanel by lazy {
        ColorPanel(this, { edit.color }, { change(edit.copy(color = it)); maskView.invalidate() }, ::photoHues,
            { showTab(tab) }, ::photoPixels, ::maskThumbnail)
    }
    private val tabChips = HashMap<Tab, ImageView>()
    private var toolScroll = 0

    private var sourceUri: Uri? = null
    private var source: Bitmap? = null
    private lateinit var edit: Edit
    private var aspect: Float? = null
    private var tab = Tab.FILM
    private var tool = ""
    private val history = ArrayList<Edit>()
    private var at = -1
    // Remembers an edit once the sliders have been still for a moment.
    private val remember = Runnable {
        if (at < 0 || history[at] != edit) {
            while (history.size > at + 1) history.removeAt(history.size - 1)
            history.add(edit)
            at = history.size - 1
        }
    }

    private var before: Bitmap? = null
    private var after: Bitmap? = null
    private var requested: Edit? = null
    private var rendering = false

    // Touched by the worker thread only.
    private var developedKey: List<Any>? = null
    private var developed: Developed? = null
    private var matteKey: List<Any>? = null
    private var matte: Matte? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Focus.active(this)) {
            android.widget.Toast.makeText(this, "No distractions is on. Pictures open later.", android.widget.Toast.LENGTH_SHORT).show()
            return finish()
        }
        var fromCamera = intent.getBooleanExtra(EXTRA_FROM_CAMERA, false)
        var opened = incomingUri()
        // Our own pictures carry their stock in the name. Edit the untouched original when there
        // is one, so the film is not applied twice.
        val name = opened?.let { Photos.name(this, it) }?.takeIf { it.startsWith("filmforge_") }
        val made = name?.let { n -> Film.choices.firstOrNull { n.endsWith("_${it.id}.jpg") } }
        if (name != null && made != null) {
            Photos.find(this, name.removeSuffix("_${made.id}.jpg") + "_original.jpg")?.let {
                opened = it
                fromCamera = true
            }
        }
        val stock = made
            ?: Film.choices.firstOrNull { it.id == intent.getStringExtra(EXTRA_STOCK) }
            ?: Film.stocks.first { it.id == "portra" }
        edit = Edit(
            Geometry(), stock,
            FilmSettings(autoExposure = !fromCamera),
            Finishing(autoWhiteBalance = stock.autoWhiteBalance),
        )
        buildScreen()
        val incoming = savedInstanceState?.getString(STATE_URI)?.let(Uri::parse) ?: opened
        if (incoming != null) load(incoming) else pick()
    }

    @Suppress("DEPRECATION")
    private fun incomingUri(): Uri? =
        if (intent.action == Intent.ACTION_SEND) intent.getParcelableExtra(Intent.EXTRA_STREAM) else intent.data

    override fun onSaveInstanceState(state: Bundle) {
        super.onSaveInstanceState(state)
        sourceUri?.let { state.putString(STATE_URI, it.toString()) }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildScreen() {
        picture = ZoomView(this).apply {
            contentDescription = "Preview. Pinch or double tap to zoom, hold to see the original."
            onHold = { held -> setImageBitmap(if (held) before else after ?: before) }
        }
        cropView = CropView(this) { crop ->
            change(edit.copy(geometry = edit.geometry.copy(crop = crop)))
        }
        spinner = ProgressBar(this).apply {
            visibility = View.GONE
            indeterminateTintList = android.content.res.ColorStateList.valueOf(Ui.TEXT)
        }
        maskView = MaskView(this, { before }, { colorPanel }, { matte })
        val stage = FrameLayout(this).apply {
            addView(picture, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(maskView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(cropView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(spinner, FrameLayout.LayoutParams(dp(32), dp(32), Gravity.TOP or Gravity.END).apply {
                setMargins(0, dp(12), dp(12), 0)
            })
        }
        val undo = icon(R.drawable.ic_undo, "Undo") { step(-1) }
        val redo = icon(R.drawable.ic_redo, "Redo") { step(1) }
        val save = pill("Save", Ui.PAPER, Ui.INK) { saveMenu() }
        val top = FrameLayout(this).apply {
            setPadding(dp(12), 0, dp(16), 0)
            addView(pill("Cancel", Color.TRANSPARENT) { finish() }.apply { setPadding(dp(8), 0, dp(8), 0) },
                FrameLayout.LayoutParams(WRAP_CONTENT, dp(44), Gravity.START or Gravity.CENTER_VERTICAL))
            addView(LinearLayout(context).apply {
                addView(undo, LinearLayout.LayoutParams(dp(56), dp(48)))
                addView(redo, LinearLayout.LayoutParams(dp(56), dp(48)))
            }, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
            addView(save, FrameLayout.LayoutParams(dp(96), dp(44), Gravity.END or Gravity.CENTER_VERTICAL))
        }
        // The tabs sit in a floating dock; the open one is ringed in grey.
        val dock = LinearLayout(this).apply {
            background = rounded(Ui.SURFACE, 40)
            setPadding(dp(8), dp(6), dp(8), dp(6))
            for (t in Tab.entries) {
                val button = icon(t.icon, t.name.lowercase().replaceFirstChar { it.uppercase() }) { showTab(t) }
                tabChips[t] = button
                addView(FrameLayout(context).apply {
                    addView(button, FrameLayout.LayoutParams(dp(56), dp(56), Gravity.CENTER))
                }, LinearLayout.LayoutParams(0, dp(56), 1f))
            }
        }
        panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.BOTTOM
        }

        val screen = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(top, LinearLayout.LayoutParams(MATCH_PARENT, dp(68)))
            addView(stage, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(panel, LinearLayout.LayoutParams(MATCH_PARENT, dp(188)))
            addView(dock, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                setMargins(dp(14), dp(8), dp(14), dp(12))
            })
        }
        setContentInsideBars(screen)
        showTab(Tab.FILM)
    }

    private fun showTab(next: Tab) {
        if (next != tab) toolScroll = 0
        tab = next
        tabChips.forEach { (t, button) ->
            button.isSelected = t == next
            button.background = ripple(if (t == next) Ui.circle(Ui.RAISED) else null)
        }
        picture.visibility = if (next == Tab.CROP) View.INVISIBLE else View.VISIBLE
        cropView.visibility = if (next == Tab.CROP) View.VISIBLE else View.GONE
        panel.removeAllViews()
        when (next) {
            Tab.PREP -> prepPanel()
            Tab.FILM -> filmPanel()
            Tab.ADJUST -> adjustPanel()
            Tab.CURVE -> {
                panel.addView(CurveView(this, edit.curve) { change(edit.copy(curve = it)) },
                    LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
                panel.addView(pill("Reset curve") { change(edit.copy(curve = Curve.IDENTITY)); showTab(Tab.CURVE) },
                    LinearLayout.LayoutParams(WRAP_CONTENT, dp(40)).apply { gravity = Gravity.CENTER_HORIZONTAL })
            }
            Tab.CROP -> cropPanel()
            Tab.COLOR -> colorPanel.show(panel)
        }
        // The colour tools need more room than the other tabs.
        panel.layoutParams = panel.layoutParams.apply { height = dp(if (next == Tab.COLOR) 300 else 188) }
        maskView.visibility = if (next == Tab.COLOR && (colorPanel.mask != null || colorPanel.picking)) View.VISIBLE else View.GONE
        // Placing a mask needs the whole picture, unzoomed.
        if (maskView.visibility == View.VISIBLE) picture.fit()
        maskView.invalidate()
        showCropSource()
    }

    private fun percent(v: Float) = "${(v * 100).toInt()}%"
    private fun signed(v: Float) = String.format("%+.1f", v)
    private fun whole(v: Float) = String.format("%+d", v.toInt())

    /** One button in the tool row: a slider to show, a switch, or an action. */
    private class Tool(
        val name: String, val icon: Int, val on: Boolean = false,
        val control: (() -> View)? = null, val tap: (() -> Unit)? = null,
    )

    private fun strip(buttons: List<View>) = HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        isFillViewport = true
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER
            setPadding(dp(8), 0, dp(8), 0)
            buttons.forEach { addView(it) }
        })
        val keep = toolScroll
        post { scrollTo(keep, 0) }
        setOnScrollChangeListener { _, x, _, _, _ -> toolScroll = x }
    }

    /** A row of named tools; the chosen slider shows above it. */
    private fun tools(entries: List<Tool>) {
        if (entries.none { it.name == tool && it.control != null }) tool = entries.first { it.control != null }.name
        entries.first { it.name == tool }.control?.let { panel.addView(it()) }
        val buttons = entries.map { entry ->
            Ui.Tile(this, entry.icon, entry.name).apply {
                set(on = entry.on || entry.name == tool && entry.control != null)
                setOnClickListener {
                    if (entry.tap != null) entry.tap.invoke() else {
                        tool = entry.name
                        showTab(tab)
                    }
                }
            }
        }
        panel.addView(strip(buttons), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) })
    }

    private fun knob(name: String, icon: Int, min: Float, max: Float, value: Float, step: Float,
                     format: (Float) -> String, next: Edit.(Float) -> Edit) =
        Tool(name, icon, control = { slider(name, min, max, value, step, format) { change(edit.next(it)) } })

    private fun toggle(name: String, icon: Int, on: Boolean, next: Edit) =
        Tool(name, icon, on = on, tap = { change(next); showTab(tab) })

    private fun prepPanel() {
        val p = edit.prep
        tools(listOf(
            knob("Warmth", R.drawable.ic_warmth, -1f, 1f, p.warmth, 0.05f, ::signed) { copy(prep = prep.copy(warmth = it)) },
            knob("Shadows", R.drawable.ic_shadows, -1f, 1f, p.shadows, 0.05f, ::signed) { copy(prep = prep.copy(shadows = it)) },
            knob("Highlights", R.drawable.ic_highlights, -1f, 1f, p.highlights, 0.05f, ::signed) { copy(prep = prep.copy(highlights = it)) },
            toggle("Auto WB", R.drawable.ic_auto, p.autoWb, edit.copy(prep = p.copy(autoWb = !p.autoWb))),
        ))
    }

    private fun chooseFilm() {
        val sample = before ?: return
        showPresets(sample, Film.choices.indexOf(edit.stock), { pick() }) { s ->
            change(edit.copy(stock = s, finishing = edit.finishing.copy(autoWhiteBalance = s.autoWhiteBalance)))
            showTab(Tab.FILM)
        }
    }

    private fun filmPanel() {
        val f = edit.film
        if (edit.stock.index < 0) {
            // No film, so there is nothing to set beyond choosing one.
            panel.addView(strip(listOf(Ui.Tile(this, R.drawable.ic_film, edit.stock.name).apply {
                setOnClickListener { chooseFilm() }
            })))
            return
        }
        tools(listOf(
            Tool(edit.stock.name, R.drawable.ic_film, tap = { chooseFilm() }),
            knob("Exposure", R.drawable.ic_exposure, -4f, 2f, f.exposure, 0.1f, ::signed) { copy(film = film.copy(exposure = it)) },
            toggle("Auto exposure", R.drawable.ic_auto, f.autoExposure, edit.copy(film = f.copy(autoExposure = !f.autoExposure))),
            knob("Develop", R.drawable.ic_develop, -1f, 1f, f.development, 0.1f, ::signed) { copy(film = film.copy(development = it)) },
            knob("Film WB", R.drawable.ic_warmth, -1f, 1f, f.temperature, 0.05f, ::signed) { copy(film = film.copy(temperature = it)) },
            knob("Grain", R.drawable.ic_grain, 0f, 3f, f.grain, 0.05f, ::percent) { copy(film = film.copy(grain = it)) },
            knob("Clumping", R.drawable.ic_clump, 0f, 2f, f.clump, 0.05f, ::percent) { copy(film = film.copy(clump = it)) },
            knob("Halation", R.drawable.ic_halation, 0f, 2f, f.halation, 0.05f, ::percent) { copy(film = film.copy(halation = it)) },
            knob("Lens", R.drawable.ic_lens, 0f, 1f, f.lens, 0.05f, ::percent) { copy(film = film.copy(lens = it)) },
        ))
    }

    private fun adjustPanel() {
        val a = edit.finishing
        tools(listOf(
            knob("Exposure", R.drawable.ic_exposure, -2f, 2f, a.exposure, 0.1f, ::signed) { copy(finishing = finishing.copy(exposure = it)) },
            knob("Contrast", R.drawable.ic_contrast, -100f, 100f, a.contrast, 1f, ::whole) { copy(finishing = finishing.copy(contrast = it)) },
            knob("Saturation", R.drawable.ic_saturation, -100f, 100f, a.saturation, 1f, ::whole) { copy(finishing = finishing.copy(saturation = it)) },
            knob("Warmth", R.drawable.ic_warmth, -100f, 100f, a.temperature, 1f, ::whole) { copy(finishing = finishing.copy(temperature = it)) },
            knob("Tint", R.drawable.ic_tint, -100f, 100f, a.tint, 1f, ::whole) { copy(finishing = finishing.copy(tint = it)) },
            toggle("Auto WB", R.drawable.ic_auto, a.autoWhiteBalance, edit.copy(finishing = a.copy(autoWhiteBalance = !a.autoWhiteBalance))),
            knob("WB strength", R.drawable.ic_strength, 0f, 1f, a.wbStrength, 0.05f, ::percent) { copy(finishing = finishing.copy(wbStrength = it)) },
        ))
    }

    private fun cropPanel() {
        val shapes = listOf<Pair<String, Float?>>(
            "Free" to null, "Original" to 0f, "1:1" to 1f, "4:5" to 4f / 5, "5:4" to 5f / 4,
            "3:4" to 3f / 4, "4:3" to 4f / 3, "9:16" to 9f / 16, "16:9" to 16f / 9,
        )
        panel.addView(slider("Straighten", -45f, 45f, edit.geometry.straighten, 0.5f, ::signed) {
            change(edit.copy(geometry = edit.geometry.copy(straighten = it)))
            showCropSource()
        })
        fun action(name: String, icon: Int, run: () -> Unit) = Ui.Tile(this, icon, name).apply { setOnClickListener { run() } }
        panel.addView(strip(listOf(
            action("Flip", R.drawable.ic_mirror) { reshape(edit.geometry.copy(mirrored = !edit.geometry.mirrored, crop = Crop())) },
            action("90°", R.drawable.ic_turn) {
                // Turning after a mirror runs the other way round.
                val turn = if (edit.geometry.mirrored) 3 else 1
                reshape(edit.geometry.copy(quarterTurns = (edit.geometry.quarterTurns + turn) % 4, crop = Crop()))
            },
            action("Ratio", R.drawable.ic_ratio) { choose("Ratio", shapes.map { it.first }) { setShape(shapes[it].second) } },
            action("Reset", R.drawable.ic_reset) {
                reshape(Geometry())
                showTab(Tab.CROP)
            },
        )), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) })
    }

    private fun step(by: Int) {
        main.removeCallbacks(remember)
        remember.run()
        val next = at + by
        if (next !in history.indices) return
        at = next
        edit = history[at]
        requested = edit
        render()
        showTab(tab)
    }

    private fun saveMenu() {
        choose("Save", listOf("Save", "Share", "Save in several stocks", "Open another photo")) {
            when (it) {
                0 -> chooseSize(share = false)
                1 -> chooseSize(share = true)
                2 -> chooseStocks()
                else -> pick()
            }
        }
    }

    private fun reshape(geometry: Geometry) {
        aspect = null
        change(edit.copy(geometry = geometry))
        showCropSource()
    }

    /** null is free; 0 means the picture's own shape. */
    private fun setShape(ratio: Float?) {
        val bitmap = source ?: return
        val image = Photos.orient(bitmap, edit.geometry)
        aspect = if (ratio == 0f) image.width.toFloat() / image.height else ratio
        val crop = aspect?.let { CropMath.centred(image.width, image.height, it) } ?: edit.geometry.crop
        change(edit.copy(geometry = edit.geometry.copy(crop = crop)))
        showCropSource()
    }

    private fun showCropSource() {
        if (tab != Tab.CROP) return
        val bitmap = source ?: return
        cropView.show(Photos.orient(bitmap, edit.geometry), edit.geometry.crop, aspect)
    }

    private fun pick() {
        val open = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            // Some file apps label DNG as a plain binary file.
            .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", "image/x-adobe-dng", "application/octet-stream"))
        startActivityForResult(open, PICK)
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val uri = data?.data
        if (requestCode == PICK && resultCode == RESULT_OK && uri != null) {
            edit = edit.copy(geometry = Geometry(), film = edit.film.copy(autoExposure = true))
            load(uri)
            showTab(tab)
        } else if (source == null && sourceUri == null) {
            finish()
        }
    }

    private fun load(uri: Uri) {
        sourceUri = uri
        aspect = null
        history.clear()
        at = -1
        busy(true)
        worker.execute {
            try {
                val bitmap = Photos.decode(this, uri, PREVIEW_SIDE)
                developedKey = null
                main.post {
                    if (sourceUri != uri) return@post
                    source = bitmap
                    after = null
                    before = bitmap
                    picture.setImageBitmap(bitmap)
                    showTab(tab) // the dial previews the new photo
                    change(edit)
                }
            } catch (e: Throwable) {
                main.post {
                    busy(false)
                    toast("Could not open that picture")
                }
            }
        }
    }

    private fun change(next: Edit) {
        edit = next
        main.removeCallbacks(remember)
        main.postDelayed(remember, 400)
        requested = next
        render()
    }

    /** Renders the newest request; ones that arrive meanwhile replace each other. */
    private fun render() {
        val bitmap = source ?: return
        val job = requested ?: return
        if (rendering || worker.isShutdown) return
        requested = null
        rendering = true
        busy(true)
        worker.execute {
            var result: Bitmap? = null
            var original: Bitmap? = null
            var error: String? = null
            try {
                original = Photos.apply(bitmap, job.geometry, PREVIEW_SIDE)
                val key = listOf(job.geometry, job.prep, job.stock.index, job.film)
                var frame = developed
                if (frame == null || key != developedKey) {
                    frame = Film.develop(job.prep.apply(original), job.stock, job.film)
                    developed = frame
                    developedKey = key
                }
                result = Film.finish(frame, job.finishing)
                run {
                    // Found as soon as a mask asks, so that it can be shown before it is adjusted.
                    val needs = job.color.masks.any { it.kind == MaskKind.SUBJECT || it.kind == MaskKind.BACKGROUND }
                    if (needs && matteKey != listOf(bitmap, job.geometry)) {
                        matte = findSubject(original)
                        matteKey = listOf(bitmap, job.geometry)
                    }
                    result = colour(result, job.color, matte)
                }
                result = effects(Curve.apply(result!!, job.curve), job.color)
            } catch (e: OutOfMemoryError) {
                error = "Not enough memory for this picture"
            } catch (e: Exception) {
                error = e.message ?: "Could not develop the picture"
            }
            main.post {
                rendering = false
                if (bitmap === source) {
                    result?.let {
                        before = original
                        after = it
                        picture.setImageBitmap(it)
                        maskView.invalidate()
                    }
                    error?.let(::toast)
                }
                if (requested != null) render() else busy(false)
            }
        }
    }

    private fun colour(source: Bitmap, color: ColorEdit, subject: Matte?): Bitmap {
        if (color.neutral) return source
        val w = source.width
        val h = source.height
        val pixels = IntArray(w * h)
        source.getPixels(pixels, 0, w, 0, 0, w, h)
        ColorTools.apply(pixels, w, h, color, subject)
        return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
    }

    private fun effects(source: Bitmap, color: ColorEdit): Bitmap {
        if (color.halftone.amount == 0f && color.grain.amount == 0f) return source
        val w = source.width
        val h = source.height
        val pixels = IntArray(w * h)
        source.getPixels(pixels, 0, w, 0, 0, w, h)
        // With a gradient map on, the single screen prints in its darkest colour on its lightest.
        val mapped = color.map.amount > 0f
        Effects.apply(pixels, w, h, color.halftone, color.grain,
            if (mapped) color.map.dark else 0, if (mapped) color.map.light else 0xffffff)
        return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
    }

    /** Runs the subject model once. It takes a moment, so the answer is kept. */
    private fun findSubject(source: Bitmap): Matte? {
        val small = Bitmap.createScaledBitmap(source, 448, max(1, 448 * source.height / source.width), true)
        val pixels = IntArray(small.width * small.height)
        small.getPixels(pixels, 0, small.width, 0, 0, small.width, small.height)
        val vision = OnnxVision(this)
        return try {
            vision.saliency(Picture(small.width, small.height, pixels))?.let { Matte(it.size, it.values) }
        } finally {
            vision.close()
        }
    }

    private fun photoPixels(): IntArray {
        val shown = before ?: return IntArray(0)
        val small = Bitmap.createScaledBitmap(shown, 96, 96, true)
        return IntArray(96 * 96).also { small.getPixels(it, 0, 96, 0, 0, 96, 96) }
    }

    /** The selection in black and white, as a small square. */
    private fun maskThumbnail(mask: Mask): Bitmap? {
        val pixels = photoPixels()
        if (pixels.isEmpty()) return null
        val aspect = before?.let { it.width.toFloat() / it.height } ?: 1f
        val shades = IntArray(pixels.size) { i ->
            val p = pixels[i]
            val w = ColorTools.weight(mask, (i % 96 + 0.5f) / 96, (i / 96 + 0.5f) / 96, aspect,
                ((p shr 16) and 255) / 255f, ((p shr 8) and 255) / 255f, (p and 255) / 255f, matte)
            val v = (w * 255).toInt().coerceIn(0, 255)
            (255 shl 24) or (v shl 16) or (v shl 8) or v
        }
        // Stretched back to the picture's shape, so the thumbnail crops like the photo does.
        val square = Bitmap.createBitmap(shades, 96, 96, Bitmap.Config.ARGB_8888)
        return Bitmap.createScaledBitmap(square, max(1, (96 * aspect).toInt()), 96, true)
    }

    private fun photoHues(): List<Float> {
        val shown = after ?: before ?: return emptyList()
        val small = Bitmap.createScaledBitmap(shown, 96, 96, true)
        val pixels = IntArray(96 * 96)
        small.getPixels(pixels, 0, 96, 0, 0, 96, 96)
        return ColorTools.mainHues(pixels)
    }

    private fun chooseSize(share: Boolean) {
        if (source == null) return
        val sizes = intArrayOf(2048, 3072, 4096)
        val names = listOf("Standard, 2048 px", "Large, 3072 px", "Maximum, 4096 px (slow)")
        choose("Long side", names) { export(sizes[it], share) }
    }

    private fun export(side: Int, share: Boolean, stocks: List<Stock> = listOf(edit.stock)) {
        val uri = sourceUri ?: return
        val job = edit
        val waiting = sheet("Developing…", cancelable = false) {
            addView(ProgressBar(context).apply {
                indeterminateTintList = android.content.res.ColorStateList.valueOf(Ui.ACCENT)
            }, LinearLayout.LayoutParams(MATCH_PARENT, dp(56)))
        }
        worker.execute {
            var saved: Uri? = null
            var error: String? = null
            try {
                // Decode larger when cropping, so the cropped picture can still reach the chosen size.
                val crop = job.geometry.crop
                val decodeSide = min(8192, ceil(side / max(0.1f, max(crop.width, crop.height))).toInt())
                val input = job.prep.apply(Photos.apply(Photos.decode(this, uri, decodeSide), job.geometry, side))
                // One picture per chosen stock, each with that stock's own white balance default.
                val subject = if (job.color.masks.any { it.kind == MaskKind.SUBJECT || it.kind == MaskKind.BACKGROUND })
                    findSubject(input) else null
                for (stock in stocks) {
                    val finishing = if (stocks.size == 1) job.finishing
                        else job.finishing.copy(autoWhiteBalance = stock.autoWhiteBalance)
                    val developedOne = Film.finish(Film.develop(input, stock, job.film), finishing)
                    val result = effects(Curve.apply(colour(developedOne, job.color, subject), job.curve), job.color)
                    saved = Photos.save(this, result, Photos.newName(stock.id))
                }
            } catch (e: OutOfMemoryError) {
                error = "Not enough memory. Try a smaller size."
            } catch (e: Exception) {
                error = e.message ?: "Could not save the picture"
            }
            main.post {
                if (!isDestroyed) {
                    waiting.dismiss()
                    error?.let(::toast)
                    saved?.let { if (share) send(it) else toast("Saved to Pictures/FilmForge") }
                }
            }
        }
    }

    private fun chooseStocks() {
        if (source == null) return
        val picked = BooleanArray(Film.stocks.size)
        sheet("Several stocks") { dialog ->
            addView(pill("Save all", Ui.PAPER, Ui.INK) {
                val stocks = Film.stocks.filterIndexed { i, _ -> picked[i] }
                if (stocks.isNotEmpty()) {
                    dialog.dismiss()
                    export(2048, false, stocks)
                }
            }, LinearLayout.LayoutParams(MATCH_PARENT, dp(48)).apply { setMargins(dp(8), 0, dp(8), dp(8)) })
            Film.stocks.forEachIndexed { i, stock ->
                addView(context.sheetRow(stock.name) {
                    picked[i] = !picked[i]
                    it.isSelected = picked[i]
                    it.setTextColor(if (picked[i]) Ui.ACCENT else Ui.TEXT)
                    it.text = if (picked[i]) "${stock.name}  ●" else stock.name
                }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }
        }
    }

    private fun send(uri: Uri) {
        val intent = Intent(Intent.ACTION_SEND)
            .setType("image/jpeg")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(intent, "Share photo"))
    }

    private fun busy(on: Boolean) {
        spinner.visibility = if (on) View.VISIBLE else View.GONE
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    override fun onDestroy() {
        worker.shutdown()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_STOCK = "stock"
        const val EXTRA_FROM_CAMERA = "fromCamera"
        private const val STATE_URI = "uri"
        private const val PICK = 1
        private const val PREVIEW_SIDE = 1600
    }
}

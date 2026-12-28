package com.sobbify.filmforge

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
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
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.sobbify.filmforge.Ui.chip
import com.sobbify.filmforge.Ui.dp
import com.sobbify.filmforge.Ui.icon
import com.sobbify.filmforge.Ui.row
import com.sobbify.filmforge.Ui.setContentInsideBars
import com.sobbify.filmforge.Ui.setSelectedLook
import com.sobbify.filmforge.Ui.slider
import com.sobbify.filmforge.Ui.strip
import java.util.concurrent.Executors
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** Develops any photo: film settings, adjustments and crop tools. The source file is never changed. */
class EditorActivity : Activity() {
    /** In the order the picture passes through them. */
    private enum class Tab(val icon: Int) {
        CROP(R.drawable.ic_crop), PREP(R.drawable.ic_prep), FILM(R.drawable.ic_film),
        ADJUST(R.drawable.ic_tune), CURVE(R.drawable.ic_curve)
    }

    /** Everything that decides what the picture looks like. */
    private data class Edit(val geometry: Geometry, val stock: Stock, val film: FilmSettings, val finishing: Finishing,
                            val curve: List<Float> = Curve.IDENTITY, val prep: Prep = Prep())

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()

    private lateinit var picture: ImageView
    private lateinit var cropView: CropView
    private lateinit var spinner: ProgressBar
    private lateinit var panel: LinearLayout
    private val tabChips = HashMap<Tab, TextView>()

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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        var fromCamera = intent.getBooleanExtra(EXTRA_FROM_CAMERA, false)
        var opened = incomingUri()
        // Our own pictures carry their stock in the name. Edit the untouched original when there
        // is one, so the film is not applied twice.
        val name = opened?.let { Photos.name(this, it) }?.takeIf { it.startsWith("filmforge_") }
        val made = name?.let { n -> Film.stocks.firstOrNull { n.endsWith("_${it.id}.jpg") } }
        if (name != null && made != null) {
            Photos.find(this, name.removeSuffix("_${made.id}.jpg") + "_original.jpg")?.let {
                opened = it
                fromCamera = true
            }
        }
        val stock = made
            ?: Film.stocks.firstOrNull { it.id == intent.getStringExtra(EXTRA_STOCK) }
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
        picture = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "Preview. Hold to see the original."
            zoomable { held -> setImageBitmap(if (held) before else after ?: before) }
        }
        cropView = CropView(this) { crop ->
            change(edit.copy(geometry = edit.geometry.copy(crop = crop)))
        }
        spinner = ProgressBar(this).apply { visibility = View.GONE }
        val stage = FrameLayout(this).apply {
            addView(picture, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(cropView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(spinner, FrameLayout.LayoutParams(dp(40), dp(40), Gravity.TOP or Gravity.END))
        }
        val top = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            fun gapView() = addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
            addView(chip("Cancel") { finish() })
            gapView()
            addView(icon(R.drawable.ic_undo, "Undo") { step(-1) })
            addView(icon(R.drawable.ic_redo, "Redo") { step(1) })
            gapView()
            addView(chip("Save") { saveMenu() })
        }
        val tabs = row(*Tab.entries.map { t ->
            icon(t.icon, t.name.lowercase()) { showTab(t) }.also { tabChips[t] = it }
        }.toTypedArray()).apply { gravity = Gravity.CENTER }
        panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val screen = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(top)
            addView(stage, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(ScrollView(context).apply { addView(panel) }, LinearLayout.LayoutParams(MATCH_PARENT, dp(210)))
            addView(tabs)
        }
        setContentInsideBars(screen)
        showTab(Tab.FILM)
    }

    private fun showTab(next: Tab) {
        tab = next
        tabChips.forEach { (t, chip) -> chip.setSelectedLook(t == next) }
        picture.visibility = if (next == Tab.CROP) View.INVISIBLE else View.VISIBLE
        cropView.visibility = if (next == Tab.CROP) View.VISIBLE else View.GONE
        panel.removeAllViews()
        when (next) {
            Tab.PREP -> prepPanel()
            Tab.FILM -> filmPanel()
            Tab.ADJUST -> adjustPanel()
            Tab.CURVE -> {
                panel.addView(CurveView(this, edit.curve) { change(edit.copy(curve = it)) },
                    LinearLayout.LayoutParams(MATCH_PARENT, dp(180)))
                panel.addView(row(chip("Reset curve") { change(edit.copy(curve = Curve.IDENTITY)); showTab(Tab.CURVE) }))
            }
            Tab.CROP -> cropPanel()
        }
        showCropSource()
    }

    private fun percent(v: Float) = "${(v * 100).toInt()}%"
    private fun signed(v: Float) = String.format("%+.1f", v)
    private fun whole(v: Float) = String.format("%+d", v.toInt())

    /** A row of named tools; the chosen one shows its single control underneath. */
    private fun tools(entries: List<Pair<String, () -> View?>>) {
        if (entries.none { it.first == tool }) tool = entries.first().first
        val chips = entries.map { (name, control) ->
            chip(name) {
                tool = name
                showTab(tab)
            }.apply { setSelectedLook(name == tool) }
        }
        panel.addView(strip(row(*chips.toTypedArray())))
        entries.first { it.first == tool }.second()?.let { panel.addView(it) }
    }

    private fun knob(name: String, min: Float, max: Float, value: Float, step: Float, format: (Float) -> String,
                     next: Edit.(Float) -> Edit): Pair<String, () -> View?> =
        name to { slider(name, min, max, value, step, format) { change(edit.next(it)) } }

    private fun toggle(name: String, on: Boolean, next: Edit): Pair<String, () -> View?> = name to {
        chip(if (on) "$name: on" else "$name: off") { change(next); showTab(tab) }.apply { setSelectedLook(on) }
    }

    private fun prepPanel() {
        val p = edit.prep
        tools(listOf(
            knob("Warmth", -1f, 1f, p.warmth, 0.05f, ::signed) { copy(prep = prep.copy(warmth = it)) },
            knob("Shadows", -1f, 1f, p.shadows, 0.05f, ::signed) { copy(prep = prep.copy(shadows = it)) },
            knob("Highlights", -1f, 1f, p.highlights, 0.05f, ::signed) { copy(prep = prep.copy(highlights = it)) },
            toggle("Auto WB", p.autoWb, edit.copy(prep = p.copy(autoWb = !p.autoWb))),
        ))
    }

    private fun filmPanel() {
        val f = edit.film
        panel.addView(chip(edit.stock.name) {
            before?.let { sample ->
                showPresets(sample, edit.stock.index) { s ->
                    change(edit.copy(stock = s, finishing = edit.finishing.copy(autoWhiteBalance = s.autoWhiteBalance)))
                    showTab(Tab.FILM)
                }
            }
        })
        tools(listOf(
            knob("Exposure", -4f, 2f, f.exposure, 0.1f, ::signed) { copy(film = film.copy(exposure = it)) },
            toggle("Auto exposure", f.autoExposure, edit.copy(film = f.copy(autoExposure = !f.autoExposure))),
            knob("Develop", -1f, 1f, f.development, 0.1f, ::signed) { copy(film = film.copy(development = it)) },
            knob("Film WB", -1f, 1f, f.temperature, 0.05f, ::signed) { copy(film = film.copy(temperature = it)) },
            knob("Grain", 0f, 3f, f.grain, 0.05f, ::percent) { copy(film = film.copy(grain = it)) },
            knob("Clumping", 0f, 2f, f.clump, 0.05f, ::percent) { copy(film = film.copy(clump = it)) },
            knob("Halation", 0f, 2f, f.halation, 0.05f, ::percent) { copy(film = film.copy(halation = it)) },
            knob("Lens", 0f, 1f, f.lens, 0.05f, ::percent) { copy(film = film.copy(lens = it)) },
        ))
    }

    private fun adjustPanel() {
        val a = edit.finishing
        tools(listOf(
            knob("Exposure", -2f, 2f, a.exposure, 0.1f, ::signed) { copy(finishing = finishing.copy(exposure = it)) },
            knob("Contrast", -100f, 100f, a.contrast, 1f, ::whole) { copy(finishing = finishing.copy(contrast = it)) },
            knob("Saturation", -100f, 100f, a.saturation, 1f, ::whole) { copy(finishing = finishing.copy(saturation = it)) },
            knob("Warmth", -100f, 100f, a.temperature, 1f, ::whole) { copy(finishing = finishing.copy(temperature = it)) },
            knob("Tint", -100f, 100f, a.tint, 1f, ::whole) { copy(finishing = finishing.copy(tint = it)) },
            toggle("Auto WB", a.autoWhiteBalance, edit.copy(finishing = a.copy(autoWhiteBalance = !a.autoWhiteBalance))),
            knob("WB strength", 0f, 1f, a.wbStrength, 0.05f, ::percent) { copy(finishing = finishing.copy(wbStrength = it)) },
        ))
    }

    private fun cropPanel() {
        val shapes = listOf<Pair<String, Float?>>(
            "Free" to null, "Original" to 0f, "1:1" to 1f, "4:5" to 4f / 5, "5:4" to 5f / 4,
            "3:4" to 3f / 4, "4:3" to 4f / 3, "9:16" to 9f / 16, "16:9" to 16f / 9,
        )
        panel.addView(strip(row(
            chip("Flip") { reshape(edit.geometry.copy(mirrored = !edit.geometry.mirrored, crop = Crop())) },
            chip("90°") {
                // Turning after a mirror runs the other way round.
                val turn = if (edit.geometry.mirrored) 3 else 1
                reshape(edit.geometry.copy(quarterTurns = (edit.geometry.quarterTurns + turn) % 4, crop = Crop()))
            },
            chip("Ratio") {
                AlertDialog.Builder(this)
                    .setItems(shapes.map { it.first }.toTypedArray()) { _, i -> setShape(shapes[i].second) }
                    .show()
            },
            chip("Reset") {
                reshape(Geometry())
                showTab(Tab.CROP)
            },
        )))
        panel.addView(slider("Straighten", -45f, 45f, edit.geometry.straighten, 0.5f, ::signed) {
            change(edit.copy(geometry = edit.geometry.copy(straighten = it)))
            showCropSource()
        })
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
        AlertDialog.Builder(this)
            .setItems(arrayOf("Save", "Share", "Save in several stocks", "Open another photo")) { _, which ->
                when (which) {
                    0 -> chooseSize(share = false)
                    1 -> chooseSize(share = true)
                    2 -> chooseStocks()
                    else -> pick()
                }
            }.show()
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
                result = Curve.apply(Film.finish(frame, job.finishing), job.curve)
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
                    }
                    error?.let(::toast)
                }
                if (requested != null) render() else busy(false)
            }
        }
    }

    private fun chooseSize(share: Boolean) {
        if (source == null) return
        val sizes = intArrayOf(2048, 3072, 4096)
        val names = arrayOf("Standard, 2048 px", "Large, 3072 px", "Maximum, 4096 px (slow)")
        AlertDialog.Builder(this)
            .setTitle("Long side")
            .setItems(names) { _, which -> export(sizes[which], share) }
            .show()
    }

    private fun export(side: Int, share: Boolean, stocks: List<Stock> = listOf(edit.stock)) {
        val uri = sourceUri ?: return
        val job = edit
        val waiting = AlertDialog.Builder(this).setMessage("Developing…").setCancelable(false).show()
        worker.execute {
            var saved: Uri? = null
            var error: String? = null
            try {
                // Decode larger when cropping, so the cropped picture can still reach the chosen size.
                val crop = job.geometry.crop
                val decodeSide = min(8192, ceil(side / max(0.1f, max(crop.width, crop.height))).toInt())
                val input = job.prep.apply(Photos.apply(Photos.decode(this, uri, decodeSide), job.geometry, side))
                // One picture per chosen stock, each with that stock's own white balance default.
                for (stock in stocks) {
                    val finishing = if (stocks.size == 1) job.finishing
                        else job.finishing.copy(autoWhiteBalance = stock.autoWhiteBalance)
                    val result = Curve.apply(Film.finish(Film.develop(input, stock, job.film), finishing), job.curve)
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
        AlertDialog.Builder(this)
            .setTitle("Develop into several stocks")
            .setMultiChoiceItems(Film.stocks.map { it.name }.toTypedArray(), picked) { _, i, on -> picked[i] = on }
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save all") { _, _ ->
                val stocks = Film.stocks.filterIndexed { i, _ -> picked[i] }
                if (stocks.isNotEmpty()) export(2048, false, stocks)
            }.show()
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
        private const val PREVIEW_SIDE = 1200
    }
}

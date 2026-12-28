package com.sobbify.filmforge

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.SurfaceTexture
import android.media.MediaActionSound
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.OrientationEventListener
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.sobbify.filmforge.Ui.chip
import com.sobbify.filmforge.Ui.dp
import com.sobbify.filmforge.Ui.icon
import com.sobbify.filmforge.Ui.setIcon
import com.sobbify.filmforge.Ui.label
import com.sobbify.filmforge.Ui.row
import com.sobbify.filmforge.Ui.setContentInsideBars
import com.sobbify.filmforge.Ui.setSelectedLook
import com.sobbify.filmforge.Ui.slider
import com.sobbify.filmforge.Ui.strip
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.roundToInt

/** The camera: live film preview, stock picker and shutter. */
class CameraActivity : Activity() {
    private val prefs by lazy { getSharedPreferences("camera", MODE_PRIVATE) }
    private val main = Handler(Looper.getMainLooper())
    private val tables = Executors.newSingleThreadExecutor()
    private val lutCache = HashMap<Int, ByteArray>()
    private val sound = MediaActionSound()

    private lateinit var camera: CameraController
    private lateinit var preview: LutPreviewView
    private lateinit var overlay: ViewfinderOverlay
    private lateinit var countdown: TextView
    private lateinit var notice: LinearLayout
    private lateinit var exposureHolder: FrameLayout
    private lateinit var flashButton: TextView
    private lateinit var zoomReading: TextView
    private lateinit var thumbnail: ImageView
    private lateinit var shutter: View
    private lateinit var stockButton: TextView
    private lateinit var toastPill: TextView
    private val hidePill = Runnable { toastPill.visibility = View.GONE }

    private var texture: SurfaceTexture? = null
    private var resumed = false
    private var front = false
    private var flash = Flash.OFF
    private var timerSeconds = 0
    private var exportSize = 2048
    private var stockIndex = 0
    private var zoom = 1f
    private var deviceDegrees = 0
    private var busy = false
    private var askedPermission = false

    private val stock get() = Film.stocks[stockIndex]

    private val orientationListener by lazy {
        object : OrientationEventListener(this) {
            override fun onOrientationChanged(degrees: Int) {
                if (degrees != ORIENTATION_UNKNOWN) deviceDegrees = ((degrees + 45) / 90 * 90) % 360
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        stockIndex = Film.stocks.indexOfFirst { it.id == prefs.getString("stock", "portra") }.coerceAtLeast(0)
        exportSize = prefs.getInt("size", 2048)
        camera = CameraController(this, ::onCameraReady) { message ->
            busy = false
            toast(message)
        }
        buildScreen()
        selectStock(stockIndex)
    }

    private fun buildScreen() {
        preview = LutPreviewView(this) { surface ->
            texture = surface
            openCamera()
        }
        overlay = ViewfinderOverlay(this)
        countdown = label("", 96f).apply { gravity = Gravity.CENTER }
        notice = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Ui.BACKGROUND)
            visibility = View.GONE
            addView(label("Allow camera access to shoot film.", 15f).apply { gravity = Gravity.CENTER })
            addView(Button(context).apply {
                text = "Allow camera"
                setOnClickListener { requestCamera() }
            }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }
        val frame = ThreeByFour(this).apply {
            addView(preview)
            addView(this@CameraActivity.overlay)
            addView(countdown)
            addView(notice)
        }
        attachGestures(overlay)

        toastPill = label("", 14f, Color.BLACK).apply {
            background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(8).toFloat(); setColor(Color.rgb(242, 242, 242)) }
            setPadding(dp(14), dp(8), dp(14), dp(8))
            visibility = View.GONE
        }
        frame.addView(toastPill, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(20) })
        flashButton = icon(R.drawable.ic_flash_off, "Flash off") { cycleFlash() }
        val timer = icon(R.drawable.ic_timer, "Timer") {
            timerSeconds = when (timerSeconds) { 0 -> 3; 3 -> 10; else -> 0 }
            it.text = if (timerSeconds == 0) "" else " ${timerSeconds}s"
            announce(if (timerSeconds == 0) "TIMER OFF" else "TIMER ${timerSeconds}s")
        }
        val grid = icon(R.drawable.ic_grid, "Grid") {
            overlay.grid = (overlay.grid + 1) % ViewfinderOverlay.GRIDS.size
            it.contentDescription = ViewfinderOverlay.GRIDS[overlay.grid]
            it.setSelectedLook(overlay.grid != 0)
            announce(if (overlay.grid == 0) "GRID OFF" else ViewfinderOverlay.GRIDS[overlay.grid].uppercase())
        }
        val size = chip("${exportSize}px") {
            exportSize = when (exportSize) { 2048 -> 3072; 3072 -> 4096; else -> 2048 }
            prefs.edit().putInt("size", exportSize).apply()
            it.text = "${exportSize}px"
        }

        stockButton = chip(stock.name) {
            showPresets(Lab.latest?.thumbnail ?: sampleScene(), stockIndex) { selectStock(it.index) }
        }
        exposureHolder = FrameLayout(this)
        zoomReading = chip("1.0×") { setZoomTo(1f) }
        thumbnail = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(Color.rgb(38, 36, 33))
            contentDescription = "Gallery"
            setOnClickListener { startActivity(android.content.Intent(context, GalleryActivity::class.java)) }
        }
        shutter = View(this).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(Ui.TEXT)
            }
            contentDescription = "Take photo"
            setOnClickListener { shoot() }
        }
        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            fun cell(view: View, side: Int) = addView(
                FrameLayout(context).apply { addView(view, FrameLayout.LayoutParams(side, side, Gravity.CENTER)) },
                LinearLayout.LayoutParams(0, dp(84), 1f),
            )
            cell(thumbnail, dp(52))
            cell(icon(R.drawable.ic_open, "Import a photo") { openEditor(null) }, dp(52))
            cell(shutter, dp(72))
            cell(icon(R.drawable.ic_flip, "Switch camera") { flip() }, dp(52))
        }

        // Less-used settings stay folded away until asked for.
        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(24).toFloat(); setColor(Color.argb(230, 23, 23, 23)) }
            addView(row(grid, size))
            addView(exposureHolder)
        }
        frame.addView(sheet, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
        val more = icon(R.drawable.ic_more, "Quick settings") {
            sheet.visibility = if (sheet.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            it.rotation = if (sheet.visibility == View.VISIBLE) 180f else 0f
        }
        val zooms = row(zoomReading, chip("2") { setZoomTo(2f) }).apply { gravity = Gravity.CENTER }
        val top = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
            addView(flashButton)
            addView(timer)
            addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
            addView(more)
        }
        val screen = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(top)
            addView(frame, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(zooms)
            addView(controls)
            addView(LinearLayout(context).apply { gravity = Gravity.CENTER; addView(stockButton) })
        }
        setContentInsideBars(screen)
    }

    private fun setZoomTo(value: Float) {
        zoom = value.coerceIn(1f, camera.maxZoom)
        camera.setZoom(zoom)
        zoomReading.text = String.format("%.1f×", zoom)
    }

    private fun announce(message: String) {
        toastPill.text = message
        toastPill.visibility = View.VISIBLE
        main.removeCallbacks(hidePill)
        main.postDelayed(hidePill, 1100)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachGestures(view: ViewfinderOverlay) {
        val pinch = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                zoom = (zoom * detector.scaleFactor).coerceIn(1f, camera.maxZoom)
                camera.setZoom(zoom)
                zoomReading.text = String.format("%.1fx", zoom)
                return true
            }
        })
        var downX = 0f
        var downY = 0f
        var pinched = false
        val showOriginal = Runnable { preview.setLook(null, 0f) }
        view.setOnTouchListener { v, event ->
            pinch.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                    pinched = false
                    main.postDelayed(showOriginal, 350) // hold to compare with the plain camera
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    pinched = true
                    main.removeCallbacks(showOriginal)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    main.removeCallbacks(showOriginal)
                    applyLook()
                    // A sideways swipe on the viewfinder turns the dial.
                    val dx = event.x - downX
                    if (event.actionMasked == MotionEvent.ACTION_UP && !pinched &&
                        abs(dx) > dp(60) && abs(dx) > 2 * abs(event.y - downY)) {
                        selectStock((stockIndex + if (dx < 0) 1 else -1).coerceIn(0, Film.stocks.size - 1))
                    }
                    val tap = event.actionMasked == MotionEvent.ACTION_UP && !pinched &&
                        event.eventTime - event.downTime < 350 &&
                        abs(event.x - downX) < dp(12) && abs(event.y - downY) < dp(12)
                    if (tap) {
                        camera.focusAt(event.x / v.width, event.y / v.height)
                        view.showFocus(event.x, event.y)
                    }
                }
            }
            true
        }
    }

    private fun selectStock(index: Int) {
        stockIndex = index
        prefs.edit().putString("stock", stock.id).apply()
        stockButton.text = stock.name
        announce(stock.name.uppercase())
        applyLook()
    }

    /** Builds the stock's viewfinder table once, then shows it. */
    private fun applyLook() {
        val wanted = stock
        val cached = lutCache[wanted.index]
        if (cached != null) {
            preview.setLook(cached, wanted.vignette)
            return
        }
        tables.execute {
            val table = Film.previewLut(wanted.index, Film.LUT_SIZE, wanted.autoWhiteBalance)
            main.post {
                lutCache[wanted.index] = table
                if (stockIndex == wanted.index) preview.setLook(table, wanted.vignette)
            }
        }
    }

    private fun hasPermission() = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun requestCamera() {
        if (askedPermission && !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
            // Permanently declined, so only the system settings can turn it on.
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        } else {
            askedPermission = true
            requestPermissions(arrayOf(Manifest.permission.CAMERA), 1)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, results: IntArray) {
        notice.visibility = if (hasPermission()) View.GONE else View.VISIBLE
        openCamera()
    }

    private fun openCamera() {
        val surface = texture ?: return
        if (resumed && hasPermission()) camera.open(front, surface)
    }

    private fun onCameraReady() {
        busy = false
        zoom = 1f
        zoomReading.text = "1.0x"
        flashButton.visibility = if (camera.hasFlash) View.VISIBLE else View.GONE
        camera.setFlash(flash)
        exposureHolder.removeAllViews()
        val range = camera.exposureRange
        val step = camera.exposureStep
        if (range != null && step > 0 && range.upper > range.lower) {
            exposureHolder.addView(
                slider("Exposure", range.lower * step, range.upper * step, 0f, step, { String.format("%+.1f", it) }) {
                    camera.setExposure((it / step).roundToInt())
                },
            )
        }
    }

    private fun cycleFlash() {
        flash = when (flash) { Flash.OFF -> Flash.AUTO; Flash.AUTO -> Flash.ON; Flash.ON -> Flash.OFF }
        flashButton.setIcon(when (flash) {
            Flash.OFF -> R.drawable.ic_flash_off
            Flash.AUTO -> R.drawable.ic_flash_auto
            Flash.ON -> R.drawable.ic_flash_on
        })
        flashButton.contentDescription = "Flash " + flash.name.lowercase()
        camera.setFlash(flash)
        announce("FLASH " + flash.name)
    }

    private fun flip() {
        if (busy) return
        front = !front
        openCamera()
    }

    private fun shoot() {
        if (!hasPermission()) return requestCamera()
        if (busy) return
        if (Lab.pending >= 3) return toast("Still developing. One moment.")
        busy = true
        countDown(timerSeconds)
    }

    private val tick = object : Runnable {
        var left = 0
        override fun run() {
            if (left > 0) {
                countdown.text = "$left"
                left--
                main.postDelayed(this, 1000)
                return
            }
            countdown.text = ""
            val chosen = stock
            camera.takePicture(deviceDegrees) { jpeg ->
                busy = false
                sound.play(MediaActionSound.SHUTTER_CLICK)
                overlay.blink()
                Lab.develop(this@CameraActivity, jpeg, chosen, exportSize)
            }
        }
    }

    private fun countDown(seconds: Int) {
        tick.left = seconds
        tick.run()
    }

    private fun showLab(error: String?) {
        error?.let(::toast)
        thumbnail.setImageBitmap(Lab.latest?.thumbnail)
        thumbnail.alpha = if (Lab.pending > 0) 0.4f else 1f
    }

    private fun openEditor(original: Uri?) {
        val intent = Intent(this, EditorActivity::class.java)
        val shot = Lab.latest
        intent.putExtra(EditorActivity.EXTRA_STOCK, stock.id) // imports start in the chosen stock
        if (original != null && shot != null) {
            intent.data = original
            intent.putExtra(EditorActivity.EXTRA_STOCK, shot.stock.id)
            intent.putExtra(EditorActivity.EXTRA_FROM_CAMERA, true)
        }
        startActivity(intent)
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (event.repeatCount == 0) shoot()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        preview.onResume()
        orientationListener.enable()
        Lab.onChange = ::showLab
        showLab(null)
        notice.visibility = if (hasPermission()) View.GONE else View.VISIBLE
        if (!hasPermission() && !askedPermission) requestCamera() else openCamera()
    }

    override fun onPause() {
        resumed = false
        main.removeCallbacks(tick)
        countdown.text = ""
        busy = false
        camera.close()
        texture = null // the GL surface is rebuilt on resume
        orientationListener.disable()
        preview.onPause()
        Lab.onChange = null
        super.onPause()
    }

    override fun onDestroy() {
        camera.release()
        tables.shutdown()
        sound.release()
        super.onDestroy()
    }
}

/** Fits its children into the largest 3:4 box, the shape of the photos. */
private class ThreeByFour(context: android.content.Context) : FrameLayout(context) {
    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val width = MeasureSpec.getSize(widthSpec)
        val height = MeasureSpec.getSize(heightSpec)
        val w = minOf(width, height * 3 / 4)
        val h = w * 4 / 3
        for (i in 0 until childCount) {
            getChildAt(i).measure(
                MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY),
            )
        }
        setMeasuredDimension(width, height)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            val x = (right - left - child.measuredWidth) / 2
            val y = (bottom - top - child.measuredHeight) / 2
            child.layout(x, y, x + child.measuredWidth, y + child.measuredHeight)
        }
    }
}

/** Grid lines, the focus ring and the shutter blink. */
class ViewfinderOverlay(context: android.content.Context) : View(context) {
    companion object {
        val GRIDS = listOf("Grid", "Thirds", "Golden", "Quarters", "Diagonal")
    }

    var grid = 0
        set(value) {
            field = value
            invalidate()
        }
    private var focus: Pair<Float, Float>? = null
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val hideFocus = Runnable {
        focus = null
        invalidate()
    }

    fun showFocus(x: Float, y: Float) {
        focus = x to y
        removeCallbacks(hideFocus)
        postDelayed(hideFocus, 1200)
        invalidate()
    }

    fun blink() {
        alpha = 1f
        setBackgroundColor(Color.BLACK)
        postDelayed({ setBackgroundColor(Color.TRANSPARENT) }, 90)
    }

    override fun onDraw(canvas: Canvas) {
        if (grid != 0) {
            line.color = Color.argb(110, 255, 255, 255)
            line.strokeWidth = context.dp(1).toFloat()
            val w = width.toFloat()
            val h = height.toFloat()
            val at = when (grid) {
                2 -> listOf(0.382f, 0.618f)
                3 -> listOf(0.25f, 0.5f, 0.75f)
                else -> listOf(1f / 3, 2f / 3)
            }
            if (grid == 4) {
                canvas.drawLine(0f, 0f, w, h, line)
                canvas.drawLine(w, 0f, 0f, h, line)
            } else {
                for (p in at) {
                    canvas.drawLine(w * p, 0f, w * p, h, line)
                    canvas.drawLine(0f, h * p, w, h * p, line)
                }
            }
        }
        focus?.let { (x, y) ->
            line.color = Ui.ACCENT
            line.strokeWidth = context.dp(2).toFloat()
            canvas.drawCircle(x, y, context.dp(30).toFloat(), line)
        }
    }
}

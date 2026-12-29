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
import android.os.Build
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
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.sobbify.filmforge.Ui.circle
import com.sobbify.filmforge.Ui.dp
import com.sobbify.filmforge.Ui.icon
import com.sobbify.filmforge.Ui.label
import com.sobbify.filmforge.Ui.mono
import com.sobbify.filmforge.Ui.sheet
import com.sobbify.filmforge.Ui.sheetRow
import com.sobbify.filmforge.Ui.serif
import com.sobbify.filmforge.Ui.weight
import com.sobbify.filmforge.Ui.pill
import com.sobbify.filmforge.Ui.ripple
import com.sobbify.filmforge.Ui.rise
import com.sobbify.filmforge.Ui.rounded
import com.sobbify.filmforge.Ui.springy
import com.sobbify.filmforge.Ui.setContentInsideBars
import com.sobbify.filmforge.Ui.slider
import com.sobbify.filmforge.framer.FramerController
import com.sobbify.filmforge.framer.FramerOverlay
import com.sobbify.filmforge.framer.FramerPanel
import com.sobbify.filmforge.framer.FramerSettings
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.roundToInt

/** The camera: live film preview, stock picker and shutter. */
class CameraActivity : Activity() {
    private val prefs by lazy { getSharedPreferences("camera", MODE_PRIVATE) }
    private val main = Handler(Looper.getMainLooper())
    private val tables = Executors.newSingleThreadExecutor()
    private val lutCache = HashMap<Int, ByteArray>() // used on the tables thread only
    @Volatile private var lookJob = 0
    private var style = Style()
    private lateinit var styleButton: ImageView
    private lateinit var styleCard: LinearLayout
    private val sound = MediaActionSound()
    private val framerSettings by lazy { FramerSettings(this) }
    private var framer: FramerController? = null
    private lateinit var framerPanel: FramerPanel
    private lateinit var framerTile: Ui.Tile
    private lateinit var focusTile: Ui.Tile
    private lateinit var focusPill: TextView
    private lateinit var importButton: ImageView
    private var focused = false
    private val focusClock = object : Runnable {
        override fun run() {
            showFocus()
            if (focused) main.postDelayed(this, 1000)
        }
    }

    private lateinit var camera: CameraController
    private lateinit var preview: LutPreviewView
    private lateinit var overlay: ViewfinderOverlay
    private lateinit var countdown: DotNumber
    private lateinit var notice: LinearLayout
    private lateinit var exposureHolder: FrameLayout
    private lateinit var quick: LinearLayout
    private lateinit var zooms: LinearLayout
    private lateinit var flashButton: ImageView
    private lateinit var timerButton: LinearLayout
    private lateinit var timerIcon: ImageView
    private lateinit var timerReading: TextView
    private lateinit var moreButton: ImageView
    private lateinit var flashTile: Ui.Tile
    private lateinit var timerTile: Ui.Tile
    private lateinit var gridTile: Ui.Tile
    private lateinit var sizeTile: Ui.Tile
    private lateinit var zoomOne: TextView
    private lateinit var zoomTwo: TextView
    private lateinit var stockStrip: HorizontalScrollView
    private val stockNames = ArrayList<TextView>()
    private lateinit var thumbnail: ImageView
    private lateinit var shutter: View
    private lateinit var toastPill: TextView
    private val hidePill = Runnable { toastPill.animate().alpha(0f).setDuration(160).start() }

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
    private var videoMode = false
    private var recording = false
    private var recordedSeconds = 0
    private var videoRate = 24
    private val fx = BooleanArray(5) // dust, scan lines, glitch, jitter, rough
    private lateinit var photoTiles: LinearLayout
    private lateinit var videoTiles: LinearLayout
    private lateinit var modePhoto: TextView
    private lateinit var modeVideo: TextView
    private lateinit var videoStatus: TextView
    private lateinit var recordTime: TextView
    private lateinit var shutterDot: View
    private val fxNames = listOf("Dust", "Scan lines", "Glitch", "Jitter", "Rough")
    private val look get() = VideoLook(
        if (fx[0]) 0.8f else 0f, if (fx[1]) 0.7f else 0f, if (fx[2]) 0.7f else 0f, if (fx[3]) 0.8f else 0f, videoRate, style, fx[4],
    )
    private val clock = object : Runnable {
        override fun run() {
            if (!recording) return
            recordTime.text = String.format("● %d:%02d", recordedSeconds / 60, recordedSeconds % 60)
            // Long clips take very long to develop, so recording stops by itself.
            if (recordedSeconds++ >= MAX_CLIP_SECONDS) stopRecording() else main.postDelayed(this, 1000)
        }
    }
    private var askedPermission = false

    private val stock get() = Film.choices[stockIndex]

    private val orientationListener by lazy {
        object : OrientationEventListener(this) {
            override fun onOrientationChanged(degrees: Int) {
                if (degrees == ORIENTATION_UNKNOWN) return
                deviceDegrees = ((degrees + 45) / 90 * 90) % 360
                framer?.degrees = deviceDegrees
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        stockIndex = Film.choices.indexOfFirst { it.id == prefs.getString("stock", "portra") }.coerceAtLeast(0)
        exportSize = prefs.getInt("size", 2048)
        videoRate = prefs.getInt("fps", 24)
        style = Style(prefs.getFloat("warmth", 0f), prefs.getFloat("tint", 0f), prefs.getFloat("colour", 0f))
        fx.indices.forEach { fx[it] = prefs.getBoolean("fx$it", it == 4) }
        camera = CameraController(this, ::onCameraReady) { message ->
            busy = false
            toast(message)
        }
        buildScreen()
        selectStock(stockIndex)
        setVideoMode(prefs.getBoolean("video", false))
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildScreen() {
        preview = LutPreviewView(this) { surface ->
            texture = surface
            openCamera()
        }
        overlay = ViewfinderOverlay(this)
        countdown = DotNumber(this)
        notice = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Ui.BACKGROUND)
            visibility = View.GONE
            addView(label("Allow camera access\nto shoot film.", 22f).apply {
                gravity = Gravity.CENTER
                typeface = serif()
            })
            addView(pill("Allow camera", Ui.PAPER, Ui.INK) { requestCamera() },
                LinearLayout.LayoutParams(WRAP_CONTENT, dp(48)).apply { topMargin = dp(24) })
        }
        val framerOverlay = FramerOverlay(this)
        val frame = ThreeByFour(this).apply {
            addView(preview)
            addView(framerOverlay)
            addView(this@CameraActivity.overlay)
            addView(countdown)
            addView(notice)
        }
        attachGestures(overlay)

        toastPill = label("", 13f, Color.BLACK).apply {
            background = rounded(Ui.PAPER, 8)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            alpha = 0f
        }
        frame.addView(toastPill, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(20) })

        fun zoomStep(text: String, value: Float) = label(text, 13f).apply {
            gravity = Gravity.CENTER
            contentDescription = "Zoom " + text
            setOnClickListener { setZoomTo(value) }
        }
        zoomOne = zoomStep("1×", 1f)
        zoomTwo = zoomStep("2", 2f)
        zooms = LinearLayout(this).apply {
            background = rounded(Color.argb(110, 0, 0, 0), 24)
            setPadding(dp(2), dp(2), dp(2), dp(2))
            addView(zoomOne, LinearLayout.LayoutParams(dp(48), dp(32)))
            addView(zoomTwo, LinearLayout.LayoutParams(dp(36), dp(32)))
        }
        frame.addView(zooms, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(14) })
        showZoom()

        // The colour pad and its button, beside the zoom.
        styleButton = icon(R.drawable.ic_tint, "Colour style") { toggleStyle() }.apply {
            background = ripple(circle(Color.argb(110, 0, 0, 0)))
            if (!style.neutral) imageTintList = android.content.res.ColorStateList.valueOf(Ui.ACCENT)
        }
        frame.addView(styleButton, FrameLayout.LayoutParams(dp(40), dp(40), Gravity.BOTTOM or Gravity.END).apply {
            setMargins(0, 0, dp(12), dp(12))
        })
        styleCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            isClickable = true
            background = rounded(Color.argb(225, 20, 20, 20), 28)
            setPadding(0, dp(4), 0, dp(8))
        }
        frame.addView(styleCard, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM).apply {
            setMargins(dp(6), 0, dp(6), dp(58))
        })

        framerPanel = FramerPanel(this, frame, framerOverlay, { framer }, ::applyFramer)
        focusPill = label("", 12f).apply {
            typeface = mono()
            background = rounded(Color.argb(210, 20, 20, 20), 14)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            visibility = View.GONE
        }
        frame.addView(focusPill, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
            setMargins(0, dp(14), dp(12), 0)
        })

        // The quick settings card, folded away until asked for.
        flashTile = Ui.Tile(this, R.drawable.ic_flash_off, "Flash").apply { setOnClickListener { cycleFlash() } }
        timerTile = Ui.Tile(this, R.drawable.ic_timer, "Timer").apply { setOnClickListener { cycleTimer() } }
        gridTile = Ui.Tile(this, R.drawable.ic_grid, "Grid").apply { setOnClickListener { cycleGrid() } }
        sizeTile = Ui.Tile(this, R.drawable.ic_ratio, "${exportSize}px").apply {
            setOnClickListener {
                exportSize = when (exportSize) { 2048 -> 3072; 3072 -> 4096; else -> 2048 }
                prefs.edit().putInt("size", exportSize).apply()
                sizeTile.set(name = "${exportSize}px")
                announce("Long side ${exportSize} px")
            }
        }
        exposureHolder = FrameLayout(this)
        val tiles = LinearLayout(this).apply {
            showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
            setDividerDrawable(android.graphics.drawable.GradientDrawable().apply { setColor(Ui.LINE); setSize(dp(1), dp(1)) })
            for (tile in listOf(flashTile, timerTile, gridTile, sizeTile)) {
                tile.minimumWidth = 0
                addView(tile, LinearLayout.LayoutParams(0, dp(92), 1f))
            }
        }
        framerTile = Ui.Tile(this, R.drawable.ic_tune, "AI Framer").apply {
            setOnClickListener {
                if (Focus.active(context)) return@setOnClickListener announce("Off while you focus")
                framerSettings.enabled = !framerSettings.enabled
                applyFramer()
                announce(if (framerSettings.enabled) "AI Framer on" else "AI Framer off")
                if (framerSettings.enabled) toggleQuick()
            }
        }
        focusTile = Ui.Tile(this, R.drawable.ic_timer, "No distractions").apply { setOnClickListener { askFocus() } }
        val extras = LinearLayout(this).apply {
            addView(framerTile, LinearLayout.LayoutParams(0, dp(84), 1f))
            addView(focusTile, LinearLayout.LayoutParams(0, dp(84), 1f))
        }
        photoTiles = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(tiles)
            addView(extras)
        }
        fun tileRow() = LinearLayout(this).apply {
            showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
            setDividerDrawable(android.graphics.drawable.GradientDrawable().apply { setColor(Ui.LINE); setSize(dp(1), dp(1)) })
        }
        val fxIcons = listOf(R.drawable.ic_grain, R.drawable.ic_tune, R.drawable.ic_stack, R.drawable.ic_film, R.drawable.ic_film)
        val effects = tileRow()
        fxNames.forEachIndexed { i, name ->
            effects.addView(Ui.Tile(this, fxIcons[i], name).apply {
                minimumWidth = 0
                set(on = fx[i])
                setOnClickListener {
                    fx[i] = !fx[i]
                    prefs.edit().putBoolean("fx$i", fx[i]).apply()
                    set(on = fx[i])
                    announce(name + if (fx[i]) " on" else " off")
                }
            }, LinearLayout.LayoutParams(0, dp(84), 1f))
        }
        videoTiles = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(effects)
            addView(pill("$videoRate frames a second", Color.TRANSPARENT) {
                videoRate = when (videoRate) { 16 -> 18; 18 -> 24; 24 -> 30; else -> 16 }
                prefs.edit().putInt("fps", videoRate).apply()
                it.text = "$videoRate frames a second"
            })
        }
        quick = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            isClickable = true // taps here must not reach the viewfinder
            background = rounded(Color.argb(225, 20, 20, 20), 28)
            setPadding(0, 0, 0, dp(8))
            addView(photoTiles)
            addView(videoTiles)
            addView(exposureHolder)
        }
        frame.addView(quick, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM).apply {
            setMargins(dp(6), 0, dp(6), dp(6))
        })

        flashButton = icon(R.drawable.ic_flash_off, "Flash off") { cycleFlash() }
        timerIcon = ImageView(this).apply { setImageResource(R.drawable.ic_timer) }
        timerReading = label("", 14f).apply {
            setPadding(dp(6), 0, 0, 0)
            visibility = View.GONE
        }
        timerButton = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            setPadding(dp(12), 0, dp(12), 0)
            background = ripple(null)
            contentDescription = "Timer off"
            setOnClickListener { cycleTimer() }
            addView(timerIcon)
            addView(timerReading)
        }
        moreButton = icon(R.drawable.ic_down, "Quick settings") { toggleQuick() }
        val top = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, dp(12), 0)
            addView(flashButton)
            addView(timerButton)
            addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
            addView(moreButton)
        }
        fun modeName(text: String, video: Boolean) = label(text, 14f).apply {
            gravity = Gravity.CENTER
            setOnClickListener { if (!recording && !busy) setVideoMode(video) }
        }
        modePhoto = modeName("Photo", false)
        modeVideo = modeName("Video", true)
        val modes = LinearLayout(this).apply {
            background = rounded(Ui.SURFACE, 20)
            setPadding(dp(3), dp(3), dp(3), dp(3))
            addView(modePhoto, LinearLayout.LayoutParams(dp(64), dp(34)))
            addView(modeVideo, LinearLayout.LayoutParams(dp(64), dp(34)))
        }
        recordTime = label("", 13f).apply {
            typeface = mono()
            background = rounded(Ui.ACCENT, 8)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            visibility = View.GONE
        }
        frame.addView(recordTime, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(64) })
        videoStatus = label("", 13f).apply {
            background = rounded(Color.argb(210, 20, 20, 20), 16)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            visibility = View.GONE
            setOnClickListener {
                sheet("Stop developing?") { dialog ->
                    addView(context.sheetRow("Stop. The original clip is kept.") {
                        VideoLab.cancelAll()
                        dialog.dismiss()
                    })
                    addView(context.sheetRow("Keep going") { dialog.dismiss() })
                }
            }
        }
        frame.addView(videoStatus, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(108) })

        // Film stocks sit where a camera keeps its modes.
        val names = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        Film.choices.forEachIndexed { i, film ->
            val name = label(film.name, 15f).apply {
                gravity = Gravity.CENTER
                setPadding(dp(13), 0, dp(13), 0)
                contentDescription = film.name
                setOnClickListener { selectStock(i) }
            }
            stockNames.add(name)
            names.addView(name, LinearLayout.LayoutParams(WRAP_CONTENT, dp(48)))
        }
        stockStrip = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            isHorizontalFadingEdgeEnabled = true
            setFadingEdgeLength(dp(56))
            clipToPadding = false
            addView(names)
            // Side padding of half the width lets the first and last names reach the middle.
            addOnLayoutChangeListener { v, left, _, right, _, oldLeft, _, oldRight, _ ->
                if (right - left != oldRight - oldLeft) v.post {
                    names.setPadding((right - left) / 2, 0, (right - left) / 2, 0)
                    names.post { centreStock(false) }
                }
            }
        }

        thumbnail = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = circle(Ui.RAISED)
            clipToOutline = true
            contentDescription = "Gallery"
            setOnClickListener {
                if (recording) return@setOnClickListener
                if (Focus.active(context)) toast(locked()) else startActivity(Intent(context, GalleryActivity::class.java))
            }
            springy()
        }
        val import = icon(R.drawable.ic_open, "Import") {
            if (recording) return@icon
            if (Focus.active(this)) return@icon toast(locked())
            if (videoMode) pickVideo() else openEditor(null)
        }
        importButton = import
        val flip = icon(R.drawable.ic_flip, "Switch camera") {
            if (!recording) {
                it.animate().rotationBy(180f).setDuration(220).start()
                flip()
            }
        }.apply { background = ripple(circle(Ui.RAISED)) }
        shutterDot = View(this)
        shutter = FrameLayout(this).apply {
            background = circle(Ui.PAPER)
            contentDescription = "Take photo"
            setOnClickListener { shoot() }
            springy()
            addView(shutterDot, FrameLayout.LayoutParams(dp(64), dp(64), Gravity.CENTER))
        }
        val controls = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), 0, dp(16), 0)
            fun cell(view: View?, side: Int, weight: Float = 1f) = addView(
                FrameLayout(context).apply { view?.let { addView(it, FrameLayout.LayoutParams(side, side, Gravity.CENTER)) } },
                LinearLayout.LayoutParams(0, dp(96), weight),
            )
            cell(thumbnail, dp(54))
            cell(import, dp(48))
            cell(shutter, dp(80), 1.6f)
            cell(null, 0, 0.4f)
            cell(flip, dp(54), 1.6f)
        }
        val handle = icon(R.drawable.ic_up, "All films") {
            if (!recording) showPresets(Lab.latest?.thumbnail ?: sampleScene(), stockIndex, { openEditor(null) }) { selectStock(Film.choices.indexOf(it)) }
        }.apply { background = ripple(rounded(Color.BLACK, 12, Ui.RAISED)) }

        val screen = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(FrameLayout(context).apply {
                addView(top, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                addView(modes, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
            }, LinearLayout.LayoutParams(MATCH_PARENT, dp(56)))
            addView(FrameLayout(context).apply {
                addView(frame, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER))
            }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(stockStrip, LinearLayout.LayoutParams(MATCH_PARENT, dp(48)))
            addView(controls)
            addView(handle, LinearLayout.LayoutParams(dp(92), dp(40)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(8)
            })
        }
        setContentInsideBars(screen)
    }

    private fun setVideoMode(wanted: Boolean) {
        // Videos are not held back, so No distractions is photos only.
        val video = wanted && !Focus.active(this)
        if (wanted && !video) toast("Photos only while you focus")
        videoMode = video
        prefs.edit().putBoolean("video", video).apply()
        modePhoto.background = if (video) null else rounded(Ui.RAISED, 17)
        modeVideo.background = if (video) rounded(Ui.RAISED, 17) else null
        photoTiles.visibility = if (video) View.GONE else View.VISIBLE
        videoTiles.visibility = if (video) View.VISIBLE else View.GONE
        timerButton.visibility = if (video) View.INVISIBLE else View.VISIBLE
        showShutter()
        applyFramer()
        if (video && resumed) askForVideo()
    }

    /** Runs the assistant only when it is wanted: on, taking photos and not focusing. */
    private fun applyFramer() {
        val wanted = framerSettings.enabled && !videoMode && !Focus.active(this) && resumed
        if (wanted && framer == null) framer = FramerController(this, framerSettings) { framerPanel.show(it) }
        val running = framer
        if (wanted && running != null) {
            running.zoom = zoom
            running.maxZoom = camera.maxZoom
            running.onZoom = ::autoZoom
            running.onFixed = framerPanel::praise
            running.degrees = deviceDegrees
            running.start()
            camera.setAnalyzer(running::offer)
        } else {
            zoomRamp?.cancel()
            camera.setAnalyzer(null)
            running?.stop()
        }
        framerTile.set(on = framerSettings.enabled && !Focus.active(this))
        framerPanel.hide(!wanted || quick.visibility == View.VISIBLE || styleCard.visibility == View.VISIBLE)
    }

    private fun locked(): String {
        val minutes = (Focus.remaining(this) + 59_999) / 60_000
        return "No distractions: pictures open in $minutes min"
    }

    private fun askFocus() {
        if (Focus.active(this)) return toast(locked())
        if (recording || Lab.pending > 0) return toast("Wait for the current shot to finish")
        sheet("No distractions for 1 hour?") { dialog ->
            addView(label("You can't open pictures here. New shots are held privately and appear in your gallery afterwards. It can't be ended early, and uninstalling or clearing app data deletes held shots.", 14f, Ui.MUTED).apply {
                setPadding(dp(24), 0, dp(24), dp(12))
            })
            addView(context.sheetRow("Start") {
                dialog.dismiss()
                Focus.start(context)
                setVideoMode(false)
                toggleQuick()
                focusClock.run()
            })
            addView(context.sheetRow("Not now") { dialog.dismiss() })
        }
    }

    private fun showFocus() {
        val left = Focus.remaining(this)
        val was = focused
        focused = left > 0
        focusPill.visibility = if (focused) View.VISIBLE else View.GONE
        if (focused) focusPill.text = String.format("focus %d:%02d", left / 60_000, left / 1000 % 60)
        focusTile.set(on = focused)
        thumbnail.visibility = if (focused) View.INVISIBLE else View.VISIBLE
        importButton.alpha = if (focused) 0.3f else 1f
        if (was != focused) applyFramer()
        if (was && !focused) Focus.release(this) { main.post { showLatest() } }
    }

    /** Sound and progress notifications, asked for once. Video works without either. */
    private fun askForVideo() {
        if (prefs.getBoolean("askedVideo", false)) return
        val wanted = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) wanted.add(Manifest.permission.POST_NOTIFICATIONS)
        val missing = wanted.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        prefs.edit().putBoolean("askedVideo", true).apply()
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 2)
    }

    /** White for photos, a red dot for video, a red square while recording. */
    private fun showShutter() {
        shutterDot.background = when {
            !videoMode -> null
            recording -> rounded(Ui.ACCENT, 8)
            else -> circle(Ui.ACCENT)
        }
        val side = if (recording) dp(32) else dp(64)
        shutterDot.layoutParams = FrameLayout.LayoutParams(side, side, Gravity.CENTER)
        shutter.contentDescription = when {
            !videoMode -> "Take photo"
            recording -> "Stop recording"
            else -> "Record video"
        }
    }

    private fun startRecording() {
        busy = true
        if (quick.visibility == View.VISIBLE) toggleQuick()
        val audio = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        camera.startRecording(deviceDegrees, audio) { began ->
            busy = false
            if (!began) return@startRecording toast("This phone could not start recording")
            recording = true
            recordedSeconds = 0
            stockStrip.visibility = View.INVISIBLE
            recordTime.visibility = View.VISIBLE
            showShutter()
            clock.run()
        }
    }

    private fun endRecordingLook() {
        recording = false
        main.removeCallbacks(clock)
        stockStrip.visibility = View.VISIBLE
        recordTime.visibility = View.GONE
        showShutter()
    }

    private fun stopRecording() {
        if (!recording) return
        endRecordingLook()
        busy = true
        val chosen = stock
        val wanted = look
        camera.stopRecording { file ->
            busy = false
            if (file == null) toast("Nothing was recorded") else keepClip(file, chosen, wanted)
        }
    }

    /** Puts the untouched clip in the phone's videos first, so it survives whatever happens next. */
    private fun keepClip(file: java.io.File, chosen: Stock, wanted: VideoLook) {
        val app = applicationContext
        // Original keeps the clip as the camera recorded it, so there is nothing to develop.
        val untouched = chosen.index < 0 && wanted.style.neutral
        Thread {
            val saved = runCatching {
                VideoFrames.publish(app, file, "filmforge_${Photos.stamp()}_${if (untouched) chosen.id else "original"}.mp4",
                    if (untouched) "FilmForge" else "FilmForge/Originals")
            }.getOrNull()
            main.post {
                if (saved == null) {
                    Toast.makeText(app, "Could not save the clip. Is the storage full?", Toast.LENGTH_LONG).show()
                } else {
                    file.delete()
                    if (untouched) showLatest() else VideoLab.develop(app, saved, chosen, wanted)
                }
            }
        }.start()
    }

    private fun pickVideo() {
        startActivityForResult(
            Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("video/*"), PICK_VIDEO,
        )
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val uri = data?.data
        if (requestCode == PICK_VIDEO && resultCode == RESULT_OK && uri != null) {
            if (stock.index < 0 && style.neutral) toast("Pick a film or a colour style first")
            else VideoLab.develop(this, uri, stock, look)
        }
    }

    private fun showVideoLab() {
        val status = VideoLab.status
        videoStatus.text = status
        videoStatus.visibility = if (status == null) View.GONE else View.VISIBLE
        if (status == null) showLatest()
    }

    private fun toggleQuick() {
        val open = quick.visibility != View.VISIBLE
        if (open) styleCard.visibility = View.GONE
        styleButton.visibility = if (open) View.GONE else View.VISIBLE
        quick.visibility = if (open) View.VISIBLE else View.GONE
        zooms.visibility = if (open) View.GONE else View.VISIBLE
        moreButton.setImageResource(if (open) R.drawable.ic_up else R.drawable.ic_down)
        if (open) quick.rise()
        applyFramer()
    }

    private fun cycleTimer() {
        timerSeconds = when (timerSeconds) { 0 -> 3; 3 -> 10; else -> 0 }
        val on = timerSeconds != 0
        timerReading.text = if (on) "${timerSeconds}s" else ""
        timerReading.visibility = if (on) View.VISIBLE else View.GONE
        timerButton.contentDescription = if (on) "Timer ${timerSeconds} seconds" else "Timer off"
        timerTile.set(name = if (on) "${timerSeconds}s" else "Timer", on = on)
        announce(if (on) "Timer ${timerSeconds}s" else "Timer off")
    }

    private fun cycleGrid() {
        overlay.grid = (overlay.grid + 1) % ViewfinderOverlay.GRIDS.size
        val on = overlay.grid != 0
        val name = if (on) ViewfinderOverlay.GRIDS[overlay.grid] else "Grid"
        gridTile.set(name = name, on = on)
        announce(if (on) name else "Grid off")
    }

    private fun setZoomTo(value: Float) {
        zoomRamp?.cancel()
        zoom = value.coerceIn(1f, camera.maxZoom)
        camera.setZoom(zoom)
        showZoom()
        framer?.zoom = zoom
        framer?.holdZoom()
    }

    private var zoomRamp: android.animation.ValueAnimator? = null

    /** Glides to the zoom the framer asked for. */
    private fun autoZoom(target: Float) {
        if (busy || recording || videoMode) return
        val from = zoom
        val to = target.coerceIn(1f, camera.maxZoom)
        zoomRamp?.cancel()
        zoomRamp = android.animation.ValueAnimator.ofFloat(from, to).apply {
            duration = 450
            addUpdateListener {
                val next = it.animatedValue as Float
                val ratio = next / zoom
                zoom = next
                camera.setZoom(next)
                showZoom()
                framer?.zoom = next
                framer?.zoomed(ratio)
            }
            start()
        }
    }

    /** The ringed half of the zoom pill shows the exact zoom. */
    private fun showZoom() {
        val far = zoom >= 2f
        for ((view, on) in listOf(zoomOne to !far, zoomTwo to far)) {
            view.background = if (on) rounded(Color.TRANSPARENT, 16, Ui.TEXT) else null
        }
        zoomOne.text = if (far || zoom == 1f) "1×" else String.format("%.1f×", zoom)
        zoomTwo.text = if (!far) "2" else if (zoom == 2f) "2×" else String.format("%.1f×", zoom)
    }

    private fun announce(message: String) {
        toastPill.text = message
        toastPill.animate().alpha(1f).setDuration(80).start()
        main.removeCallbacks(hidePill)
        main.postDelayed(hidePill, 1100)
    }

    private fun centreStock(smooth: Boolean) {
        val name = stockNames.getOrNull(stockIndex) ?: return
        val x = name.left + name.width / 2 - stockStrip.width / 2
        if (smooth) stockStrip.smoothScrollTo(x, 0) else stockStrip.scrollTo(x, 0)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachGestures(view: ViewfinderOverlay) {
        val pinch = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                zoomRamp?.cancel()
                zoom = (zoom * detector.scaleFactor).coerceIn(1f, camera.maxZoom)
                camera.setZoom(zoom)
                showZoom()
                framer?.zoom = zoom
                framer?.holdZoom()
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
                        selectStock((stockIndex + if (dx < 0) 1 else -1).coerceIn(0, Film.choices.size - 1))
                    }
                    val tap = event.actionMasked == MotionEvent.ACTION_UP && !pinched &&
                        event.eventTime - event.downTime < 350 &&
                        abs(event.x - downX) < dp(12) && abs(event.y - downY) < dp(12)
                    if (tap) {
                        camera.focusAt(event.x / v.width, event.y / v.height)
                        framer?.choose(event.x / v.width, event.y / v.height)
                        view.showFocus(event.x, event.y)
                    }
                }
            }
            true
        }
    }

    private fun selectStock(index: Int) {
        if (recording) return // the clip keeps the stock it started with
        stockIndex = index
        prefs.edit().putString("stock", stock.id).apply()
        stockNames.forEachIndexed { i, name ->
            name.setTextColor(if (i == index) Ui.ACCENT else Ui.MUTED)
            name.weight(if (i == index) 700 else 500)
        }
        centreStock(true)
        announce(stock.name)
        applyLook()
    }

    /** Builds the stock's viewfinder table once, lays the style over it and shows it. */
    private fun applyLook() {
        val wanted = stock
        val chosen = style
        val job = ++lookJob
        if (wanted.index < 0 && chosen.neutral) return preview.setLook(null, 0f)
        if (tables.isShutdown) return
        tables.execute {
            if (job != lookJob) return@execute // a newer look is already waiting
            val base = lutCache.getOrPut(wanted.index) {
                if (wanted.index < 0) Style.identity()
                else Film.viewfinderLut(wanted.index, Film.LUT_SIZE, wanted.autoWhiteBalance)
            }
            val table = chosen.apply(base, wanted)
            main.post { if (job == lookJob) preview.setLook(table, wanted.vignette) }
        }
    }

    private fun changeStyle(next: Style) {
        style = next
        prefs.edit().putFloat("warmth", next.warmth).putFloat("tint", next.tint).putFloat("colour", next.colour).apply()
        styleButton.imageTintList = android.content.res.ColorStateList.valueOf(if (next.neutral) Ui.TEXT else Ui.ACCENT)
        applyLook()
    }

    private fun fillStyleCard() {
        styleCard.removeAllViews()
        fun percent(v: Float) = String.format("%+d", (v * 100).toInt())
        val reading = label("", 12f, Ui.MUTED).apply { typeface = mono() }
        fun show() {
            reading.text = "warm ${percent(style.warmth)}   tint ${percent(style.tint)}"
        }
        show()
        styleCard.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), 0, dp(8), 0)
            addView(reading, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(pill("Reset", Color.TRANSPARENT) {
                changeStyle(Style())
                fillStyleCard()
            })
        })
        styleCard.addView(StylePad(this, style.warmth, style.tint) { warmth, tint ->
            changeStyle(style.copy(warmth = warmth, tint = tint))
            show()
        }, LinearLayout.LayoutParams(dp(188), dp(188)).apply { gravity = Gravity.CENTER_HORIZONTAL })
        styleCard.addView(slider("Colour", -1f, 1f, style.colour, 0.05f, ::percent) {
            changeStyle(style.copy(colour = it))
        })
    }

    private fun toggleStyle() {
        val open = styleCard.visibility != View.VISIBLE
        if (open && quick.visibility == View.VISIBLE) toggleQuick()
        if (open) fillStyleCard()
        styleCard.visibility = if (open) View.VISIBLE else View.GONE
        zooms.visibility = if (open) View.GONE else View.VISIBLE
        if (open) styleCard.rise()
        applyFramer()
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
        if (requestCode != 1) return
        notice.visibility = if (hasPermission()) View.GONE else View.VISIBLE
        openCamera()
    }

    private fun openCamera() {
        val surface = texture ?: return
        if (resumed && hasPermission()) camera.open(front, surface)
    }

    private fun onCameraReady() {
        busy = false
        zoomRamp?.cancel()
        zoom = 1f
        framer?.zoom = zoom
        framer?.maxZoom = camera.maxZoom
        showZoom()
        flashButton.visibility = if (camera.hasFlash) View.VISIBLE else View.GONE
        flashTile.alpha = if (camera.hasFlash) 1f else 0.3f
        flashTile.isEnabled = camera.hasFlash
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
        val picture = when (flash) {
            Flash.OFF -> R.drawable.ic_flash_off
            Flash.AUTO -> R.drawable.ic_flash_auto
            Flash.ON -> R.drawable.ic_flash_on
        }
        flashButton.setImageResource(picture)
        flashTile.set(res = picture, on = flash != Flash.OFF)
        flashButton.contentDescription = "Flash " + flash.name.lowercase()
        camera.setFlash(flash)
        announce("Flash " + flash.name.lowercase())
    }

    private fun flip() {
        if (busy) return
        front = !front
        framer?.reset()
        openCamera()
    }

    private fun shoot() {
        if (!hasPermission()) return requestCamera()
        if (recording) return stopRecording()
        if (busy) return
        if (videoMode) return startRecording()
        if (Lab.pending >= 3) return toast("Still developing. One moment.")
        busy = true
        countDown(timerSeconds)
    }

    private val tick = object : Runnable {
        var left = 0
        override fun run() {
            if (left > 0) {
                countdown.value = left
                left--
                main.postDelayed(this, 1000)
                return
            }
            countdown.value = 0
            val chosen = stock
            zoomRamp?.cancel()
            val reframe = framer?.reframe(front)
            val critique = if (framerSettings.enabled) framer?.review(front) else null
            camera.takePicture(deviceDegrees) { jpeg ->
                busy = false
                sound.play(MediaActionSound.SHUTTER_CLICK)
                overlay.blink()
                framerPanel.review(critique?.takeIf { framerSettings.reviews || it.second != null })
                Lab.develop(this@CameraActivity, jpeg, chosen, exportSize, style, reframe)
                if (Focus.active(this@CameraActivity)) announce("Held until focus ends")
            }
        }
    }

    private fun countDown(seconds: Int) {
        tick.left = seconds
        tick.run()
    }

    /** The newest picture on the phone, so the gallery button is right after a restart or a delete. */
    private fun showLatest() {
        if (tables.isShutdown) return
        tables.execute {
            val picture = Photos.newest(this)
            main.post { thumbnail.setImageBitmap(picture) }
        }
    }

    private fun showLab(error: String?) {
        error?.let(::toast)
        showLatest()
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
        VideoLab.onChange = ::showVideoLab
        if (videoMode && hasPermission()) askForVideo()
        showVideoLab()
        showLab(null)
        focused = false
        focusClock.run()
        Focus.release(this) { main.post { showLatest() } }
        if (Focus.active(this) && videoMode) setVideoMode(false)
        applyFramer()
        notice.visibility = if (hasPermission()) View.GONE else View.VISIBLE
        if (!hasPermission() && !askedPermission) requestCamera() else openCamera()
    }

    override fun onPause() {
        // Leaving while recording keeps the clip and develops it.
        if (recording) {
            endRecordingLook()
            camera.stopRecordingNow()?.let { keepClip(it, stock, look) }
        }
        VideoLab.onChange = null
        resumed = false
        main.removeCallbacks(focusClock)
        framer?.stop()
        camera.setAnalyzer(null)
        main.removeCallbacks(tick)
        countdown.value = 0
        busy = false
        camera.close()
        texture = null // the GL surface is rebuilt on resume
        orientationListener.disable()
        preview.onPause()
        Lab.onChange = null
        super.onPause()
    }

    override fun onDestroy() {
        framer?.release()
        camera.release()
        tables.shutdown()
        sound.release()
        super.onDestroy()
    }
}

/** The largest 3:4 box, the shape of the photos. Children are placed inside it as in any frame. */
private class ThreeByFour(context: android.content.Context) : FrameLayout(context) {
    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val w = minOf(MeasureSpec.getSize(widthSpec), MeasureSpec.getSize(heightSpec) * 3 / 4)
        super.onMeasure(
            MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(w * 4 / 3, MeasureSpec.EXACTLY),
        )
    }
}

private const val PICK_VIDEO = 2
private const val MAX_CLIP_SECONDS = 60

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
            line.color = Color.argb(80, 255, 255, 255)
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
            line.color = Color.WHITE
            line.strokeWidth = context.dp(1).toFloat()
            canvas.drawCircle(x, y, context.dp(30).toFloat(), line)
            line.color = Ui.ACCENT
            line.strokeWidth = context.dp(4).toFloat()
            canvas.drawPoint(x, y, line)
        }
    }
}

/** The self-timer, counted down in dots. */
private class DotNumber(context: android.content.Context) : View(context) {
    /** Zero shows nothing. */
    var value = 0
        set(v) {
            field = v
            contentDescription = if (v > 0) "$v" else null
            invalidate()
        }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        setShadowLayer(12f, 0f, 0f, Color.argb(120, 0, 0, 0))
    }

    override fun onDraw(canvas: Canvas) {
        if (value <= 0) return
        val digits = value.toString().map { GLYPHS[it - '0'] }
        val gap = context.dp(14).toFloat()
        val columns = digits.size * 6 - 1
        var x = (width - (columns - 1) * gap) / 2
        val y = height / 2f - 3 * gap
        for (rows in digits) {
            for (row in 0 until 7) for (column in 0 until 5) {
                if (rows[row] and (16 shr column) != 0) {
                    canvas.drawCircle(x + column * gap, y + row * gap, gap * 0.38f, paint)
                }
            }
            x += 6 * gap
        }
    }

    private companion object {
        /** 5 x 7 digits, one bit per dot. */
        val GLYPHS = arrayOf(
            intArrayOf(14, 17, 19, 21, 25, 17, 14), intArrayOf(4, 12, 4, 4, 4, 4, 14),
            intArrayOf(14, 17, 1, 2, 4, 8, 31), intArrayOf(30, 1, 1, 14, 1, 1, 30),
            intArrayOf(2, 6, 10, 18, 31, 2, 2), intArrayOf(31, 16, 30, 1, 1, 17, 14),
            intArrayOf(6, 8, 16, 30, 17, 17, 14), intArrayOf(31, 1, 2, 4, 8, 8, 8),
            intArrayOf(14, 17, 17, 14, 17, 17, 14), intArrayOf(14, 17, 17, 15, 1, 2, 12),
        )
    }
}

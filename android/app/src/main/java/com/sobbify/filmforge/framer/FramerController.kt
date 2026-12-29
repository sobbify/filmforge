package com.sobbify.filmforge.framer

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.Image
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.roundToInt

/** What the viewfinder should show. Boxes are in upright picture fractions. */
data class FramerState(
    val degrees: Int = 0,
    val subject: Subject? = null,
    val others: List<Subject> = emptyList(),
    val tip: Tip? = null,
    val crop: Box? = null,
    /** True once the photographer has taken the suggested frame. */
    val locked: Boolean = false,
    val straighten: Float = 0f,
    val note: String? = null,
    val score: Int? = null,
    /** How far the phone is rolled right now, when auto level will correct it. */
    val tilt: Float = 0f,
    val guidance: Guidance? = null,
    val lines: List<Line> = emptyList(),
)

/** A frame the photographer accepted, applied to a copy of the next photo. */
data class Reframe(val crop: Box, val straighten: Float)

/**
 * Feeds camera frames to the model on its own thread, at whatever rate the phone keeps up with,
 * and turns the results into advice.
 */
class FramerController(context: Context, val settings: FramerSettings, private val show: (FramerState) -> Unit) :
    SensorEventListener {

    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val busy = AtomicBoolean(false)
    /** The slow model has its own thread, so it never holds up finding people. */
    private val slow = Executors.newSingleThreadExecutor()
    private val slowBusy = AtomicBoolean(false)
    private val sensors = app.getSystemService(SensorManager::class.java)
    private val power = app.getSystemService(PowerManager::class.java)

    @Volatile private var running = false
    @Volatile private var nextAt = 0L
    @Volatile private var epoch = 0

    /** Phone rotation from portrait, set by the camera screen. */
    @Volatile var degrees = 0

    // Worker thread only.
    private var vision: VisionModel? = null
    private var tried = false
    private val tracker = Tracker()
    private var pixels = IntArray(0)
    @Volatile private var saliency: Saliency? = null
    private var saliencyAt = 0L
    private var seen: List<Subject> = emptyList()

    // Main thread only.
    private val coach = Coach().also { settings.load(it.progress) }
    private var state = FramerState()
    private var suggestion: Box? = null
    private var suggestedAt = 0L
    private var refusedUntil = 0L
    private var lock: Box? = null
    private var lockSubject: Box? = null
    private var lockRoll = 0f
    private var lastScene: Scene? = null
    private val guide = Guide()
    private var heldLines: List<Line> = emptyList()
    private var lineMisses = 0
    private var turnedAt = 0L
    /** Total picture shift the gyroscope has seen, in view fractions. */
    private var shiftX = 0f
    private var shiftY = 0f
    @Volatile private var frontCamera = false
    private var frameAspect = 0.75f
    private var zoomVotes = 0
    private var zoomAfter = 0L
    /** The zoom the photographer chose, to go back to when the subject leaves. */
    private var ownZoom = 1f
    private var lostSince = 0L

    /** Current and largest zoom, kept up to date by the camera screen. */
    var zoom = 1f
    var maxZoom = 1f
    /** Asked to move the lens. */
    var onZoom: ((Float) -> Unit)? = null
    /** The photographer has just put right the tip that was showing. */
    var onFixed: (() -> Unit)? = null

    /** Level of the phone, from the gravity sensor. */
    private var gravity = floatArrayOf(0f, 9.8f, 0f)

    val model get() = if (tried && vision == null) "Model unavailable. Level only." else null

    fun progress() = coach.progress

    fun start() {
        if (running) return
        running = true
        ownZoom = zoom
        lostSince = 0
        coach.focus = settings.practice
        Topic.values().forEach { if (settings.muted(it)) coach.muted.add(it) else coach.muted.remove(it) }
        (sensors.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER))
            ?.let { sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
        sensors.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
            ?.let { sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
    }

    fun stop() {
        if (!running) return
        running = false
        sensors.unregisterListener(this)
        settings.save(coach.progress)
        reset()
    }

    /** The view changed: zoom, camera or shape. Old advice no longer applies. */
    fun reset() {
        epoch++
        coach.reset()
        suggestion = null
        lock = null
        lockSubject = null
        lastScene = null
        zoomVotes = 0
        guide.reset()
        heldLines = emptyList()
        state = FramerState(degrees)
        worker.execute {
            tracker.reset()
            seen = emptyList()
            saliency = null
            saliencyAt = 0
        }
        show(state)
    }

    /** The photographer set the zoom by hand: leave it alone for a while. */
    fun holdZoom() {
        zoomAfter = SystemClock.elapsedRealtime() + 12_000
        ownZoom = zoom
        lostSince = 0
        reset()
    }

    /** The lens moved on our request. Keeps the subject, drops everything measured before. */
    fun zoomed(ratio: Float) {
        epoch++
        lastScene = null
        suggestion = null
        guide.rescale(ratio)
        coach.reset()
        state = FramerState(degrees)
        worker.execute {
            tracker.rescale(ratio)
            seen = emptyList()
            saliency = null
            saliencyAt = 0
        }
        nextAt = SystemClock.elapsedRealtime() + 350
        show(state)
    }

    /** One look without lines does not blink them off. */
    private fun steady(found: List<Line>): List<Line> {
        if (found.isNotEmpty()) {
            heldLines = found
            lineMisses = 0
        } else if (++lineMisses > 2) heldLines = emptyList()
        return heldLines
    }

    /** Level the saved copy by this much, or 0. Read at the moment of the shot. */
    private fun autoTilt(front: Boolean): Float {
        if (!settings.autoLevel) return 0f
        val level = roll() ?: return 0f
        // Beyond this a slant is taken to be on purpose.
        if (abs(level) < 0.4f || abs(level) > 10f) return 0f
        return if (front) -level else level
    }

    /** Critiques the shot just taken and counts it towards any practice. */
    fun review(front: Boolean): Pair<Review, String?>? {
        val seenNow = lastScene ?: return null
        if (!running) return null
        // Judge what was saved: the accepted crop and the levelled horizon.
        val levelled = seenNow.copy(roll = if (autoTilt(front) != 0f) 0f else roll())
        val kept = state.crop?.takeIf { state.locked }
        val scene = if (kept == null) levelled else Teaching.cropped(levelled, kept)
        var progress: String? = null
        settings.practice?.let { topic ->
            if (Teaching.passes(topic, scene)) {
                val count = settings.practised(topic) + 1
                settings.practised(topic, count)
                progress = if (count >= Teaching.GOAL) {
                    settings.practice = null
                    coach.focus = null
                    "${topic.title}: practice complete!"
                } else "${topic.title}: $count of ${Teaching.GOAL}"
            }
        }
        val result = Teaching.review(scene)
        if (scene.subject != null) settings.addScore(result.score)
        return result to progress
    }

    fun practise(topic: Topic?) {
        settings.practice = topic
        coach.focus = topic
        if (topic != null) {
            settings.practised(topic, 0)
            mute(topic, false)
        }
    }

    fun release() {
        stop()
        worker.execute {
            slow.shutdown()
            slow.awaitTermination(3, java.util.concurrent.TimeUnit.SECONDS)
            vision?.close()
            vision = null
        }
        worker.shutdown()
    }

    /** Carries the marker along with the hand between the model's looks, using the gyroscope. */
    private fun turned(event: SensorEvent) {
        val dt = (event.timestamp - turnedAt) / 1e9f
        turnedAt = event.timestamp
        val scene = lastScene ?: return
        // The mirrored front picture is left to the model.
        if (!running || frontCamera || dt <= 0f || dt > 0.1f || state.guidance == null) return
        // Typical angles of view of a main camera in a 3:4 portrait picture, in radians.
        val across = event.values[1] * dt / 0.93f * zoom
        val down = event.values[0] * dt / 1.17f * zoom
        val (x, y) = Upright.fromView(0.5f + across, 0.5f + down, state.degrees)
        if (abs(across) + abs(down) < 0.002f) return
        shiftX += across
        shiftY += down
        guide.nudge(x - 0.5f, y - 0.5f)
        state = state.copy(guidance = guide.guidance(scene))
        show(state)
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type == Sensor.TYPE_GYROSCOPE) return turned(event)
        for (i in 0..2) gravity[i] += (event.values[i] - gravity[i]) * 0.2f
        // The level line follows the hand at sensor speed, not at the model's.
        if (!running || !settings.autoLevel) return
        val tilt = roll()?.takeIf { abs(it) in 0.4f..10f } ?: 0f
        if (abs(tilt - state.tilt) >= 0.3f || (tilt == 0f && state.tilt != 0f)) {
            state = state.copy(tilt = tilt)
            show(state)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    /** Clockwise roll away from the nearest upright, or null when pointing up or down. */
    private fun roll(): Float? {
        val (x, y, z) = gravity
        if (abs(z) > 8.3f) return null
        val angle = Math.toDegrees(atan2(-x, y).toDouble()).toFloat()
        return angle - (angle / 90f).roundToInt() * 90f
    }

    /** Called on the camera thread. Takes a copy of the frame only when the model is ready for one. */
    fun offer(image: Image, sensorOrientation: Int, front: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (!running || now < nextAt || !busy.compareAndSet(false, true)) return
        val turned = degrees
        val mine = epoch
        frontCamera = front
        val wasX = shiftX
        val wasY = shiftY
        val picture = try {
            convert(image, sensorOrientation, front, turned)
        } catch (e: Exception) {
            busy.set(false)
            return
        }
        val level = roll()
        worker.execute {
            try {
                analyse(picture, turned, level, front, mine, wasX, wasY)
            } finally {
                val took = SystemClock.elapsedRealtime() - now
                val hot = Build.VERSION.SDK_INT >= 29 && power.currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE
                nextAt = now + max(120L, took * 5 / 4) * (if (hot) 3 else 1)
                busy.set(false)
            }
        }
    }

    /** YUV to an upright ARGB picture, as the viewfinder shows it. */
    private fun convert(image: Image, sensorOrientation: Int, front: Boolean, turned: Int): Picture {
        val bw = image.width
        val bh = image.height
        val portraitW = if (sensorOrientation % 180 == 0) bw else bh
        val portraitH = if (sensorOrientation % 180 == 0) bh else bw
        val width = (if (turned % 180 == 0) portraitW else portraitH)
        val height = (if (turned % 180 == 0) portraitH else portraitW)
        if (pixels.size != width * height) pixels = IntArray(width * height)
        val (yp, up, vp) = image.planes
        val ys: ByteBuffer = yp.buffer
        val us: ByteBuffer = up.buffer
        val vs: ByteBuffer = vp.buffer
        for (row in 0 until height) {
            val fy = (row + 0.5f) / height
            for (column in 0 until width) {
                val fx = (column + 0.5f) / width
                var px = Upright.toViewX(fx, fy, turned)
                val py = Upright.toViewY(fx, fy, turned)
                if (front) px = 1 - px
                // Portrait coordinates back to the sensor's own.
                val bx = when (sensorOrientation) { 90 -> py; 270 -> 1 - py; 180 -> 1 - px; else -> px }
                val by = when (sensorOrientation) { 90 -> 1 - px; 270 -> px; 180 -> 1 - py; else -> py }
                val x = (bx * bw).toInt().coerceIn(0, bw - 1)
                val y = (by * bh).toInt().coerceIn(0, bh - 1)
                val luma = ys.get(y * yp.rowStride + x * yp.pixelStride).toInt() and 255
                val u = (us.get((y / 2) * up.rowStride + (x / 2) * up.pixelStride).toInt() and 255) - 128
                val v = (vs.get((y / 2) * vp.rowStride + (x / 2) * vp.pixelStride).toInt() and 255) - 128
                val r = (luma + 1.402f * v).toInt().coerceIn(0, 255)
                val g = (luma - 0.344f * u - 0.714f * v).toInt().coerceIn(0, 255)
                val b = (luma + 1.772f * u).toInt().coerceIn(0, 255)
                pixels[row * width + column] = (255 shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return Picture(width, height, pixels)
    }

    private fun analyse(
        picture: Picture, turned: Int, level: Float?, front: Boolean, mine: Int, wasX: Float, wasY: Float,
    ) {
        if (!tried) {
            tried = true
            // A missing native library is an Error, not an Exception.
            vision = try { OnnxVision(app) } catch (e: Throwable) { null }
        }
        val model = vision
        var found: List<Subject> = emptyList()
        var regions: List<Region> = emptyList()
        if (model != null) {
            try {
                found = model.detect(picture)
                val now = SystemClock.elapsedRealtime()
                // The slowest model: refreshed in the background, more often when nothing else was found.
                if (now - saliencyAt > (if (found.isEmpty()) 800 else 3000) && slowBusy.compareAndSet(false, true)) {
                    saliencyAt = now
                    val copy = Picture(picture.width, picture.height, picture.pixels.copyOf())
                    slow.execute {
                        try {
                            val map = model.saliency(copy)
                            if (mine == epoch) saliency = map
                        } catch (e: Throwable) {
                            // Detection carries on without it.
                        } finally {
                            slowBusy.set(false)
                        }
                    }
                }
                regions = saliency?.let { Analysis.regions(it) }.orEmpty()
                if (found.isEmpty()) {
                    found = regions.take(1).filter { it.box.area in 0.01f..0.8f }
                        .map { Subject(it.box, Kind.SHAPE, "subject", 0.6f) }
                }
            } catch (e: Throwable) {
                found = emptyList()
            }
        }
        seen = found
        val subject = tracker.update(found)
        val look = Analysis.look(picture, subject?.box)
        // The front camera looks back, so the same turn of the phone tilts its picture the other way.
        val scene = Scene(
            subject, found.filter { it !== subject && it.box != subject?.box }, look, regions, level,
            picture.width.toFloat() / picture.height,
        )
        val shape = settings.shape.forPicture(scene.aspect)
        val advice = Composer.advise(scene, shape)
        val straighten = if (level != null && advice.tips.any { it.topic == Topic.LEVEL }) {
            if (front) -level else level
        } else 0f
        main.post { if (running && mine == epoch) publish(scene, advice, turned, straighten, wasX, wasY) }
    }

    private fun publish(scene: Scene, advice: Advice, turned: Int, straighten: Float, wasX: Float, wasY: Float) {
        val now = SystemClock.elapsedRealtime()
        if (turned != state.degrees) {
            coach.reset()
            suggestion = null
            lock = null
        }
        if (coach.update(advice.tips, now)) {
            settings.save(coach.progress)
            onFixed?.invoke()
        }
        val tip = coach.current
        lastScene = scene

        // Zoom only once several looks agree, and never under an accepted frame or a tapped finger.
        if (scene.subject != null) lostSince = 0 else if (lostSince == 0L) lostSince = now
        if (settings.autoZoom && lock == null && now >= zoomAfter) {
            // Zoomed in on something that has gone: open back up to where the photographer was.
            if (lostSince != 0L && now - lostSince > 2_500 && zoom > ownZoom * 1.05f) {
                lostSince = 0
                zoomAfter = now + 3_000
                onZoom?.invoke(ownZoom)
            }
            val next = if (state.guidance?.step == Step.AIM) null else AutoZoom.target(scene, zoom, maxZoom)
            zoomVotes = if (next == null) 0 else zoomVotes + 1
            if (next != null && zoomVotes >= 3) {
                zoomVotes = 0
                zoomAfter = now + 3_000
                onZoom?.invoke(next)
            }
        }

        // A suggestion moves only when the new one is clearly different and the old one has had its time.
        val wanted = advice.framing?.crop?.takeIf { now >= refusedUntil }
        val shown = suggestion
        if (shown == null || (now - suggestedAt > 800 && (wanted == null || wanted.iou(shown) < 0.85f))) {
            if (wanted != shown) suggestedAt = now
            suggestion = wanted
        }

        val subject = scene.subject
        val locked = lock?.let { crop ->
            // The accepted frame follows its subject.
            val from = lockSubject
            val to = subject?.box
            if (from == null || to == null) crop else {
                val dx = (to.cx - from.cx).coerceIn(-crop.left, 1 - crop.right)
                val dy = (to.cy - from.cy).coerceIn(-crop.top, 1 - crop.bottom)
                Box(crop.left + dx, crop.top + dy, crop.right + dx, crop.bottom + dy)
            }
        }
        state = FramerState(
            turned, subject, scene.others, tip, locked ?: suggestion, locked != null,
            if (locked != null) lockRoll else straighten, model ?: advice.note,
            Teaching.score(advice.tips).takeIf { scene.subject != null },
            scene.roll?.takeIf { settings.autoLevel && abs(it) in 0.4f..10f } ?: 0f,
            if (settings.guided && lock == null) {
                // The look is a moment old: carry it forward by what the hand has done since.
                val (mx, my) = Upright.fromView(0.5f + shiftX - wasX, 0.5f + shiftY - wasY, turned)
                guide.update(scene, now, mx - 0.5f to my - 0.5f)
            } else null,
            steady(scene.look.lines),
        )
        show(state)
    }

    fun accept() {
        val crop = state.crop ?: if (state.straighten != 0f) Box.FULL else return
        lock = crop
        lockSubject = state.subject?.box
        lockRoll = state.straighten
        state = state.copy(crop = crop, locked = true)
        show(state)
    }

    fun refuse() {
        lock = null
        lockSubject = null
        suggestion = null
        refusedUntil = SystemClock.elapsedRealtime() + 15_000
        state = state.copy(crop = null, locked = false)
        show(state)
    }

    fun dismiss() {
        coach.dismiss(SystemClock.elapsedRealtime())
        state = state.copy(tip = null)
        show(state)
    }

    fun mute(topic: Topic, muted: Boolean) {
        settings.mute(topic, muted)
        if (muted) coach.muted.add(topic) else coach.muted.remove(topic)
        if (muted && state.tip?.topic == topic) dismiss()
    }

    /** A tap on the viewfinder picks the subject to follow. */
    fun choose(viewX: Float, viewY: Float) {
        val (x, y) = Upright.fromView(viewX, viewY, state.degrees)
        lock = null
        // A tap is the one thing that moves the guide to something new at once.
        guide.reset()
        worker.execute { tracker.choose(x, y, seen) }
    }

    /** The accepted frame, in the saved photo's coordinates. */
    fun reframe(front: Boolean): Reframe? {
        if (!running) return null
        val tilt = autoTilt(front)
        var crop = state.crop?.takeIf { state.locked }
        if (crop == null) return if (tilt != 0f) Reframe(Box.FULL, tilt) else null
        // The viewfinder mirrors the front camera; the saved file does not.
        if (front) crop = Box(1 - crop.right, crop.top, 1 - crop.left, crop.bottom)
        return Reframe(crop, if (settings.autoLevel) tilt else state.straighten)
    }
}

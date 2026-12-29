package com.sobbify.filmforge.framer

import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Where a picture ended up inside a square model input. */
class Letterbox(picture: Picture, val side: Int) {
    private val scale = side.toFloat() / max(picture.width, picture.height)
    val width = max(1, (picture.width * scale).roundToInt())
    val height = max(1, (picture.height * scale).roundToInt())
    val left = (side - width) / 2
    val top = (side - height) / 2

    /** A box in input pixels back to picture fractions. */
    fun box(x1: Float, y1: Float, x2: Float, y2: Float) =
        Box((x1 - left) / width, (y1 - top) / height, (x2 - left) / width, (y2 - top) / height).clamped()

    fun x(px: Float) = (px - left) / width
    fun y(py: Float) = (py - top) / height
}

object Tensors {
    /**
     * Writes [picture] as planar 3 x side x side floats. Channel c is (colour - mean[c]) / std[c],
     * in blue-green-red order when [bgr] is set. The border is left at zero.
     */
    fun fill(picture: Picture, box: Letterbox, out: FloatBuffer, mean: FloatArray, std: FloatArray, bgr: Boolean) {
        val side = box.side
        for (i in 0 until 3 * side * side) out.put(i, 0f)
        val shifts = if (bgr) intArrayOf(0, 8, 16) else intArrayOf(16, 8, 0)
        for (y in 0 until box.height) {
            val sy = ((y + 0.5f) * picture.height / box.height).toInt().coerceAtMost(picture.height - 1)
            val row = sy * picture.width
            val target = (y + box.top) * side + box.left
            for (x in 0 until box.width) {
                val sx = ((x + 0.5f) * picture.width / box.width).toInt().coerceAtMost(picture.width - 1)
                val p = picture.pixels[row + sx]
                for (c in 0 until 3) {
                    out.put(c * side * side + target + x, (((p shr shifts[c]) and 255) - mean[c]) / std[c])
                }
            }
        }
    }
}

private fun nms(found: List<Subject>, limit: Float): List<Subject> {
    val kept = ArrayList<Subject>()
    for (s in found.sortedByDescending { it.score }) {
        if (kept.none { it.name == s.name && it.box.iou(s.box) > limit }) kept.add(s)
    }
    return kept
}

/** NanoDet-Plus, 416 px, 80 COCO classes. */
object NanoDet {
    const val SIDE = 416
    val MEAN = floatArrayOf(103.53f, 116.28f, 123.675f)
    val STD = floatArrayOf(57.375f, 57.12f, 58.395f)
    private val ANIMALS = 14..23

    val NAMES = ("person,bicycle,car,motorbike,aeroplane,bus,train,truck,boat,traffic light,fire hydrant,stop sign," +
        "parking meter,bench,bird,cat,dog,horse,sheep,cow,elephant,bear,zebra,giraffe,backpack,umbrella,handbag,tie," +
        "suitcase,frisbee,skis,snowboard,ball,kite,baseball bat,glove,skateboard,surfboard,racket,bottle,wine glass," +
        "cup,fork,knife,spoon,bowl,banana,apple,sandwich,orange,broccoli,carrot,hot dog,pizza,donut,cake,chair,sofa," +
        "plant,bed,table,toilet,screen,laptop,mouse,remote,keyboard,phone,microwave,oven,toaster,sink,fridge,book," +
        "clock,vase,scissors,teddy bear,hair drier,toothbrush").split(",")

    /** [scores] has 80 values per cell and [boxes] 32, one pair per stride 8, 16, 32 (and 64 if present). */
    fun decode(scores: List<FloatArray>, boxes: List<FloatArray>, box: Letterbox, threshold: Float = 0.4f): List<Subject> {
        val found = ArrayList<Subject>()
        val distance = FloatArray(4)
        scores.forEachIndexed { level, score ->
            val stride = 8 shl level
            val across = (SIDE + stride - 1) / stride
            for (cell in 0 until score.size / 80) {
                var best = threshold
                var name = -1
                for (c in 0 until 80) if (score[cell * 80 + c] > best) {
                    best = score[cell * 80 + c]
                    name = c
                }
                if (name < 0) continue
                for (side in 0 until 4) {
                    var sum = 0f
                    var weighted = 0f
                    for (bin in 0 until 8) {
                        val e = exp(boxes[level][cell * 32 + side * 8 + bin])
                        sum += e
                        weighted += e * bin
                    }
                    distance[side] = weighted / sum * stride
                }
                val cx = (cell % across) * stride + 0.5f * (stride - 1)
                val cy = (cell / across) * stride + 0.5f * (stride - 1)
                val kind = if (name == 0) Kind.PERSON else if (name in ANIMALS) Kind.ANIMAL else Kind.OBJECT
                val at = box.box(cx - distance[0], cy - distance[1], cx + distance[2], cy + distance[3])
                if (at.area > 0f) found.add(Subject(at, kind, NAMES[name], best))
            }
        }
        return nms(found, 0.55f)
    }
}

class Face(val box: Box, val facing: Float, val score: Float)

/** YuNet face detector, 320 px, with five landmarks used to tell which way a head is turned. */
object YuNet {
    const val SIDE = 320
    val MEAN = floatArrayOf(0f, 0f, 0f)
    val STD = floatArrayOf(1f, 1f, 1f)

    fun decode(
        cls: List<FloatArray>, obj: List<FloatArray>, boxes: List<FloatArray>, points: List<FloatArray>,
        box: Letterbox, threshold: Float = 0.7f,
    ): List<Face> {
        val found = ArrayList<Face>()
        listOf(8, 16, 32).forEachIndexed { level, stride ->
            val across = SIDE / stride
            for (cell in 0 until across * across) {
                val score = sqrt(cls[level][cell].coerceIn(0f, 1f) * obj[level][cell].coerceIn(0f, 1f))
                if (score < threshold) continue
                val col = cell % across
                val row = cell / across
                val b = boxes[level]
                val cx = (col + b[cell * 4]) * stride
                val cy = (row + b[cell * 4 + 1]) * stride
                val w = exp(b[cell * 4 + 2]) * stride
                val h = exp(b[cell * 4 + 3]) * stride
                fun px(i: Int) = (points[level][cell * 10 + i * 2] + col) * stride
                // Right eye, left eye, nose: the nose leans towards the side the head is turned to.
                val eyes = (px(0) + px(1)) / 2
                val apart = max(abs(px(1) - px(0)), w * 0.2f)
                val turn = (px(2) - eyes) / apart
                val facing = if (abs(turn) < 0.18f) 0f else (turn * 1.6f).coerceIn(-1f, 1f)
                found.add(Face(box.box(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2), facing, score))
            }
        }
        val kept = ArrayList<Face>()
        for (f in found.sortedByDescending { it.score }) if (kept.none { it.box.iou(f.box) > 0.3f }) kept.add(f)
        return kept
    }

    /** Gives each person their face, and adds faces whose body was missed. */
    fun attach(subjects: List<Subject>, faces: List<Face>): List<Subject> {
        val free = faces.toMutableList()
        val joined = subjects.sortedByDescending { it.box.area }.map { s ->
            if (s.kind != Kind.PERSON) return@map s
            val face = free.filter { s.box.overlap(it.box) > 0.7f * it.box.area }.maxByOrNull { it.box.area }
                ?: return@map s
            free.remove(face)
            s.copy(face = face.box, facing = face.facing)
        }
        return joined + free.map { f ->
            val body = Box(
                f.box.left - f.box.width * 0.4f, f.box.top - f.box.height * 0.35f,
                f.box.right + f.box.width * 0.4f, min(1f, f.box.bottom + f.box.height * 0.9f),
            ).clamped()
            Subject(body, Kind.PERSON, "person", f.score, f.box, f.facing)
        }
    }
}

/** U²-Net-p, 224 px: a map of what stands out. */
object U2Net {
    const val SIDE = 224
    val MEAN = floatArrayOf(123.675f, 116.28f, 103.53f)
    val STD = floatArrayOf(58.395f, 57.12f, 57.375f)
    private const val GRID = 64

    fun decode(raw: FloatBuffer, box: Letterbox): Saliency {
        val grid = FloatArray(GRID * GRID)
        for (gy in 0 until GRID) for (gx in 0 until GRID) {
            val x = box.left + ((gx + 0.5f) / GRID * box.width).toInt()
            val y = box.top + ((gy + 0.5f) / GRID * box.height).toInt()
            grid[gy * GRID + gx] = raw.get(y * SIDE + x).coerceIn(0f, 1f)
        }
        return Saliency(GRID, grid)
    }
}

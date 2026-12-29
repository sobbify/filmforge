package com.sobbify.filmforge

import android.graphics.Bitmap
import kotlin.math.roundToInt

data class Stock(
    val index: Int,
    val id: String,
    val name: String,
    val descriptor: String,
    val autoWhiteBalance: Boolean,
    val vignette: Float,
)

/** How the film is exposed and developed. */
data class FilmSettings(
    val autoExposure: Boolean = true,
    val exposure: Float = 0f,
    val development: Float = 0f,
    val temperature: Float = 0f,
    val grain: Float = 1f,
    val clump: Float = 1f,
    val halation: Float = 1f,
    val lens: Float = 1f,
    /** Moves the grain between video frames. Zero for photos. */
    val seed: Int = 0,
) {
    fun toArray() = floatArrayOf(
        if (autoExposure) 1f else 0f, exposure, development, temperature, grain, clump, halation, lens, seed.toFloat(),
    )
}

/** Adjustments made to the developed picture. */
data class Finishing(
    val autoWhiteBalance: Boolean = false,
    val exposure: Float = 0f,
    val temperature: Float = 0f,
    val tint: Float = 0f,
    val contrast: Float = 0f,
    val saturation: Float = 0f,
    /** How much of the auto white balance to keep, 0..1. */
    val wbStrength: Float = Film.WB_STRENGTH,
) {
    fun toArray() = floatArrayOf(
        if (autoWhiteBalance) 1f else 0f, exposure, temperature, tint, contrast, saturation,
    )
}

/** A developed frame, kept so finishing sliders do not redevelop it. */
class Developed(val bitmap: Bitmap, val stock: Stock, val settings: FilmSettings, val usedExposure: Float)

/** The C++ film engine (src/main/cpp). Calls are slow: keep them off the main thread. */
object Film {
    const val LUT_SIZE = 17

    /** How much of the auto white balance is applied unless the editor says otherwise. */
    const val WB_STRENGTH = 0.75f

    init {
        System.loadLibrary("filmforge")
    }

    val stocks: List<Stock> by lazy {
        List(stockCount()) { i ->
            val v = stockInfo(i)
            Stock(i, v[0], v[1], v[2], v[3] == "1", v[4].toFloat())
        }
    }

    /** No film at all: the picture as the camera took it. */
    val ORIGINAL = Stock(-1, "none", "Original", "No film, just the camera", false, 0f)

    /** Everything that can be picked: the original first, then the films. */
    val choices: List<Stock> by lazy { listOf(ORIGINAL) + stocks }

    fun develop(source: Bitmap, stock: Stock, settings: FilmSettings): Developed {
        if (stock.index < 0) return Developed(source.copy(Bitmap.Config.ARGB_8888, false), stock, settings, 0f)
        val out = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        val used = develop(source, out, stock.index, settings.toArray())
        return Developed(out, stock, settings, used)
    }

    fun finish(developed: Developed, finishing: Finishing): Bitmap {
        // Without a film there is no cast to balance. The other adjustments are the same for any stock.
        if (developed.stock.index < 0 && finishing.autoWhiteBalance) {
            return finish(developed, finishing.copy(autoWhiteBalance = false))
        }
        if (finishing.autoWhiteBalance && finishing.wbStrength < 1f) {
            val full = finish(developed, finishing.copy(wbStrength = 1f))
            val none = finish(developed, finishing.copy(autoWhiteBalance = false))
            // Drawing one over the other with this alpha blends the two.
            val paint = android.graphics.Paint().apply { alpha = (finishing.wbStrength * 255).toInt() }
            android.graphics.Canvas(none).drawBitmap(full, 0f, 0f, paint)
            return none
        }
        val source = developed.bitmap
        val out = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        finish(source, out, developed.stock.index.coerceAtLeast(0), developed.settings.toArray(), developed.usedExposure, finishing.toArray())
        return out
    }

    private external fun stockCount(): Int
    private external fun stockInfo(index: Int): Array<String>
    private external fun develop(source: Bitmap, target: Bitmap, stock: Int, settings: FloatArray): Float
    private external fun finish(
        developed: Bitmap, target: Bitmap, stock: Int, settings: FloatArray, usedExposure: Float, finishing: FloatArray,
    )
    /** The viewfinder table, with auto white balance at its default strength. */
    fun viewfinderLut(stock: Int, size: Int, balance: Boolean): ByteArray {
        if (!balance) return previewLut(stock, size, false)
        val full = previewLut(stock, size, true)
        val none = previewLut(stock, size, false)
        return ByteArray(full.size) { i ->
            val from = none[i].toInt() and 255
            val to = full[i].toInt() and 255
            (from + (to - from) * WB_STRENGTH).roundToInt().toByte()
        }
    }

    private external fun previewLut(stock: Int, size: Int, balance: Boolean): ByteArray
}

package com.sobbify.filmforge

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import java.io.OutputStream
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

object Photos {
    private const val ALBUM = "FilmForge"

    fun decode(context: Context, uri: Uri, maxSide: Int): Bitmap =
        decode(ImageDecoder.createSource(context.contentResolver, uri), maxSide)

    fun decode(jpeg: ByteArray, maxSide: Int): Bitmap =
        decode(ImageDecoder.createSource(ByteBuffer.wrap(jpeg)), maxSide)

    /** Upright (EXIF applied), sRGB, ARGB_8888, long side at most [maxSide]. */
    private fun decode(source: ImageDecoder.Source, maxSide: Int): Bitmap {
        val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            val long = max(info.size.width, info.size.height)
            if (long > maxSide) {
                val scale = maxSide.toFloat() / long
                decoder.setTargetSize(
                    max(1, (info.size.width * scale).roundToInt()),
                    max(1, (info.size.height * scale).roundToInt()),
                )
            }
        }
        return if (bitmap.config == Bitmap.Config.ARGB_8888) bitmap else bitmap.copy(Bitmap.Config.ARGB_8888, false)
    }

    /** Quarter turns, mirror and straightening, without the crop. */
    fun orient(source: Bitmap, geometry: Geometry): Bitmap {
        var result = source
        if (geometry.quarterTurns % 4 != 0 || geometry.mirrored) {
            val matrix = Matrix()
            matrix.postRotate(90f * (geometry.quarterTurns % 4))
            if (geometry.mirrored) matrix.postScale(-1f, 1f)
            result = Bitmap.createBitmap(result, 0, 0, result.width, result.height, matrix, true)
        }
        if (geometry.straighten != 0f) {
            val scale = CropMath.straightenScale(result.width, result.height, geometry.straighten)
            val width = max(1, (result.width * scale).toInt())
            val height = max(1, (result.height * scale).toInt())
            val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            canvas.translate(width / 2f, height / 2f)
            canvas.rotate(geometry.straighten)
            canvas.drawBitmap(result, -result.width / 2f, -result.height / 2f, Paint(Paint.FILTER_BITMAP_FLAG))
            result = out
        }
        return if (result.config == Bitmap.Config.ARGB_8888) result else result.copy(Bitmap.Config.ARGB_8888, false)
    }

    /** The whole geometry, then a final downscale to [maxSide]. */
    fun apply(source: Bitmap, geometry: Geometry, maxSide: Int): Bitmap {
        var result = orient(source, geometry)
        val crop = geometry.crop
        if (!crop.isFull) {
            val x = (crop.left * result.width).roundToInt().coerceIn(0, result.width - 1)
            val y = (crop.top * result.height).roundToInt().coerceIn(0, result.height - 1)
            val width = (crop.width * result.width).roundToInt().coerceIn(1, result.width - x)
            val height = (crop.height * result.height).roundToInt().coerceIn(1, result.height - y)
            result = Bitmap.createBitmap(result, x, y, width, height)
        }
        val long = max(result.width, result.height)
        if (long > maxSide) {
            val scale = maxSide.toFloat() / long
            result = Bitmap.createScaledBitmap(
                result, max(1, (result.width * scale).roundToInt()), max(1, (result.height * scale).roundToInt()), true,
            )
        }
        return if (result.config == Bitmap.Config.ARGB_8888) result else result.copy(Bitmap.Config.ARGB_8888, false)
    }

    fun stamp(): String = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())

    /** A camera shot and its original share a stamp, so one leads to the other. */
    fun newName(suffix: String, stamp: String = stamp()) = "filmforge_${stamp}_$suffix.jpg"

    fun name(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(MediaStore.Images.Media.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull()

    fun find(context: Context, name: String): Uri? {
        val base = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        return context.contentResolver.query(base, arrayOf(MediaStore.Images.Media._ID),
            "${MediaStore.Images.Media.DISPLAY_NAME} = ?", arrayOf(name), null)
            ?.use { if (it.moveToFirst()) android.content.ContentUris.withAppendedId(base, it.getLong(0)) else null }
    }

    fun save(context: Context, bitmap: Bitmap, name: String): Uri = insert(context, name, ALBUM) {
        check(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) { "Could not encode the picture" }
    }

    fun saveJpeg(context: Context, jpeg: ByteArray, name: String): Uri = insert(context, name, ALBUM) { it.write(jpeg) }

    /** Keeps the camera's own JPEG, so a shot can be developed again later. */
    fun saveOriginal(context: Context, jpeg: ByteArray, name: String): Uri =
        insert(context, name, "$ALBUM/Originals") { it.write(jpeg) }

    private fun insert(context: Context, name: String, folder: String, write: (OutputStream) -> Unit): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/$folder")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)) {
            "Could not create the file"
        }
        try {
            checkNotNull(resolver.openOutputStream(uri)) { "Could not open the file" }.use(write)
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } catch (e: Throwable) {
            resolver.delete(uri, null, null)
            throw e
        }
        return uri
    }

    /** FilmForge's finished pictures and videos, newest first. Originals are left out. */
    fun finished(context: Context): List<Uri> {
        val columns = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DATE_ADDED)
        val path = MediaStore.MediaColumns.RELATIVE_PATH
        val found = ArrayList<Pair<Long, Uri>>()
        for ((table, folder) in listOf(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI to "Pictures/FilmForge%",
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI to "Movies/FilmForge%",
        )) {
            context.contentResolver.query(
                table, columns, "$path LIKE ? AND $path NOT LIKE ?", arrayOf(folder, "%Originals%"),
                "${MediaStore.MediaColumns._ID} DESC",
            )?.use {
                while (it.moveToNext()) {
                    found.add(it.getLong(1) to android.content.ContentUris.withAppendedId(table, it.getLong(0)))
                }
            }
        }
        return found.sortedByDescending { it.first }.map { it.second }
    }

    fun isVideo(uri: Uri) = uri.pathSegments.contains("video")

    /** A thumbnail of the latest finished picture, or null when there is none. */
    fun newest(context: Context): android.graphics.Bitmap? = runCatching {
        finished(context).firstOrNull()?.let {
            context.contentResolver.loadThumbnail(it, android.util.Size(300, 300), null)
        }
    }.getOrNull()
}

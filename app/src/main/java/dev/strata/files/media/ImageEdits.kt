// The platform ExifInterface is fine from API 24 on (minSdk is 26); no need for the AndroidX copy.
@file:Suppress("ExifInterface")

package dev.strata.files.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Matrix
import android.graphics.Rect
import android.media.ExifInterface
import android.os.Build
import java.io.File
import java.io.IOException
import kotlin.math.roundToInt

/** A rectangle in fractions (0..1) of an image's width and height. */
data class NRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = right - left
    val height get() = bottom - top

    companion object {
        val FULL = NRect(0f, 0f, 1f, 1f)
    }
}

/** Pure geometry for cropping an image that is shown rotated and mirrored. */
object CropMath {
    fun normalize(degrees: Int) = ((degrees % 360) + 360) % 360

    /** Width and height after turning by [degrees]. */
    fun turned(w: Int, h: Int, degrees: Int): Pair<Int, Int> = if (normalize(degrees) % 180 == 0) w to h else h to w

    /**
     * [r] drawn on the image after turning it clockwise by [degrees] (a multiple of 90) and then mirroring it
     * left-right when [flip], mapped back onto the image as stored.
     */
    fun toSource(r: NRect, degrees: Int, flip: Boolean): NRect {
        var x = if (flip) NRect(1 - r.right, r.top, 1 - r.left, r.bottom) else r
        // Turning clockwise sends (sx, sy) to (1 - sy, sx); undo it once per quarter turn.
        repeat(normalize(degrees) / 90) { x = NRect(x.top, 1 - x.right, x.bottom, 1 - x.left) }
        return x
    }

    /** The largest centred rectangle with [ratio] (width / height, in pixels) in a [w]×[h] image. */
    fun fit(ratio: Float, w: Int, h: Int): NRect {
        if (ratio <= 0f || w <= 0 || h <= 0) return NRect.FULL
        val imageRatio = w.toFloat() / h
        return if (ratio > imageRatio) {
            val fh = imageRatio / ratio
            NRect(0f, (1 - fh) / 2, 1f, (1 + fh) / 2)
        } else {
            val fw = ratio / imageRatio
            NRect((1 - fw) / 2, 0f, (1 + fw) / 2, 1f)
        }
    }

    /** Smallest power of two that brings [w]×[h] to at most [maxPixels]. */
    fun sampleSize(w: Int, h: Int, maxPixels: Long): Int {
        var s = 1
        while ((w.toLong() / s) * (h.toLong() / s) > maxPixels) s *= 2
        return s
    }
}

/** Crop, turn and mirror local images; the result is a new file next to the original. */
object ImageEdits {
    private const val PREVIEW_EDGE = 2048
    /** Largest crop decoded for saving (about 64 MB of pixels); bigger crops are saved at half size or less. */
    private const val MAX_SAVE_PIXELS = 16_000_000L

    class Source(val file: File, val width: Int, val height: Int, val exifDegrees: Int)

    fun open(file: File): Source {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, o)
        if (o.outWidth <= 0 || o.outHeight <= 0) throw IOException("This image can't be edited")
        val orientation = runCatching { ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
            .getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val degrees = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90
            ExifInterface.ORIENTATION_ROTATE_180 -> 180
            ExifInterface.ORIENTATION_ROTATE_270 -> 270
            else -> 0
        }
        return Source(file, o.outWidth, o.outHeight, degrees)
    }

    /** A small copy of the stored pixels for the screen (not yet turned). */
    fun preview(src: Source): Bitmap {
        val s = CropMath.sampleSize(src.width, src.height, PREVIEW_EDGE.toLong() * PREVIEW_EDGE)
        return BitmapFactory.decodeFile(src.file.path, BitmapFactory.Options().apply { inSampleSize = s })
            ?: throw IOException("This image can't be edited")
    }

    fun transform(bitmap: Bitmap, degrees: Int, flip: Boolean): Bitmap {
        if (CropMath.normalize(degrees) == 0 && !flip) return bitmap
        val m = Matrix().apply {
            postRotate(CropMath.normalize(degrees).toFloat())
            if (flip) postScale(-1f, 1f)
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, m, true)
    }

    /** Name for the copy: `photo-edit.jpg`, then `photo-edit (1).jpg`… JPEG unless the original is PNG or WebP. */
    fun outputFor(input: File): File {
        val ext = when (input.extension.lowercase()) {
            "png" -> "png"
            "webp" -> "webp"
            else -> "jpg"
        }
        var candidate = File(input.parentFile, "${input.nameWithoutExtension}-edit.$ext")
        var i = 1
        while (candidate.exists()) candidate = File(input.parentFile, "${input.nameWithoutExtension}-edit (${i++}).$ext")
        return candidate
    }

    /**
     * Writes [crop] (in the turned and mirrored picture the user saw, [userDegrees] on top of the EXIF turn) to
     * [output] at full resolution where memory allows. Only the cropped area is decoded.
     */
    fun save(src: Source, crop: NRect, userDegrees: Int, flip: Boolean, output: File) {
        val degrees = src.exifDegrees + userDegrees
        val s = CropMath.toSource(crop, degrees, flip)
        val region = Rect(
            (s.left * src.width).roundToInt().coerceIn(0, src.width - 1),
            (s.top * src.height).roundToInt().coerceIn(0, src.height - 1),
            (s.right * src.width).roundToInt().coerceIn(1, src.width),
            (s.bottom * src.height).roundToInt().coerceIn(1, src.height),
        )
        val sample = CropMath.sampleSize(region.width(), region.height(), MAX_SAVE_PIXELS)
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val cropped = decodeRegion(src.file, region, opts) ?: run {
            // Formats without region decoding (GIF, BMP): decode it all at a smaller size and cut.
            val whole = CropMath.sampleSize(src.width, src.height, MAX_SAVE_PIXELS)
            val full = BitmapFactory.decodeFile(src.file.path, BitmapFactory.Options().apply { inSampleSize = whole })
                ?: throw IOException("This image can't be edited")
            val r = Rect(region.left / whole, region.top / whole, region.right / whole, region.bottom / whole)
            Bitmap.createBitmap(full, r.left, r.top, r.width().coerceAtLeast(1), r.height().coerceAtLeast(1)).also { if (it !== full) full.recycle() }
        }
        val result = transform(cropped, degrees, flip)
        if (result !== cropped) cropped.recycle()
        val format = when (output.extension) {
            "png" -> Bitmap.CompressFormat.PNG
            "webp" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Bitmap.CompressFormat.WEBP_LOSSY else @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP
            else -> Bitmap.CompressFormat.JPEG
        }
        try {
            output.outputStream().use { if (!result.compress(format, 95, it)) throw IOException("Couldn't save the image") }
            // The copy keeps when, where and with what the photo was taken; its pixels are already upright.
            keepExif(src.file, output)
        } catch (e: Exception) {
            output.delete()
            throw e
        } finally {
            result.recycle()
        }
    }

    /** EXIF tags copied from the original to an edited copy: dates, camera, exposure, location, author. */
    private val KEPT_TAGS = listOf(
        ExifInterface.TAG_DATETIME, ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_DATETIME_DIGITIZED,
        ExifInterface.TAG_OFFSET_TIME, ExifInterface.TAG_OFFSET_TIME_ORIGINAL, ExifInterface.TAG_OFFSET_TIME_DIGITIZED,
        ExifInterface.TAG_SUBSEC_TIME, ExifInterface.TAG_SUBSEC_TIME_ORIGINAL, ExifInterface.TAG_SUBSEC_TIME_DIGITIZED,
        ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL, ExifInterface.TAG_LENS_MAKE, ExifInterface.TAG_LENS_MODEL,
        ExifInterface.TAG_F_NUMBER, ExifInterface.TAG_EXPOSURE_TIME, ExifInterface.TAG_ISO_SPEED_RATINGS,
        ExifInterface.TAG_FOCAL_LENGTH, ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, ExifInterface.TAG_FLASH,
        ExifInterface.TAG_WHITE_BALANCE, ExifInterface.TAG_EXPOSURE_BIAS_VALUE,
        ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LATITUDE_REF, ExifInterface.TAG_GPS_LONGITUDE,
        ExifInterface.TAG_GPS_LONGITUDE_REF, ExifInterface.TAG_GPS_ALTITUDE, ExifInterface.TAG_GPS_ALTITUDE_REF,
        ExifInterface.TAG_GPS_TIMESTAMP, ExifInterface.TAG_GPS_DATESTAMP,
        ExifInterface.TAG_ARTIST, ExifInterface.TAG_COPYRIGHT, ExifInterface.TAG_IMAGE_DESCRIPTION, ExifInterface.TAG_USER_COMMENT,
    )

    /** Best effort: formats ExifInterface can't write (or originals without EXIF) are left as they are. */
    private fun keepExif(from: File, to: File) {
        runCatching {
            val src = ExifInterface(from.path)
            val dst = ExifInterface(to.path)
            var any = false
            for (tag in KEPT_TAGS) src.getAttribute(tag)?.let { dst.setAttribute(tag, it); any = true }
            if (!any) return
            dst.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
            dst.saveAttributes()
        }
    }

    private fun decodeRegion(file: File, region: Rect, opts: BitmapFactory.Options): Bitmap? = try {
        val decoder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            BitmapRegionDecoder.newInstance(file.path)
        } else {
            @Suppress("DEPRECATION") BitmapRegionDecoder.newInstance(file.path, false)
        }
        try {
            decoder.decodeRegion(region, opts)
        } finally {
            decoder.recycle()
        }
    } catch (_: IOException) {
        null
    }
}

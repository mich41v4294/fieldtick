package app.fieldtick.importer.trip

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import app.fieldtick.export.TripFormat
import app.fieldtick.export.TripJpeg
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.max

/**
 * Prepares a stored find photo for a trip file: rotated upright by its EXIF orientation, downscaled to
 * [maxEdgePx], re-encoded as JPEG (which drops EXIF, GPS, XMP, maker notes) and then byte-stripped once more.
 * Returns `null` for anything that is not a decodable, reasonably sized image.
 */
object TripPhotoProcessor {
    const val DEFAULT_MAX_EDGE_PX = 1600
    const val DEFAULT_QUALITY = 82

    fun prepare(file: File, maxEdgePx: Int = DEFAULT_MAX_EDGE_PX, quality: Int = DEFAULT_QUALITY): ByteArray? = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0 || w.toLong() * h > 100_000_000L) {
            null
        } else {
            var sample = 1
            while (max(w, h) / (sample * 2) >= maxEdgePx) sample *= 2
            val decoded = BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
            if (decoded == null) {
                null
            } else {
                val orientation = runCatching {
                    ExifInterface(file.absolutePath).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
                }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
                val m = Matrix()
                when (orientation) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
                    ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
                    ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
                    ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
                    ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
                }
                val longEdge = max(decoded.width, decoded.height)
                if (longEdge > maxEdgePx) {
                    val s = maxEdgePx.toFloat() / longEdge
                    m.postScale(s, s)
                }
                val out = if (m.isIdentity) decoded else Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, m, true)
                val bytes = ByteArrayOutputStream().use { bos ->
                    out.compress(Bitmap.CompressFormat.JPEG, quality, bos)
                    bos.toByteArray()
                }
                if (out !== decoded) out.recycle()
                decoded.recycle()
                TripJpeg.stripMetadata(bytes)?.takeIf { it.size <= TripFormat.MAX_PHOTO_BYTES }
            }
        }
    } catch (e: Exception) {
        null
    } catch (e: OutOfMemoryError) {
        null
    }
}

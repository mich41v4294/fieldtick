package app.fieldtick.importer.handlers

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import app.fieldtick.data.db.Find
import app.fieldtick.importer.ContentSniffer
import app.fieldtick.importer.FileSniff
import app.fieldtick.importer.ImportBackend
import app.fieldtick.importer.ImportException
import app.fieldtick.importer.ImportConfidence
import app.fieldtick.importer.ImportHandler
import app.fieldtick.importer.ImportKind
import app.fieldtick.importer.ImportOptions
import app.fieldtick.importer.ImportPreview
import app.fieldtick.importer.ImportResult
import app.fieldtick.importer.ImportStrings
import app.fieldtick.importer.R
import app.fieldtick.importer.OpenTarget
import app.fieldtick.importer.StagedImportFile
import kotlinx.coroutines.CancellationException
import java.io.File
import java.io.FileOutputStream
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Handles shared/opened images: extracts EXIF GPS & timestamp, lets the user pick an existing
 * find or create a new find at the EXIF location, and honors the privacy/EXIF-strip setting.
 */
class ImageImportHandler(
    private val backend: ImportBackend,
    private val strings: ImportStrings,
) : ImportHandler {
    override val id: String = "fieldtick.image"
    override val kind: ImportKind = ImportKind.IMAGE

    override suspend fun detect(file: StagedImportFile, sniff: FileSniff): ImportConfidence =
        if (sniff.imageMime != null) ImportConfidence.EXACT else ImportConfidence.NONE

    override suspend fun preview(file: StagedImportFile): ImportPreview {
        val sniff = ContentSniffer.inspect(file.file, strings)
        val mime = sniff.imageMime ?: "image/jpeg"
        val (w, h) = readDimensions(file.file)
        val exif = readExif(file.file)
        val privacyDefault = backend.currentSettings().sharing.privateByDefault
        val finds = backend.listFinds()
        return ImportPreview.Image(
            title = file.displayName,
            fileName = file.displayName,
            sizeBytes = file.sizeBytes,
            widthPx = w,
            heightPx = h,
            mimeType = mime,
            exifLat = exif.lat,
            exifLon = exif.lon,
            exifTakenWallMs = exif.takenWallMs,
            stripExifDefault = privacyDefault,
            existingFinds = finds,
        )
    }

    override suspend fun import(file: StagedImportFile, options: ImportOptions): ImportResult = try {
        val sniff = ContentSniffer.inspect(file.file, strings)
        val mime = sniff.imageMime ?: "image/jpeg"
        val exif = readExif(file.file)
        val ext = when {
            options.stripImageExif && mime != "image/png" -> "jpg"
            mime == "image/png" -> "png"
            mime == "image/webp" -> "webp"
            mime == "image/gif" -> "gif"
            mime == "image/heic" -> "heic"
            mime == "image/avif" -> "avif"
            else -> "jpg"
        }
        val dest = backend.newPhotoFile("import", ext)
        try {
            if (options.stripImageExif) {
                copyStrippingExif(file.file, dest, mime)
            } else {
                file.file.copyTo(dest, overwrite = true)
            }
        } catch (e: Exception) {
            dest.delete()
            throw e
        }

        val targetFindId = options.targetFindId
        if (targetFindId != null) {
            val ok = backend.addPhotoToFind(targetFindId, dest)
            if (!ok) {
                dest.delete()
                ImportResult.Failure(kind, strings.get(R.string.imp_msg_img_find_missing))
            } else {
                ImportResult.Success(
                    kind = kind,
                    title = strings.get(R.string.imp_msg_img_added_title),
                    message = if (options.stripImageExif) {
                        strings.get(R.string.imp_msg_img_added_stripped)
                    } else {
                        strings.get(R.string.imp_msg_img_added)
                    },
                    openTarget = OpenTarget.Find(targetFindId),
                )
            }
        } else {
            val isPrivate = backend.currentSettings().sharing.privateByDefault
            val findName = options.newFindName.trim().ifBlank { file.displayName.substringBeforeLast('.') }
            val findId = backend.createFind(
                Find(
                    wallMs = exif.takenWallMs ?: System.currentTimeMillis(),
                    lat = exif.lat,
                    lon = exif.lon,
                    name = findName,
                    note = strings.get(R.string.imp_msg_img_find_note, file.displayName),
                    photoPaths = listOf(dest.name),
                    isPrivate = isPrivate,
                ),
            )
            ImportResult.Success(
                kind = kind,
                title = strings.get(R.string.imp_msg_img_created_title),
                message = if (exif.lat != null && exif.lon != null) {
                    strings.get(R.string.imp_msg_img_created_gps, findName)
                } else {
                    strings.get(R.string.imp_msg_img_created_no_gps, findName)
                },
                openTarget = OpenTarget.Find(findId),
            )
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        ImportResult.Failure(kind, (e as? ImportException)?.message ?: strings.get(R.string.imp_msg_img_failed))
    }

    private data class ExifInfo(
        val lat: Double? = null,
        val lon: Double? = null,
        val takenWallMs: Long? = null,
        val orientation: Int = ExifInterface.ORIENTATION_NORMAL,
    )

    private fun readExif(file: File): ExifInfo = runCatching {
        val exif = ExifInterface(file.absolutePath)
        val latLong = FloatArray(2)
        val hasGps = exif.getLatLong(latLong)
        val lat = if (hasGps && latLong[0].isFinite() && latLong[0] in -90f..90f) latLong[0].toDouble() else null
        val lon = if (hasGps && latLong[1].isFinite() && latLong[1] in -180f..180f) latLong[1].toDouble() else null
        val taken = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)?.let(::parseExifDate)
        val orientation = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        ExifInfo(lat, lon, taken, orientation)
    }.getOrDefault(ExifInfo())

    private fun parseExifDate(raw: String): Long? = parseExifDateTime(raw, ZoneId.systemDefault())

    private fun readDimensions(file: File): Pair<Int, Int> {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { BitmapFactory.decodeFile(file.absolutePath, opts) }
        return opts.outWidth.coerceAtLeast(0) to opts.outHeight.coerceAtLeast(0)
    }

    private fun copyStrippingExif(src: File, dest: File, mime: String) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(src.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw IllegalArgumentException(strings.get(R.string.imp_msg_img_decode_failed))
        }
        val maxDim = 4096
        var sample = 1
        while (bounds.outWidth / sample > maxDim || bounds.outHeight / sample > maxDim) {
            sample *= 2
        }
        val decoded = BitmapFactory.decodeFile(src.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: throw IllegalArgumentException(strings.get(R.string.imp_msg_img_decode_failed))
        val exif = readExif(src)
        val oriented = rotateIfNeeded(decoded, exif.orientation)
        try {
            FileOutputStream(dest).use { out ->
                val format = if (mime == "image/png") Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
                oriented.compress(format, 92, out)
            }
        } finally {
            if (oriented !== decoded) oriented.recycle()
            decoded.recycle()
        }
    }

    private fun rotateIfNeeded(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            else -> return bitmap
        }
        return runCatching {
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        }.getOrDefault(bitmap)
    }
}

private const val EXIF_DATE_TIME_LENGTH = 19
private val EXIF_DATE_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("uuuu:MM:dd HH:mm:ss", Locale.ROOT)

/**
 * An EXIF `DateTimeOriginal` ("2024:05:17 14:03:22", camera local time) as epoch milliseconds in [zone]; null when it does not
 * parse. Text after the seconds (a stray offset) is ignored, as it always was.
 */
internal fun parseExifDateTime(raw: String, zone: ZoneId): Long? = runCatching {
    LocalDateTime.parse(raw.trim().take(EXIF_DATE_TIME_LENGTH), EXIF_DATE_TIME).atZone(zone).toInstant().toEpochMilli()
}.getOrNull()

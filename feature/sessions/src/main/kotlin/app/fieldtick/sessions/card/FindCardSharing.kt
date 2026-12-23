package app.fieldtick.sessions.card

import android.content.ContentResolver
import android.graphics.Bitmap
import app.fieldtick.export.FindCard
import app.fieldtick.sessions.model.PhotoRef
import app.fieldtick.sessions.photo.PhotoDecoder
import java.io.File
import kotlin.math.max

/**
 * What the user chose in the share-card sheet. The integration layer renders it at full size with
 * [FindCardSharing.render] (off the main thread), writes it with [FindCardSharing.writePng] to a
 * FileProvider-exposed file and fires an `ACTION_SEND` intent (`image/png`).
 */
data class FindCardRequest(
    val findId: Long,
    val photo: PhotoRef?,
    val format: FindCardFormat,
    val card: FindCard,
    val style: FindCardStyle,
    /** Whether the card shows the place line (coordinates already blurred in [card]). */
    val includesPlace: Boolean,
)

object FindCardSharing {
    /** Decodes the chosen photo (EXIF-upright, about the card's size) and renders the card. */
    fun render(request: FindCardRequest, resolver: ContentResolver?): Bitmap {
        val photo = request.photo?.let { PhotoDecoder.decode(resolver, it, max(request.format.width, request.format.height)) }
        return try {
            renderFindCard(photo, request.card, request.style, request.format.size)
        } finally {
            photo?.recycle()
        }
    }

    /** Writes [bitmap] as PNG to [file] (e.g. `FileStore.newExportFile("find-card.png")`). */
    fun writePng(bitmap: Bitmap, file: File): File {
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return file
    }

    /** A safe file name like `fieldtick-smolinec-s-autunitem.png`. */
    fun fileName(title: String): String {
        val slug = java.text.Normalizer.normalize(title, java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
            .lowercase()
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
            .take(40)
            .ifEmpty { "find" }
        return "fieldtick-$slug.png"
    }
}

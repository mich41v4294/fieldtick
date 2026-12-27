package app.fieldtick.qr.label

import app.fieldtick.qr.FindLink
import app.fieldtick.qr.LabelId

/**
 * What one sample label shows. All text is preformatted by the caller (locale, dose unit, time zone), so this
 * module needs no knowledge of finds or settings. The QR code carries only [qrPayload]: nothing about the place,
 * the person or the reading. Which details appear is decided by the caller (see [LabelFields]): a detail that is not
 * selected is simply left blank here.
 */
data class LabelContent(
    /** Canonical UUID of the find. */
    val uuid: String,
    val name: String,
    /** Already formatted, e.g. "12. 7. 2026". */
    val dateText: String,
    /** Already formatted with unit, e.g. "1,84 µSv/h"; blank when the find has no reading. */
    val doseText: String,
    /** Optional short free text; shown only when the format has room. */
    val note: String = "",
    /** Who found / measured it, already formatted; blank = not printed. */
    val person: String = "",
    /** Place as text (coordinates or an area name, blurred by the caller if asked); blank = not printed. Labels travel with samples. */
    val locationText: String = "",
    /** Indicative main radiation chain / likely source, e.g. "U-238 series (indicative)"; blank = not printed. */
    val chainText: String = "",
    /** Print the label ID as text (always done when the QR code had to be left out). */
    val showId: Boolean = true,
) {
    val labelId: String get() = LabelId.fromUuid(uuid)
    val qrPayload: String get() = checkNotNull(FindLink.forUuid(uuid)) { "not a UUID: $uuid" }.toUri()

    companion object {
        /** True when [uuid] can be put into a FieldTick QR link. */
        fun canLabel(uuid: String): Boolean = FindLink.forUuid(uuid) != null
    }
}

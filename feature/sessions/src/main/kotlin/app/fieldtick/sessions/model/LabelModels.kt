package app.fieldtick.sessions.model

import app.fieldtick.qr.label.LabelContent
import app.fieldtick.qr.label.LabelFormat

/** What to do with the finished labels. */
enum class LabelOutputKind {
    /** Android print dialog (any printer or "Save as PDF"). */
    PRINT,

    /** Storage Access Framework "save as" of the PDF. */
    SAVE_PDF,

    /** Share sheet with the PDF. */
    SHARE_PDF,

    /** Share sheet with one PNG per label (or per sheet page). */
    SHARE_PNG,
}

/**
 * The label sheet's choice. The labels are fully formatted (language, units, time zone already applied), so
 * rendering needs no access to the finds. [labels] only holds finds that can carry a QR code.
 */
data class LabelRequest(
    val labels: List<LabelContent>,
    val format: LabelFormat,
    val includeNote: Boolean,
    /** 0-based first cell to use on a sheet (earlier cells are already used); ignored for single-label stock. */
    val startCell: Int,
    val output: LabelOutputKind,
)

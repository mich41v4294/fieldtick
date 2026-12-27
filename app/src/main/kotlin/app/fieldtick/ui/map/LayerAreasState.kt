package app.fieldtick.ui.map

/** What the per-layer "areas" row of the map layers sheet shows. */
sealed interface AreasRow {
    /** Nothing to offer: the layer has no areas, or it is not loaded (yet). */
    data object None : AreasRow

    /** The layer has [count] areas; [shown] says whether they are drawn. */
    data class Switch(val shown: Boolean, val count: Int) : AreasRow

    /** Areas were left out at import; the user may add them. */
    data object OfferImport : AreasRow

    /** Re-indexing with areas; [progress] 0..1 or null when unknown. */
    data class Importing(val progress: Float?) : AreasRow

    data object Failed : AreasRow

    /** The user asked to import areas but the file has none. */
    data object NoAreas : AreasRow
}

/**
 * Pure state of the areas row.
 *
 * @param importAreas the stored option (areas are part of the loaded layer)
 * @param showAreas the stored option (areas are drawn)
 * @param loaded what the loader reports for the layer; only trusted when it was loaded with the current [importAreas]
 * @param progress progress of a running index build for the layer, if any
 * @param failed the layer (or the option write) failed after the user asked for the import
 * @param importRequested the user tapped "Import areas" in this sheet session
 */
fun areasRow(
    importAreas: Boolean,
    showAreas: Boolean,
    loaded: LoadedAreas?,
    progress: Float?,
    failed: Boolean,
    importRequested: Boolean,
): AreasRow {
    val valid = loaded?.takeIf { it.imported == importAreas }
    if (importRequested) {
        return when {
            failed -> AreasRow.Failed
            valid == null || progress != null -> AreasRow.Importing(progress)
            valid.count == 0 -> AreasRow.NoAreas
            else -> AreasRow.Switch(showAreas, valid.count)
        }
    }
    return when {
        !importAreas -> AreasRow.OfferImport
        valid != null && valid.count > 0 -> AreasRow.Switch(showAreas, valid.count)
        else -> AreasRow.None
    }
}

package app.fieldtick.map

import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.LevelPalette

/**
 * The few fixed colours the map draws itself (plain ARGB, no Compose, so MapLibre layers, canvas schematics and tests read the
 * same values). Three kinds, none of them an alarm level except [DETECTOR_LAST_HEARD]:
 *  - map furniture that follows the familiar map-app convention: the blue position dot and its grey stale variant, the red
 *    north needle;
 *  - feature accents with one meaning each: the peak locator's orange, the coverage sweep blue;
 *  - the detector's last-heard marker, which IS the "connection lost" level colour and therefore comes from [LevelPalette]
 *    (light variant: the marker sits on a light base map or on the schematic, both read as light surfaces).
 * Dose bands and heat layers use [DoseColorScale]/[LevelPalette]; the base-map tile thumbnails are drawn swatches (see
 * `BaseMapPage`), not part of this table.
 */
object MapPalette {
    /** The position dot, accuracy disc and the guide line to a find. */
    const val POSITION: Int = 0xFF1A73E8.toInt()

    /** The position dot while the fix is stale. */
    const val POSITION_STALE: Int = 0xFF80868B.toInt()

    /** The north half of the compass needle. */
    const val NORTH_ARROW: Int = 0xFFD93025.toInt()

    /** The peak locator's area, pins and search rings. */
    const val PEAK: Int = 0xFFE65100.toInt()

    /** The coverage sweep's own track and search area (the user's colour in the legend). */
    const val COVERAGE: Int = 0xFF1565C0.toInt()

    /** Where the detector was last heard: the "connection lost" level colour. */
    val DETECTOR_LAST_HEARD: Int = LevelPalette.color(AlarmLevel.CONNECTION_LOST, LevelPalette.Variant.LIGHT)

    /** `#rrggbb` for MapLibre style expressions. */
    fun hex(argb: Int): String = "#%06x".format(argb and 0xFFFFFF)

    /** [argb] with its alpha channel replaced by [alpha] (0..255). */
    fun withAlpha(argb: Int, alpha: Int): Int = (argb and 0xFFFFFF) or (alpha.coerceIn(0, 255) shl 24)
}

package app.fieldtick.export

import java.util.Locale

/**
 * The one place that turns a band colour (`0xRRGGBB`, see [DoseBand.rgb]) into what each export format
 * writes, so KML, GPX and GeoJSON can never disagree:
 *
 * - [kml]: `aabbggrr` (alpha, blue, green, red; KML 2.2 `<color>`), Google Earth, Google My Maps, Marble, QGIS.
 * - [hex] / [hexNoHash]: `#RRGGBB` (GeoJSON simplestyle `stroke`, `marker-color`) and `RRGGBB`
 *   (`gpx_style:line/color`: OsmAnd, Locus, GPX Studio).
 * - [garmin]: the nearest of Garmin's 16 named `gpxx:DisplayColor` values (Garmin devices, BaseCamp, Garmin Connect).
 */
object TrackColors {
    /** Line width of banded track lines, in pixels (KML `width`, simplestyle `stroke-width`). */
    const val LINE_WIDTH_PX: Int = 4

    /** Colour of find markers (KML icon, simplestyle `marker-color`). */
    const val FIND_RGB: Int = 0xFF0000

    /** `RRGGBB`, upper case. */
    fun hexNoHash(rgb: Int): String = String.format(Locale.ROOT, "%06X", rgb and 0xFFFFFF)

    /** `#RRGGBB`, upper case. */
    fun hex(rgb: Int): String = "#" + hexNoHash(rgb)

    /** KML `aabbggrr`, lower case; [alpha] 0..255. */
    fun kml(rgb: Int, alpha: Int = 0xFF): String {
        val r = (rgb shr 16) and 0xFF
        val g = (rgb shr 8) and 0xFF
        val b = rgb and 0xFF
        return String.format(Locale.ROOT, "%02x%02x%02x%02x", alpha and 0xFF, b, g, r)
    }

    /** The values Garmin's GPX extensions schema (`DisplayColor_t`) allows, with their usual RGB. */
    private val GARMIN: List<Pair<String, Int>> = listOf(
        "Black" to 0x000000, "DarkRed" to 0x800000, "DarkGreen" to 0x008000, "DarkYellow" to 0x808000,
        "DarkBlue" to 0x000080, "DarkMagenta" to 0x800080, "DarkCyan" to 0x008080, "LightGray" to 0xC0C0C0,
        "DarkGray" to 0x808080, "Red" to 0xFF0000, "Green" to 0x00FF00, "Yellow" to 0xFFFF00,
        "Blue" to 0x0000FF, "Magenta" to 0xFF00FF, "Cyan" to 0x00FFFF, "White" to 0xFFFFFF,
    )

    /** Nearest Garmin `DisplayColor` name (squared RGB distance; first listed wins ties). */
    fun garmin(rgb: Int): String {
        val r = (rgb shr 16) and 0xFF
        val g = (rgb shr 8) and 0xFF
        val b = rgb and 0xFF
        return GARMIN.minBy { (_, c) ->
            val dr = r - ((c shr 16) and 0xFF)
            val dg = g - ((c shr 8) and 0xFF)
            val db = b - (c and 0xFF)
            dr * dr + dg * dg + db * db
        }.first
    }
}

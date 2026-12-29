package app.fieldtick.model

/** Packed 0xAARRGGBB colour helpers; the single ARGB to CSS/MapLibre/KML colour string conversion. */
object Argb {
    private const val DIGITS = "0123456789ABCDEF"

    /** `"#RRGGBB"` (upper-case, alpha dropped) for MapLibre expressions, GeoJSON colour properties and exports. */
    fun hex(argb: Int): String {
        val sb = StringBuilder(7).append('#')
        for (shift in intArrayOf(20, 16, 12, 8, 4, 0)) sb.append(DIGITS[(argb ushr shift) and 0xF])
        return sb.toString()
    }
}

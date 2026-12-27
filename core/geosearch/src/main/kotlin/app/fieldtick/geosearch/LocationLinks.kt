package app.fieldtick.geosearch

import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor

/** How coordinates are written when copied or shared as text. */
enum class CoordinateStyle { DECIMAL, DMS, BOTH }

/**
 * Builders for the links and texts "Share location" hands to other apps. Pure and locale independent (dot decimals).
 * Mapy URLs are the documented `https://mapy.com/fnc/v1/...` forms (centre and end are lon,lat, which is easy to get wrong).
 */
object LocationLinks {
    private fun d(v: Double, decimals: Int = 6) = String.format(Locale.ROOT, "%.${decimals}f", v)

    /** `geo:50.1,14.2` or `geo:50.1,14.2?q=50.1,14.2(Label)&z=16` (the label form OsmAnd, Organic Maps, Mapy.cz and GeoShare read). */
    fun geoUri(lat: Double, lon: Double, label: String? = null, zoom: Int? = null): String {
        val clean = label?.replace('(', '[')?.replace(')', ']')?.trim()?.takeIf { it.isNotEmpty() }
        val sb = StringBuilder("geo:").append(d(lat)).append(',').append(d(lon))
        val params = ArrayList<String>()
        if (clean != null) params += "q=${d(lat)},${d(lon)}(${GeoLinks.encode(clean)})"
        if (zoom != null) params += "z=$zoom"
        if (params.isNotEmpty()) sb.append('?').append(params.joinToString("&"))
        return sb.toString()
    }

    /** Google's documented universal link: opens the app, or the web map when it is not installed. */
    fun googleMapsUrl(lat: Double, lon: Double): String = "https://www.google.com/maps/search/?api=1&query=${d(lat)},${d(lon)}"

    /** Google Maps navigation intent URI (Mapy.cz and other navigation apps answer it too); [mode]: d, w, b, l. */
    fun googleNavigationUri(lat: Double, lon: Double, mode: Char? = null): String =
        "google.navigation:q=${d(lat)},${d(lon)}" + (mode?.let { "&mode=$it" } ?: "")

    /** Mapy.com: marker at the point (lon,lat order in the URL). */
    fun mapyUrl(lat: Double, lon: Double, zoom: Int = 16): String =
        "https://mapy.com/fnc/v1/showmap?mapset=outdoor&center=${d(lon)},${d(lat)}&zoom=$zoom&marker=true"

    /** Mapy.com walking route to the point, started in the app (needs the Mapy.cz app of April 2024 or later; older ones show the route). */
    fun mapyRouteUrl(lat: Double, lon: Double): String =
        "https://mapy.com/fnc/v1/route?mapset=outdoor&end=${d(lon)},${d(lat)}&routeType=foot_hiking&navigate=true"

    fun openStreetMapUrl(lat: Double, lon: Double, zoom: Int = 16): String =
        "https://www.openstreetmap.org/?mlat=${d(lat)}&mlon=${d(lon)}#map=$zoom/${d(lat)}/${d(lon)}"

    fun decimal(lat: Double, lon: Double, decimals: Int = 5): String = d(lat, decimals) + ", " + d(lon, decimals)

    /** `50°22′22.4″ N, 12°55′07.0″ E`. */
    fun dms(lat: Double, lon: Double): String = dmsAxis(lat, 'N', 'S') + ", " + dmsAxis(lon, 'E', 'W')

    private fun dmsAxis(v: Double, pos: Char, neg: Char): String {
        val a = abs(v)
        var deg = floor(a).toInt()
        var min = floor((a - deg) * 60).toInt()
        var sec = ((a - deg) * 60 - min) * 60
        // Rounding the seconds to 1 decimal may give 60.0: carry.
        if (String.format(Locale.ROOT, "%.1f", sec) == "60.0") { sec = 0.0; min += 1 }
        if (min == 60) { min = 0; deg += 1 }
        return "$deg\u00b0${String.format(Locale.ROOT, "%02d", min)}\u2032${String.format(Locale.ROOT, "%04.1f", sec)}\u2033 ${if (v < 0) neg else pos}"
    }

    fun coordinates(lat: Double, lon: Double, style: CoordinateStyle, decimals: Int = 5): String = when (style) {
        CoordinateStyle.DECIMAL -> decimal(lat, lon, decimals)
        CoordinateStyle.DMS -> dms(lat, lon)
        CoordinateStyle.BOTH -> decimal(lat, lon, decimals) + "\n" + dms(lat, lon)
    }

    /** The text of "Share as text": name, coordinates and links that open in Google Maps and Mapy.cz (or any app via the geo: link). */
    fun shareText(lat: Double, lon: Double, label: String?, style: CoordinateStyle, decimals: Int = 5): String = buildString {
        label?.trim()?.takeIf { it.isNotEmpty() }?.let { appendLine(it) }
        appendLine(coordinates(lat, lon, style, decimals))
        appendLine("Google Maps: " + googleMapsUrl(lat, lon))
        appendLine("Mapy.com: " + mapyUrl(lat, lon))
        append("OpenStreetMap: " + openStreetMapUrl(lat, lon))
    }
}

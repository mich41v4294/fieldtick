package app.fieldtick.zhava.data

import app.fieldtick.map.GeoBounds
import app.fieldtick.map.GeoMath
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor

/**
 * Every URL of zhavamista.cz the viewer uses. Derived from their public web map
 * (mapa.zhavamista.cz bundle, 2026-12) — see the module README section in PLAN.md.
 *
 * Read-only public endpoints only; no token, no API key is ever sent.
 */
object ZhavaUrls {
    const val SITE = "https://www.zhavamista.cz"
    const val MAP = "https://mapa.zhavamista.cz"
    const val API_PATH = "/api/1.0/all"

    /** Upper bound of route samples per route detail (their own app asks for 4000). */
    const val ROUTE_MAX_POINTS = 2000

    /**
     * Bulk list of public places. Mirrors their default filter (temporary shown, obsolete hidden).
     * No bbox parameter exists: the web map loads the whole list once and clusters client-side.
     */
    fun pointsPath(): String = "$API_PATH/points?flag_temporary=1&flag_obsolete=0"

    fun stationsPath(): String = "$API_PATH/monitorings"

    fun stationHistoryPath(id: Long): String = "$API_PATH/monitoring?id=$id"

    fun pointDetailPath(id: Long): String = "$API_PATH/detailpoint?id=$id"

    fun routeDetailPath(id: Long): String = "$API_PATH/route/$id?compact=1&max_points=$ROUTE_MAX_POINTS"

    fun spectrumPath(id: Long): String = "$API_PATH/specters/$id"

    fun searchPath(q: String): String = "$API_PATH/search?q=${encode(q.trim())}"

    /** Routes intersecting [b] (their "routes in view" query). [b] should be quantised first. */
    fun routesInBoundsPath(b: GeoBounds, limit: Int = 30): String =
        "$API_PATH/routes?bounds=${encode(boundsParam(b))}&routes_only=1&limit=$limit"

    /** `[swLat,swLng],[neLat,neLng]` with 5 decimals, as their web map sends it. */
    fun boundsParam(b: GeoBounds): String =
        String.format(Locale.ROOT, "[%.5f,%.5f],[%.5f,%.5f]", b.south, b.west, b.north, b.east)

    // ---- deep links (open the original) ---------------------------------------------------------

    fun pointPage(id: Long) = "$MAP/point/$id"
    fun routePage(id: Long) = "$MAP/route/$id"
    fun stationPage(id: Long) = "$MAP/monitor/$id"
    fun spectrumPage(id: Long) = "$MAP/specter/$id"
    fun mapAt(lat: Double, lon: Double, zoom: Int = 15) =
        String.format(Locale.ROOT, "%s/?lat=%.6f&lng=%.6f&zoom=%d", MAP, lat, lon, zoom)

    fun pageFor(kind: ZhavaKind, id: Long): String = when (kind) {
        ZhavaKind.POINT -> pointPage(id)
        ZhavaKind.ROUTE -> routePage(id)
        ZhavaKind.STATION -> stationPage(id)
        ZhavaKind.SPECTRUM -> spectrumPage(id)
        ZhavaKind.AREA -> "$MAP/area/$id"
        ZhavaKind.ITEM -> "$MAP/item/$id"
    }

    // ---- media -----------------------------------------------------------------------------------

    /** Relative `/data/…` paths are served from the www host; absolute URLs are kept (https only). */
    fun absolute(pathOrUrl: String?): String? {
        val s = pathOrUrl?.trim().orEmpty()
        if (s.isEmpty() || s.startsWith("blob:") || s.startsWith("data:")) return null
        return when {
            s.startsWith("https://") -> s
            s.startsWith("http://") -> "https://" + s.removePrefix("http://")
            s.startsWith("//") -> "https:$s"
            s.startsWith("/") -> SITE + s
            else -> "$SITE/$s"
        }
    }

    /**
     * Their image server resizes on the fly: `/data/documents/<p>` → `/data/cache/r/w<W>-h<H>/<p>`
     * (sizes seen: 160×120, 320×180, 600×400). Other URLs are returned unchanged.
     */
    fun resized(url: String, w: Int, h: Int): String {
        val i = url.indexOf("/data/documents/")
        if (i >= 0) return url.substring(0, i) + "/data/cache/r/w$w-h$h/" + url.substring(i + "/data/documents/".length)
        // Already a cached size: swap the size segment.
        val m = CACHE_SIZE.find(url) ?: return url
        return url.replaceRange(m.range, "/data/cache/r/w$w-h$h/")
    }

    private val CACHE_SIZE = Regex("/data/cache/r/w\\d+-h\\d+/")

    // ---- bbox quantisation -----------------------------------------------------------------------

    /**
     * Snaps [b] outwards to the web-mercator tile grid at a zoom derived from the view, so that small
     * pans produce the *same* query (cache hit, no request). Returns the snapped box and its key.
     */
    fun quantize(b: GeoBounds, viewZoom: Double): Pair<GeoBounds, String> {
        val z = (floor(viewZoom).toInt() - 1).coerceIn(2, 14)
        val x0 = floor(GeoMath.lonToTileX(b.west, z)).toInt()
        val x1 = ceil(GeoMath.lonToTileX(b.east, z)).toInt()
        val y0 = floor(GeoMath.latToTileY(b.north, z)).toInt()
        val y1 = ceil(GeoMath.latToTileY(b.south, z)).toInt()
        val max = 1 shl z
        val cx0 = x0.coerceIn(0, max)
        val cx1 = x1.coerceIn(0, max)
        val cy0 = y0.coerceIn(0, max)
        val cy1 = y1.coerceIn(0, max)
        val snapped = GeoBounds(
            south = GeoMath.tileYToLat(cy1.toDouble(), z),
            west = GeoMath.tileXToLon(cx0.toDouble(), z),
            north = GeoMath.tileYToLat(cy0.toDouble(), z),
            east = GeoMath.tileXToLon(cx1.toDouble(), z),
        )
        return snapped to "z$z/$cx0-$cx1/$cy0-$cy1"
    }

    private fun encode(s: String): String = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")
}

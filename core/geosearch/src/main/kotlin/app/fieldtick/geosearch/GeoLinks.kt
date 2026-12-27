package app.fieldtick.geosearch

import app.fieldtick.model.coverage.GeoPoint
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale

/** Where a received location came from (shown as "Location from <app>"). */
enum class LinkSource { GEO_URI, GOOGLE_MAPS, MAPY, OPEN_STREET_MAP, OSMAND, PLUS_CODE, COORDINATES, OTHER_MAP }

/** A location found in a link or text: [label] is the place name when the link carried one, [zoom] the map zoom when it did. */
data class ReceivedLocation(
    val lat: Double,
    val lon: Double,
    val label: String? = null,
    val zoom: Double? = null,
    val source: LinkSource,
)

/** What [GeoLinks.parse] made of a shared text or link. */
sealed interface GeoLinkResult {
    data class Found(val location: ReceivedLocation) : GeoLinkResult

    /** A short link (maps.app.goo.gl, mapy.cz/s/...) whose coordinates are only known to the service: resolving it needs the network. */
    data class ShortLink(val url: String, val source: LinkSource) : GeoLinkResult

    /** A map link or `geo:0,0?q=` with a search term and no coordinates. */
    data class Search(val text: String, val source: LinkSource) : GeoLinkResult

    /** Nothing that looks like a location. */
    data object None : GeoLinkResult
}

/**
 * Reads locations out of what other apps hand over: `geo:` URIs (RFC 5870 plus the Android `?q=` / `z=` extensions GeoShare and
 * OsmAnd use), Google Maps, Mapy.cz / Mapy.com, OpenStreetMap, OsmAnd, Apple Maps and Waze links, plain coordinates and Plus
 * codes. Pure string work: nothing here touches the network (short links are returned as [GeoLinkResult.ShortLink]).
 * Coordinate text itself is parsed by [Coordinates], so there is one parser for the search field and for shared links.
 */
object GeoLinks {
    private val url = Regex("(?:https?://|geo:)[^\\s<>\"']+", RegexOption.IGNORE_CASE)
    private val trailing = charArrayOf('.', ',', ';', '!', '?', '\u201d', '\u2019')

    /** [near] completes a short Plus code; a share has no reference, so callers normally pass null. */
    fun parse(raw: String, near: GeoPoint? = null): GeoLinkResult {
        val text = raw.trim()
        if (text.isEmpty()) return GeoLinkResult.None
        // 1. Links, wherever they sit in the shared text ("Place name\nhttps://maps.app.goo.gl/...").
        var search: GeoLinkResult.Search? = null
        var shortLink: GeoLinkResult.ShortLink? = null
        for (m in url.findAll(text)) {
            when (val r = parseUrl(trimProse(m.value))) {
                is GeoLinkResult.Found -> return withSharedName(r, text, m.range)
                is GeoLinkResult.ShortLink -> if (shortLink == null) shortLink = r
                is GeoLinkResult.Search -> if (search == null) search = r
                GeoLinkResult.None -> {}
            }
        }
        shortLink?.let { return it }
        // 2. The whole text, then each line, as coordinates / a Plus code.
        coordinates(text, near)?.let { return GeoLinkResult.Found(it) }
        for (line in text.lines()) {
            val l = line.trim()
            if (l.isEmpty() || l == text) continue
            coordinates(l, near)?.let { return GeoLinkResult.Found(it) }
        }
        return search ?: GeoLinkResult.None
    }

    /** Drops sentence punctuation stuck to a link; a closing bracket only when it has no opening partner inside the link (labels use them). */
    private fun trimProse(link: String): String {
        var s = link.trimEnd(*trailing)
        while (s.endsWith(')') && s.count { it == ')' } > s.count { it == '(' }) s = s.dropLast(1).trimEnd(*trailing)
        while (s.endsWith(']') && s.count { it == ']' } > s.count { it == '[' }) s = s.dropLast(1).trimEnd(*trailing)
        return s
    }

    /** A single URL or `geo:` URI. */
    fun parseUrl(link: String): GeoLinkResult {
        val s = link.trim()
        if (s.startsWith("geo:", ignoreCase = true)) return parseGeo(s)
        val u = splitUrl(s) ?: return GeoLinkResult.None
        val host = u.host.removePrefix("www.")
        return when {
            isShortLink(host, u.path) -> GeoLinkResult.ShortLink(s, shortSource(host))
            isGoogleMaps(host, u.path) -> parseGoogle(u)
            isMapy(host) -> parseMapy(u)
            host == "openstreetmap.org" || host == "osm.org" -> parseOsm(u)
            host == "osmand.net" || host.endsWith(".osmand.net") -> parseOsmAnd(u)
            host == "maps.apple.com" || host == "maps.apple" -> parseGenericLl(u, LinkSource.OTHER_MAP)
            host == "waze.com" || host.endsWith(".waze.com") -> parseGenericLl(u, LinkSource.OTHER_MAP)
            else -> GeoLinkResult.None
        }
    }

    /** True for links whose coordinates only the service knows (needs [ShortLinkResolver]). */
    fun isShortLink(host: String, path: String): Boolean {
        val h = host.removePrefix("www.").lowercase(Locale.ROOT)
        return when {
            h == "maps.app.goo.gl" -> true
            h == "goo.gl" || h == "app.goo.gl" -> path.startsWith("/maps")
            h == "g.co" -> path.startsWith("/kgs")
            (h == "mapy.cz" || h == "mapy.com" || h.endsWith(".mapy.cz") || h.endsWith(".mapy.com")) -> Regex("^(?:/[a-z]{2})?/s/[^/]+/?$").matches(path)
            h == "osm.org" || h == "openstreetmap.org" -> path.startsWith("/go/")
            else -> false
        }
    }

    private fun shortSource(host: String) = when {
        host.contains("mapy.") -> LinkSource.MAPY
        host.contains("osm") || host.contains("openstreetmap") -> LinkSource.OPEN_STREET_MAP
        else -> LinkSource.GOOGLE_MAPS
    }

    // ---- geo: ----------------------------------------------------------------------------------------------------------

    private fun parseGeo(s: String): GeoLinkResult {
        val rest = s.substring(4).removePrefix("//")
        val base = rest.substringBefore('?').substringBefore('#')
        val query = parseQuery(rest.substringAfter('?', "").substringBefore('#'))
        val parts = base.substringBefore(';').split(',')
        val lat = parts.getOrNull(0)?.trim()?.toDoubleOrNull()
        val lon = parts.getOrNull(1)?.trim()?.toDoubleOrNull()
        val zoom = query["z"]?.toDoubleOrNull()
        val q = query["q"]
        val qPoint = q?.let { qCoordinates(it) }
        val atZero = lat == 0.0 && lon == 0.0
        if (lat == null || lon == null) {
            // "geo:?q=lat,lon(label)" or "geo:?q=place"
            return when {
                qPoint != null -> found(qPoint.first, qPoint.second, qPoint.third, zoom, LinkSource.GEO_URI)
                !q.isNullOrBlank() -> GeoLinkResult.Search(q.trim(), LinkSource.GEO_URI)
                else -> GeoLinkResult.None
            }
        }
        if (GeoPoint(lat, lon).isValid.not()) return GeoLinkResult.None
        if (atZero) {
            // geo:0,0?q=lat,lon(label) is how many apps encode a pin; geo:0,0?q=text is a search near the user.
            if (qPoint != null) return found(qPoint.first, qPoint.second, qPoint.third, zoom, LinkSource.GEO_URI)
            if (!q.isNullOrBlank()) return GeoLinkResult.Search(q.trim(), LinkSource.GEO_URI)
        }
        // geo:lat,lon?q=Label : a label for the point; geo:lat,lon?q=lat,lon(Label) : the same point with its label.
        val label = qPoint?.third ?: q?.takeIf { it.isNotBlank() && qPoint == null }?.let { labelOf(it) }
        return found(lat, lon, label, zoom, LinkSource.GEO_URI)
    }

    /** "50.1,14.2(Label)" -> (50.1, 14.2, Label); a q that is not coordinates -> null. */
    private fun qCoordinates(q: String): Triple<Double, Double, String?>? {
        val label = Regex("\\((.*)\\)\\s*$").find(q)?.groupValues?.get(1)?.trim()?.ifEmpty { null }
        val pair = q.replace(Regex("\\(.*\\)\\s*$"), "").trim()
        val p = Coordinates.parse(pair) ?: return null
        return Triple(p.lat, p.lon, label)
    }

    private fun labelOf(q: String): String? = q.replace(Regex("\\(.*\\)\\s*$"), "").trim().ifEmpty { null }

    // ---- Google Maps ---------------------------------------------------------------------------------------------------

    private fun isGoogleMaps(host: String, path: String): Boolean {
        if (host == "maps.google.com" || Regex("^maps\\.google\\.[a-z.]+$").matches(host)) return true
        // google.<tld>/maps..., also google.co.uk, google.com.au
        return Regex("^google\\.[a-z]{2,3}(?:\\.[a-z]{2})?$").matches(host) && (path.startsWith("/maps") || path.startsWith("/local"))
    }

    private val googlePin = Regex("!3d(-?\\d{1,3}(?:\\.\\d+)?)!4d(-?\\d{1,3}(?:\\.\\d+)?)")
    private val googleViewport = Regex("@(-?\\d{1,3}(?:\\.\\d+)?),(-?\\d{1,3}(?:\\.\\d+)?)(?:,([\\d.]+)([zmat]))?")
    private val latLonSegment = Regex("^\\+?(-?\\d{1,3}(?:\\.\\d+)?)\\s*,\\s*\\+?(-?\\d{1,3}(?:\\.\\d+)?)$")

    private fun parseGoogle(u: Url): GeoLinkResult {
        val src = LinkSource.GOOGLE_MAPS
        val pathDecoded = decodePath(u.path)
        val segs = pathDecoded.split('/').filter { it.isNotEmpty() }
        val placeName = segs.indexOf("place").takeIf { it >= 0 }?.let { segs.getOrNull(it + 1) }
            ?.takeIf { !it.startsWith("@") && latLonSegment.matchEntire(it) == null }?.replace('+', ' ')?.trim()?.ifEmpty { null }
        val zoomParam = u.query["z"]?.toDoubleOrNull()
        val zoomFromAt = googleViewport.find(pathDecoded)?.let { m -> m.groupValues[3].takeIf { m.groupValues[4] == "z" }?.toDoubleOrNull() }
        val zoom = zoomFromAt ?: zoomParam
        // 1. The exact pin of a place (data=!3dLAT!4dLON) beats the viewport centre (@lat,lon), which is just where the map was.
        val dataBlob = u.path + (u.query["data"]?.let { "!$it" }.orEmpty())
        googlePin.find(dataBlob)?.let { m -> pointOrNull(m.groupValues[1], m.groupValues[2])?.let { return found(it.lat, it.lon, placeName, zoom, src) } }
        // 2. Query parameters.
        for (key in listOf("q", "query", "destination", "daddr", "ll", "center", "viewpoint", "saddr")) {
            val v = u.query[key] ?: continue
            val t = qCoordinates(v)
            if (t != null) return found(t.first, t.second, t.third ?: placeName, zoom, src)
        }
        // 3. A coordinate path segment: /maps/search/50.1,14.2, /maps/dir//50.1,14.2/, /maps/place/50.1,14.2
        for (seg in segs.asReversed()) {
            val m = latLonSegment.matchEntire(seg) ?: continue
            pointOrNull(m.groupValues[1], m.groupValues[2])?.let { return found(it.lat, it.lon, placeName, zoom, src) }
        }
        // 4. The viewport centre.
        googleViewport.find(pathDecoded)?.let { m -> pointOrNull(m.groupValues[1], m.groupValues[2])?.let { return found(it.lat, it.lon, placeName, zoom, src) } }
        // 5. Only a text query: a search.
        for (key in listOf("q", "query", "destination", "daddr")) {
            u.query[key]?.takeIf { it.isNotBlank() }?.let { return GeoLinkResult.Search(it.trim(), src) }
        }
        val searchSeg = segs.indexOf("search").takeIf { it >= 0 }?.let { segs.getOrNull(it + 1) }
        if (!searchSeg.isNullOrBlank() && !searchSeg.startsWith("@")) return GeoLinkResult.Search(searchSeg.replace('+', ' ').trim(), src)
        if (placeName != null) return GeoLinkResult.Search(placeName, src)
        return GeoLinkResult.None
    }

    // ---- Mapy.cz / Mapy.com --------------------------------------------------------------------------------------------

    private fun isMapy(host: String) = host == "mapy.cz" || host == "mapy.com" || host.endsWith(".mapy.cz") || host.endsWith(".mapy.com")

    /**
     * Mapy URLs order the axes lon-then-lat everywhere: `x` is the LONGITUDE and `y` the LATITUDE, `id=lon,lat`,
     * `center=lon,lat` (documented showmap), `start/end=lon,lat` (documented route). Never lat,lon.
     */
    private fun parseMapy(u: Url): GeoLinkResult {
        val src = LinkSource.MAPY
        val zoom = (u.query["z"] ?: u.query["zoom"])?.toDoubleOrNull()
        val q = u.query
        // The selected place: source=coor&id=lon,lat (other sources, e.g. source=base, carry an opaque id).
        if (q["source"] == "coor") q["id"]?.let { lonLat(it) }?.let { return found(it.lat, it.lon, null, zoom, src) }
        for (key in listOf("center", "end", "start")) q[key]?.let { lonLat(it.substringBefore(';')) }?.let { return found(it.lat, it.lon, null, zoom, src) }
        val x = q["x"]?.toDoubleOrNull()
        val y = q["y"]?.toDoubleOrNull()
        if (x != null && y != null) GeoPoint(lat = y, lon = x).takeIf { it.isValid }?.let { return found(it.lat, it.lon, null, zoom, src) }
        q["q"]?.takeIf { it.isNotBlank() }?.let { return GeoLinkResult.Search(it.trim(), src) }
        return GeoLinkResult.None
    }

    private fun lonLat(s: String): GeoPoint? {
        val parts = s.split(',')
        if (parts.size != 2) return null
        val lon = parts[0].trim().toDoubleOrNull() ?: return null
        val lat = parts[1].trim().toDoubleOrNull() ?: return null
        return GeoPoint(lat, lon).takeIf { it.isValid }
    }

    // ---- OpenStreetMap / OsmAnd / Apple / Waze --------------------------------------------------------------------------

    private val osmMap = Regex("map=(\\d{1,2}(?:\\.\\d+)?)/(-?\\d{1,3}(?:\\.\\d+)?)/(-?\\d{1,3}(?:\\.\\d+)?)")

    private fun parseOsm(u: Url): GeoLinkResult {
        val src = LinkSource.OPEN_STREET_MAP
        val frag = osmMap.find(u.fragment)
        val zoom = frag?.groupValues?.get(1)?.toDoubleOrNull() ?: u.query["zoom"]?.toDoubleOrNull()
        val mlat = u.query["mlat"]?.toDoubleOrNull()
        val mlon = u.query["mlon"]?.toDoubleOrNull()
        if (mlat != null && mlon != null) GeoPoint(mlat, mlon).takeIf { it.isValid }?.let { return found(it.lat, it.lon, null, zoom, src) }
        if (frag != null) pointOrNull(frag.groupValues[2], frag.groupValues[3])?.let { return found(it.lat, it.lon, null, zoom, src) }
        val lat = u.query["lat"]?.toDoubleOrNull()
        val lon = u.query["lon"]?.toDoubleOrNull()
        if (lat != null && lon != null) GeoPoint(lat, lon).takeIf { it.isValid }?.let { return found(it.lat, it.lon, null, zoom, src) }
        u.query["query"]?.takeIf { it.isNotBlank() }?.let { q -> Coordinates.parse(q)?.let { return found(it.lat, it.lon, null, zoom, src) } ?: return GeoLinkResult.Search(q.trim(), src) }
        return GeoLinkResult.None
    }

    private fun parseOsmAnd(u: Url): GeoLinkResult {
        val src = LinkSource.OSMAND
        // https://osmand.net/map?pin=lat,lon#zoom/lat/lon
        u.query["pin"]?.let { Coordinates.parse(it) }?.let { return found(it.lat, it.lon, null, null, src) }
        val m = Regex("(\\d{1,2})/(-?\\d{1,3}(?:\\.\\d+)?)/(-?\\d{1,3}(?:\\.\\d+)?)").find(u.fragment)
        if (m != null) pointOrNull(m.groupValues[2], m.groupValues[3])?.let { return found(it.lat, it.lon, null, m.groupValues[1].toDoubleOrNull(), src) }
        return GeoLinkResult.None
    }

    private fun parseGenericLl(u: Url, src: LinkSource): GeoLinkResult {
        for (key in listOf("ll", "daddr", "q", "sll", "coordinate")) {
            u.query[key]?.let { Coordinates.parse(it) }?.let { return found(it.lat, it.lon, u.query["name"], u.query["z"]?.toDoubleOrNull(), src) }
        }
        u.query["lat"]?.toDoubleOrNull()?.let { lat -> u.query["lon"]?.toDoubleOrNull()?.let { lon -> GeoPoint(lat, lon).takeIf { it.isValid }?.let { p -> return found(p.lat, p.lon, null, null, src) } } }
        u.query["q"]?.takeIf { it.isNotBlank() }?.let { return GeoLinkResult.Search(it.trim(), src) }
        return GeoLinkResult.None
    }

    // ---- plain text ----------------------------------------------------------------------------------------------------

    private fun coordinates(s: String, near: GeoPoint?): ReceivedLocation? {
        val p = Coordinates.parse(s, near) ?: return null
        val src = if (PlusCodes.parse(s, near) != null && Coordinates.parse(s.replace('+', ' '), near) == null) LinkSource.PLUS_CODE else LinkSource.COORDINATES
        return ReceivedLocation(p.lat, p.lon, source = src)
    }

    // ---- helpers -------------------------------------------------------------------------------------------------------

    private fun found(lat: Double, lon: Double, label: String?, zoom: Double?, src: LinkSource): GeoLinkResult =
        GeoLinkResult.Found(ReceivedLocation(lat, lon, label?.trim()?.ifEmpty { null }, zoom?.takeIf { it in 0.0..24.0 }, src))

    /** A shared text often has the place name on the line before the link ("Café X\nhttps://maps.app.goo.gl/..."); use it when the link had none. */
    private fun withSharedName(r: GeoLinkResult.Found, text: String, linkRange: IntRange): GeoLinkResult.Found {
        if (r.location.label != null) return r
        val before = text.substring(0, linkRange.first).lines().map { it.trim() }.lastOrNull { it.isNotEmpty() }
        return if (before != null && before.length <= 120 && Coordinates.parse(before) == null) r.copy(location = r.location.copy(label = before.trimEnd(':', '-', '\u2013', '\u2014', ' ').ifEmpty { null })) else r
    }

    private fun pointOrNull(lat: String, lon: String): GeoPoint? {
        val la = lat.toDoubleOrNull() ?: return null
        val lo = lon.toDoubleOrNull() ?: return null
        return GeoPoint(la, lo).takeIf { it.isValid }
    }

    private class Url(val host: String, val path: String, val query: Map<String, String>, val fragment: String)

    private fun splitUrl(s: String): Url? {
        val m = Regex("^https?://([^/?#]+)([^?#]*)(?:\\?([^#]*))?(?:#(.*))?$", RegexOption.IGNORE_CASE).matchEntire(s) ?: return null
        val host = m.groupValues[1].substringAfterLast('@').substringBefore(':').lowercase(Locale.ROOT)
        return Url(host, m.groupValues[2], parseQuery(m.groupValues[3]), m.groupValues[4])
    }

    private fun parseQuery(q: String): Map<String, String> {
        if (q.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (pair in q.split('&')) {
            if (pair.isEmpty()) continue
            val k = decode(pair.substringBefore('='))
            val v = decode(pair.substringAfter('=', ""))
            out.putIfAbsent(k.lowercase(Locale.ROOT), v)
        }
        return out
    }

    private fun decode(s: String): String = try {
        URLDecoder.decode(s, "UTF-8")
    } catch (_: IllegalArgumentException) {
        s
    }

    /** Path segments: "+" is a space in Google place names, "%2B" stays a plus. */
    private fun decodePath(p: String): String = try {
        URLDecoder.decode(p.replace("+", "%2B"), "UTF-8")
    } catch (_: IllegalArgumentException) {
        p
    }

    internal fun encode(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
}

package app.fieldtick.community.data

import app.fieldtick.map.GeoBounds
import app.fieldtick.map.GeoJsonBuilder
import app.fieldtick.map.GeoMath
import app.fieldtick.map.LatLon
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot

/**
 * Pure geometry of community [CommunityArea]s: point-in-polygon with holes, distance to an area,
 * label point, size, bounds queries (map view, offline packs) and the GeoJSON the map draws.
 * Everything is local; no request is ever made here.
 */
object CommunityAreas {
    const val P_ID = "id"
    const val P_NAME = "name"
    const val P_SELECTED = "selected"
    const val P_KIND = "k"
    const val KIND_AREA = "a"

    /** Even-odd rule over all rings, so a ring inside the outer one is a hole. Box test first. */
    fun contains(area: CommunityArea, p: LatLon): Boolean {
        if (!p.isValid || p !in area.bounds) return false
        var inside = false
        for (ring in area.rings) {
            if (ringContains(ring, p)) inside = !inside
        }
        return inside
    }

    private fun ringContains(ring: List<LatLon>, p: LatLon): Boolean {
        var inside = false
        var j = ring.size - 1
        for (i in ring.indices) {
            val a = ring[i]
            val b = ring[j]
            if ((a.lat > p.lat) != (b.lat > p.lat) &&
                p.lon < (b.lon - a.lon) * (p.lat - a.lat) / (b.lat - a.lat) + a.lon
            ) {
                inside = !inside
            }
            j = i
        }
        return inside
    }

    /** Metres from [p] to the area: 0 inside (holes count as outside), else to the nearest edge. */
    fun distanceM(area: CommunityArea, p: LatLon): Double {
        if (contains(area, p)) return 0.0
        val mLon = GeoMath.metersPerDegLon(p.lat)
        val mLat = GeoMath.METERS_PER_DEG_LAT
        var best = Double.MAX_VALUE
        for (ring in area.rings) {
            var j = ring.size - 1
            for (i in ring.indices) {
                val a = ring[j]
                val b = ring[i]
                best = minOf(best, segmentDistance((a.lon - p.lon) * mLon, (a.lat - p.lat) * mLat, (b.lon - p.lon) * mLon, (b.lat - p.lat) * mLat))
                j = i
            }
        }
        return best
    }

    /** Distance from the origin to the segment (ax,ay)-(bx,by). */
    private fun segmentDistance(ax: Double, ay: Double, bx: Double, by: Double): Double {
        val dx = bx - ax
        val dy = by - ay
        val len2 = dx * dx + dy * dy
        val t = if (len2 <= 0.0) 0.0 else (-(ax * dx + ay * dy) / len2).coerceIn(0.0, 1.0)
        return hypot(ax + t * dx, ay + t * dy)
    }

    /** Area in m² (outer ring minus holes), flat-earth around the area's centre. */
    fun areaM2(area: CommunityArea): Double {
        val lat0 = area.bounds.center.lat
        val mLon = GeoMath.metersPerDegLon(lat0)
        val mLat = GeoMath.METERS_PER_DEG_LAT
        fun ringArea(r: List<LatLon>): Double {
            var s = 0.0
            var j = r.size - 1
            for (i in r.indices) {
                s += (r[j].lon * mLon) * (r[i].lat * mLat) - (r[i].lon * mLon) * (r[j].lat * mLat)
                j = i
            }
            return abs(s) / 2.0
        }
        val outer = ringArea(area.rings.first())
        val holes = area.rings.drop(1).sumOf(::ringArea)
        return (outer - holes).coerceAtLeast(0.0)
    }

    /** A point inside the area for its label and "fly to": the centroid, or a scan-line midpoint when that falls outside. */
    fun labelPoint(area: CommunityArea): LatLon {
        val ring = area.outer
        var a2 = 0.0
        var cx = 0.0
        var cy = 0.0
        val c0 = area.bounds.center
        val k = cos(Math.toRadians(c0.lat))
        var j = ring.size - 1
        for (i in ring.indices) {
            val x0 = (ring[j].lon - c0.lon) * k
            val y0 = ring[j].lat - c0.lat
            val x1 = (ring[i].lon - c0.lon) * k
            val y1 = ring[i].lat - c0.lat
            val cross = x0 * y1 - x1 * y0
            a2 += cross
            cx += (x0 + x1) * cross
            cy += (y0 + y1) * cross
            j = i
        }
        if (abs(a2) > 1e-18) {
            val c = LatLon(c0.lat + cy / (3 * a2), c0.lon + cx / (3 * a2) / k)
            if (contains(area, c)) return c
        }
        // Concave shape: widest horizontal span through the middle latitude.
        val lat = c0.lat
        val xs = ArrayList<Double>()
        for (r in area.rings) {
            var q = r.size - 1
            for (i in r.indices) {
                val a = r[q]
                val b = r[i]
                if ((a.lat > lat) != (b.lat > lat)) xs += (b.lon - a.lon) * (lat - a.lat) / (b.lat - a.lat) + a.lon
                q = i
            }
        }
        xs.sort()
        var bestSpan = -1.0
        var mid = c0.lon
        var i = 0
        while (i + 1 < xs.size) {
            if (xs[i + 1] - xs[i] > bestSpan) { bestSpan = xs[i + 1] - xs[i]; mid = (xs[i] + xs[i + 1]) / 2 }
            i += 2
        }
        return LatLon(lat, mid).takeIf { contains(area, it) } ?: area.outer.first()
    }

    /** Areas whose box meets [bounds] (cheap pre-filter, e.g. for an offline pack's region). */
    fun intersecting(areas: List<CommunityArea>, bounds: GeoBounds): List<CommunityArea> =
        areas.filter { it.bounds.intersects(bounds) }

    /** Places of [points] that lie inside [area], closest to the centre first. */
    fun placesInside(area: CommunityArea, points: List<CommunityPoint>): List<CommunityPoint> {
        val box = area.bounds
        val centre = labelPoint(area)
        return points.asSequence()
            .filter { LatLon(it.lat, it.lon) in box && contains(area, LatLon(it.lat, it.lon)) }
            .sortedBy { GeoMath.distanceMeters(centre.lat, centre.lon, it.lat, it.lon) }
            .toList()
    }

    /** Smallest area first, so the innermost of nested areas is hit first. */
    fun hitTest(areas: List<CommunityArea>, p: LatLon): List<CommunityArea> =
        areas.filter { contains(it, p) }.sortedBy { areaM2(it) }

    private fun closed(ring: List<LatLon>): List<LatLon> = if (ring.first() == ring.last()) ring else ring + ring.first()

    /** Polygons for the fill and outline layers (rings closed here; open rings are the model's invariant). */
    fun polygonsGeoJson(areas: List<CommunityArea>, selectedId: Long?): String {
        val b = GeoJsonBuilder(areas.sumOf { a -> a.rings.sumOf { it.size } } * 34 + 64)
        for (a in areas) {
            b.polygonRings(a.rings.map(::closed), mapOf(P_ID to a.id, P_KIND to KIND_AREA, P_NAME to a.name, P_SELECTED to (a.id == selectedId)))
        }
        return b.build()
    }

    /** One label point per area. */
    fun labelsGeoJson(areas: List<CommunityArea>): String {
        val b = GeoJsonBuilder(areas.size * 90 + 64)
        for (a in areas) {
            val p = labelPoint(a)
            b.point(p.lat, p.lon, mapOf(P_ID to a.id, P_KIND to KIND_AREA, P_NAME to a.name))
        }
        return b.build()
    }

    /** Name match, case/diacritics-insensitive (fold supplied by the caller), or by id ("#12"). */
    fun matches(area: CommunityArea, foldedQuery: String, fold: (String) -> String, idQuery: Long?): Boolean =
        area.id == idQuery || fold(area.name).contains(foldedQuery)
}

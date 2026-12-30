package app.fieldtick.model.coverage

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/** A WGS84 position. The canonical type lives in `:core:geo`; this alias keeps the coverage and sweep code unchanged. */
typealias GeoPoint = app.fieldtick.geo.GeoPoint

/** A polygon: an outer ring and holes. Rings are implicitly closed (a repeated first point is tolerated). */
data class GeoPolygon(val outer: List<GeoPoint>, val holes: List<List<GeoPoint>> = emptyList()) {
    /** Rings without a closing duplicate; [outer] first. */
    internal fun openRings(): List<List<GeoPoint>> = (listOf(outer) + holes).map(::dropClosing)

    val isUsable: Boolean
        get() = dropClosing(outer).size >= 3 && outer.all { it.isValid }

    private fun dropClosing(ring: List<GeoPoint>): List<GeoPoint> =
        if (ring.size >= 2 && ring.first() == ring.last()) ring.dropLast(1) else ring
}

/**
 * Local flat-earth metre plane around an origin (x east, y north); the maths lives in `:core:geo`
 * ([app.fieldtick.geo.LocalProjection]). This wrapper keeps the coverage API (`toPoint`, [Pt], the companion helpers).
 */
class LocalProjection(val originLat: Double, val originLon: Double) {
    private val g = app.fieldtick.geo.LocalProjection(originLat, originLon)

    fun x(lon: Double): Double = g.x(lon)
    fun y(lat: Double): Double = g.y(lat)

    fun lon(x: Double): Double = g.lon(x)
    fun lat(y: Double): Double = g.lat(y)

    fun toPoint(p: GeoPoint) = Pt(x(p.lon), y(p.lat))
    fun toGeo(p: Pt) = GeoPoint(lat(p.y), lon(p.x))

    data class Pt(val x: Double, val y: Double)

    companion object {
        /** Metres per degree of latitude on the mean-radius sphere (6 371 008.8 m). */
        const val METERS_PER_DEG = app.fieldtick.geo.Geo.METERS_PER_DEG_LAT

        fun wrapLonDelta(d: Double): Double = app.fieldtick.geo.Geo.wrapLonDelta(d)

        fun wrapLon(lon: Double): Double = app.fieldtick.geo.Geo.wrapLon(lon)

        /** Local projection centred on the bounding box of [points] (longitudes taken relative to the first point). */
        fun around(points: List<GeoPoint>): LocalProjection {
            val c = app.fieldtick.geo.LocalProjection.around(points)
            return LocalProjection(c.originLat, c.originLon)
        }
    }
}

/** Distances and bearings on the sphere (haversine); independent of the map module. */
object Geo {
    fun distanceM(a: GeoPoint, b: GeoPoint): Double = app.fieldtick.geo.Geo.distanceM(a, b)

    fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double =
        app.fieldtick.geo.Geo.distanceM(lat1, lon1, lat2, lon2)

    /** Initial great-circle bearing from [a] to [b], degrees clockwise from true north in [0, 360). */
    fun bearingDeg(a: GeoPoint, b: GeoPoint): Double = app.fieldtick.geo.Geo.bearingDeg(a, b)

    /** Signed smallest angle from [reference] to [target], (-180, 180], positive = clockwise (to the right). */
    fun relativeDeg(target: Double, reference: Double): Double {
        var d = (target - reference) % 360.0
        if (d > 180.0) d -= 360.0
        if (d <= -180.0) d += 360.0
        return d
    }

    fun destination(from: GeoPoint, bearingDeg: Double, distanceM: Double): GeoPoint =
        app.fieldtick.geo.Geo.destination(from, bearingDeg, distanceM)

    /** Whether [p] lies inside [polygon] (even-odd across the outer ring and the holes), in a local metre plane. */
    fun contains(polygon: GeoPolygon, p: GeoPoint): Boolean {
        val rings = polygon.openRings()
        if (rings.first().size < 3) return false
        val proj = LocalProjection(p.lat, p.lon)
        var inside = false
        for (ring in rings) {
            val pts = ring.map(proj::toPoint)
            var j = pts.size - 1
            for (i in pts.indices) {
                val a = pts[i]
                val b = pts[j]
                // The query point is the origin (0, 0).
                if ((a.y > 0.0) != (b.y > 0.0)) {
                    val xAt = a.x + (0.0 - a.y) / (b.y - a.y) * (b.x - a.x)
                    if (0.0 < xAt) inside = !inside
                }
                j = i
            }
        }
        return inside
    }

    /** Polygon area in square metres (outer minus holes), by the shoelace formula in a local plane. */
    fun areaM2(polygon: GeoPolygon): Double {
        val rings = polygon.openRings()
        if (rings.first().size < 3) return 0.0
        val proj = LocalProjection.around(rings.first())
        fun shoelace(ring: List<GeoPoint>): Double {
            val pts = ring.map(proj::toPoint)
            var s = 0.0
            var j = pts.size - 1
            for (i in pts.indices) {
                s += pts[j].x * pts[i].y - pts[i].x * pts[j].y
                j = i
            }
            return abs(s) / 2
        }
        return (shoelace(rings.first()) - rings.drop(1).sumOf(::shoelace)).coerceAtLeast(0.0)
    }

    /** Distance from [p] to the segment [a]-[b] in metres, and the position along it in [0, 1]. */
    fun distanceToSegment(p: GeoPoint, a: GeoPoint, b: GeoPoint): SegmentFix {
        val proj = LocalProjection(a.lat, a.lon)
        val pa = Pt0
        val pb = proj.toPoint(b)
        val pp = proj.toPoint(p)
        val dx = pb.x - pa.x
        val dy = pb.y - pa.y
        val len2 = dx * dx + dy * dy
        val t = if (len2 <= 1e-9) 0.0 else (((pp.x - pa.x) * dx + (pp.y - pa.y) * dy) / len2).coerceIn(0.0, 1.0)
        val cx = pa.x + t * dx
        val cy = pa.y + t * dy
        // Which side of the a->b direction the point lies on (positive = right of travel).
        val cross = dx * (pp.y - pa.y) - dy * (pp.x - pa.x)
        val side = if (len2 <= 1e-9) 0.0 else -cross / sqrt(len2)
        return SegmentFix(hypot(pp.x - cx, pp.y - cy), t, side, sqrt(len2))
    }

    private val Pt0 = LocalProjection.Pt(0.0, 0.0)

    /**
     * @property distanceM distance from the point to the nearest point of the segment
     * @property along position of that nearest point, 0 at the start and 1 at the end
     * @property signedOffsetM signed perpendicular offset, positive when the point is to the right of the direction of travel
     * @property lengthM length of the segment
     */
    data class SegmentFix(val distanceM: Double, val along: Double, val signedOffsetM: Double, val lengthM: Double)

}

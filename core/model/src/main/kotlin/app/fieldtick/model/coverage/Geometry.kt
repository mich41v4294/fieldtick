package app.fieldtick.model.coverage

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/** A WGS84 position. Pure model type of the coverage and sweep code (no Android, no map engine). */
data class GeoPoint(val lat: Double, val lon: Double) {
    val isValid: Boolean
        get() = lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0
}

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
 * Local flat-earth metre plane around an origin (x east, y north). Longitude differences are wrapped into
 * [-180, 180) so a polygon or a walk across the antimeridian stays contiguous. Accurate to well under a metre per
 * kilometre, which is what a prospecting area needs; it is not a general-purpose projection.
 */
class LocalProjection(val originLat: Double, val originLon: Double) {
    private val mPerLon = METERS_PER_DEG * cos(Math.toRadians(originLat)).coerceAtLeast(1e-6)

    fun x(lon: Double): Double = wrapLonDelta(lon - originLon) * mPerLon
    fun y(lat: Double): Double = (lat - originLat) * METERS_PER_DEG

    fun lon(x: Double): Double = wrapLon(originLon + x / mPerLon)
    fun lat(y: Double): Double = (originLat + y / METERS_PER_DEG).coerceIn(-90.0, 90.0)

    fun toPoint(p: GeoPoint) = Pt(x(p.lon), y(p.lat))
    fun toGeo(p: Pt) = GeoPoint(lat(p.y), lon(p.x))

    data class Pt(val x: Double, val y: Double)

    companion object {
        /** Metres per degree of latitude on the mean-radius sphere (6 371 008.8 m). */
        const val METERS_PER_DEG = 111_195.0

        fun wrapLonDelta(d: Double): Double {
            var v = d % 360.0
            if (v >= 180.0) v -= 360.0
            if (v < -180.0) v += 360.0
            return v
        }

        fun wrapLon(lon: Double): Double = wrapLonDelta(lon)

        /** Local projection centred on the bounding box of [points] (longitudes taken relative to the first point). */
        fun around(points: List<GeoPoint>): LocalProjection {
            require(points.isNotEmpty())
            val lon0 = points.first().lon
            var minLat = Double.MAX_VALUE
            var maxLat = -Double.MAX_VALUE
            var minD = Double.MAX_VALUE
            var maxD = -Double.MAX_VALUE
            for (p in points) {
                minLat = minOf(minLat, p.lat)
                maxLat = maxOf(maxLat, p.lat)
                val d = wrapLonDelta(p.lon - lon0)
                minD = minOf(minD, d)
                maxD = maxOf(maxD, d)
            }
            return LocalProjection((minLat + maxLat) / 2, wrapLon(lon0 + (minD + maxD) / 2))
        }
    }
}

/** Distances and bearings on the sphere (haversine); independent of the map module. */
object Geo {
    private const val R = 6_371_008.8

    fun distanceM(a: GeoPoint, b: GeoPoint): Double = distanceM(a.lat, a.lon, b.lat, b.lon)

    fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = Math.toRadians(lat1)
        val p2 = Math.toRadians(lat2)
        val dp = p2 - p1
        val dl = Math.toRadians(LocalProjection.wrapLonDelta(lon2 - lon1))
        val h = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
        return 2 * R * atan2(sqrt(h), sqrt(1 - h))
    }

    /** Initial great-circle bearing from [a] to [b], degrees clockwise from true north in [0, 360). */
    fun bearingDeg(a: GeoPoint, b: GeoPoint): Double {
        val p1 = Math.toRadians(a.lat)
        val p2 = Math.toRadians(b.lat)
        val dl = Math.toRadians(LocalProjection.wrapLonDelta(b.lon - a.lon))
        val y = sin(dl) * cos(p2)
        val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
        return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
    }

    /** Signed smallest angle from [reference] to [target], (-180, 180], positive = clockwise (to the right). */
    fun relativeDeg(target: Double, reference: Double): Double {
        var d = (target - reference) % 360.0
        if (d > 180.0) d -= 360.0
        if (d <= -180.0) d += 360.0
        return d
    }

    fun destination(from: GeoPoint, bearingDeg: Double, distanceM: Double): GeoPoint {
        val br = Math.toRadians(bearingDeg)
        val d = distanceM / R
        val p1 = Math.toRadians(from.lat)
        val l1 = Math.toRadians(from.lon)
        val p2 = kotlin.math.asin(sin(p1) * cos(d) + cos(p1) * sin(d) * cos(br))
        val l2 = l1 + atan2(sin(br) * sin(d) * cos(p1), cos(d) - sin(p1) * sin(p2))
        return GeoPoint(Math.toDegrees(p2), LocalProjection.wrapLon(Math.toDegrees(l2)))
    }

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

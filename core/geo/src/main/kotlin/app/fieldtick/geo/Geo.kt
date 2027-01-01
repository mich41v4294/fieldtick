package app.fieldtick.geo

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Spherical geodesy on the IUGG mean-radius sphere. These are the only Earth constants of the app:
 * a distance computed on one screen must equal the same distance on another.
 *
 * Choice: R = 6 371 008.8 m (IUGG mean radius, what most FieldTick code already used), so one degree of latitude is
 * `R * PI / 180` = 111 195.0797... m. The sphere is ample for walking-scale work (error vs WGS84 ellipsoid <= ~0.5 %).
 */
object Geo {
    /** Mean Earth radius in metres. */
    const val EARTH_RADIUS_M: Double = 6_371_008.8

    /** Web-Mercator (EPSG:3857) sphere radius, the WGS84 equatorial radius. Deliberately not [EARTH_RADIUS_M]: tile maths, not geodesy. */
    const val WEB_MERCATOR_RADIUS_M: Double = 6_378_137.0

    /** Latitude limit of the Web-Mercator square, degrees. */
    const val MAX_MERCATOR_LAT: Double = 85.0511287798066

    /** Metres per degree of latitude (and of longitude at the equator): `R * PI / 180`. */
    const val METERS_PER_DEG_LAT: Double = EARTH_RADIUS_M * PI / 180.0

    /** Metres per degree of longitude at [latDeg] (floored at 1e-6 of the equatorial value so the poles do not divide by 0). */
    fun metersPerDegLon(latDeg: Double): Double =
        METERS_PER_DEG_LAT * cos(Math.toRadians(latDeg)).coerceAtLeast(1e-6)

    /** Great-circle (haversine) distance in metres. The haversine term is clamped, so rounding never yields NaN. */
    fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = Math.toRadians(lat1)
        val p2 = Math.toRadians(lat2)
        val dp = p2 - p1
        val dl = Math.toRadians(lon2 - lon1)
        val sdp = sin(dp / 2)
        val sdl = sin(dl / 2)
        val h = (sdp * sdp + cos(p1) * cos(p2) * sdl * sdl).coerceIn(0.0, 1.0)
        return 2 * EARTH_RADIUS_M * asin(sqrt(h))
    }

    fun distanceM(a: GeoPoint, b: GeoPoint): Double = distanceM(a.lat, a.lon, b.lat, b.lon)

    /** Initial great-circle bearing from [a] to [b], degrees clockwise from true north in [0, 360). */
    fun bearingDeg(a: GeoPoint, b: GeoPoint): Double {
        val p1 = Math.toRadians(a.lat)
        val p2 = Math.toRadians(b.lat)
        val dl = Math.toRadians(b.lon - a.lon)
        val y = sin(dl) * cos(p2)
        val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
        return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
    }

    /** The point reached from [from] after [distanceM] along the initial [bearingDeg]; longitude wrapped to [-180, 180). */
    fun destination(from: GeoPoint, bearingDeg: Double, distanceM: Double): GeoPoint {
        val br = Math.toRadians(bearingDeg)
        val d = distanceM / EARTH_RADIUS_M
        val p1 = Math.toRadians(from.lat)
        val l1 = Math.toRadians(from.lon)
        val p2 = asin((sin(p1) * cos(d) + cos(p1) * sin(d) * cos(br)).coerceIn(-1.0, 1.0))
        val l2 = l1 + atan2(sin(br) * sin(d) * cos(p1), cos(d) - sin(p1) * sin(p2))
        return GeoPoint(Math.toDegrees(p2), wrapLon(Math.toDegrees(l2)))
    }

    /** A longitude difference wrapped into [-180, 180). */
    fun wrapLonDelta(d: Double): Double {
        var v = d % 360.0
        if (v >= 180.0) v -= 360.0
        if (v < -180.0) v += 360.0
        return v
    }

    /** A longitude wrapped into [-180, 180). */
    fun wrapLon(lon: Double): Double = wrapLonDelta(lon)

    /** Folds any angle into [0, 360); a non-finite angle folds to 0 (a bearing ladder, never NaN text). */
    fun normalizeDeg(d: Double): Double {
        if (!d.isFinite()) return 0.0
        val r = d % 360.0
        return if (r < 0) r + 360.0 else if (r >= 360.0) 0.0 else r
    }

    /** The 8-wind compass point of a bearing: 0 = N, 1 = NE, … 7 = NW (the sector boundaries round to the nearer point). */
    fun compassIndex(bearingDeg: Double): Int = ((normalizeDeg(bearingDeg) + 22.5) / 45.0).toInt() % 8

    /** Signed smallest angle from [reference] to [target], (-180, 180], positive = clockwise (to the right). */
    fun relativeDeg(target: Double, reference: Double): Double {
        var d = (target - reference) % 360.0
        if (!d.isFinite()) return 0.0
        if (d > 180.0) d -= 360.0
        if (d <= -180.0) d += 360.0
        return d
    }

    /** Whether [p] lies inside [polygon] (even-odd across the outer ring and the holes), in a local metre plane. */
    fun contains(polygon: GeoPolygon, p: GeoPoint): Boolean {
        val rings = polygon.openRings()
        if (rings.first().size < 3) return false
        val proj = LocalProjection(p.lat, p.lon)
        var inside = false
        for (ring in rings) {
            val pts = ring.map(proj::toXY)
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
            val pts = ring.map(proj::toXY)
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
        val pa = LocalProjection.Pt(0.0, 0.0)
        val pb = proj.toXY(b)
        val pp = proj.toXY(p)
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

    /**
     * @property distanceM distance from the point to the nearest point of the segment
     * @property along position of that nearest point, 0 at the start and 1 at the end
     * @property signedOffsetM signed perpendicular offset, positive when the point is to the right of the direction of travel
     * @property lengthM length of the segment
     */
    data class SegmentFix(val distanceM: Double, val along: Double, val signedOffsetM: Double, val lengthM: Double)
}

/** A polygon: an outer ring and holes. Rings are implicitly closed (a repeated first point is tolerated). */
data class GeoPolygon(val outer: List<GeoPoint>, val holes: List<List<GeoPoint>> = emptyList()) {
    /** Rings without a closing duplicate; [outer] first. */
    fun openRings(): List<List<GeoPoint>> = (listOf(outer) + holes).map(::dropClosing)

    val isUsable: Boolean
        get() = dropClosing(outer).size >= 3 && outer.all { it.isValid }

    private fun dropClosing(ring: List<GeoPoint>): List<GeoPoint> =
        if (ring.size >= 2 && ring.first() == ring.last()) ring.dropLast(1) else ring
}

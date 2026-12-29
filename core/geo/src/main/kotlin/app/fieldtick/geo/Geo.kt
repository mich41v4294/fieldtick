package app.fieldtick.geo

import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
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
}

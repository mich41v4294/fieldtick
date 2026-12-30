package app.fieldtick.map

import app.fieldtick.geo.Geo
import app.fieldtick.geo.GeoPoint
import java.util.Locale

/** Small, allocation-free geodesy helpers. Accuracy is ample for walking-scale distances. */
object GeoMath {
    const val EARTH_RADIUS_M = Geo.EARTH_RADIUS_M

    /** Metres per degree of latitude (mean); also the equatorial metres per degree of longitude. */
    const val METERS_PER_DEG_LAT = Geo.METERS_PER_DEG_LAT

    fun metersPerDegLon(latDeg: Double): Double = Geo.metersPerDegLon(latDeg)

    /** Great-circle (haversine) distance in metres. */
    fun distanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double = Geo.distanceM(lat1, lon1, lat2, lon2)

    fun distanceMeters(a: LatLon, b: LatLon): Double = distanceMeters(a.lat, a.lon, b.lat, b.lon)

    /** Initial great-circle bearing from 1 to 2, degrees clockwise from true north in [0, 360). */
    fun bearingDeg(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double =
        Geo.bearingDeg(GeoPoint(lat1, lon1), GeoPoint(lat2, lon2))

    fun bearingDeg(from: LatLon, to: LatLon): Double = bearingDeg(from.lat, from.lon, to.lat, to.lon)

    /** Normalises any angle into [0, 360). */
    fun normalizeDeg(d: Double): Double {
        if (!d.isFinite()) return 0.0
        val r = d % 360.0
        return if (r < 0) r + 360.0 else if (r >= 360.0) 0.0 else r
    }

    /** Signed difference `target - reference` folded into (-180, 180]; positive = turn right. */
    fun relativeDeg(targetDeg: Double, referenceDeg: Double): Double {
        val d = normalizeDeg(targetDeg - referenceDeg)
        return if (d > 180.0) d - 360.0 else d
    }

    /** Destination after travelling [distanceM] on [bearingDeg] (spherical). */
    fun destination(lat: Double, lon: Double, bearingDeg: Double, distanceM: Double): LatLon {
        val d = Geo.destination(GeoPoint(lat, lon), bearingDeg, distanceM)
        return d
    }

    fun normalizeLon(lon: Double): Double {
        val r = (lon + 180.0) % 360.0
        return (if (r < 0) r + 360.0 else r) - 180.0
    }

    /** 8-wind compass point for a bearing ("N", "NE", ...). English; the UI localises via [cardinalIndex]. */
    fun cardinal(bearingDeg: Double): String = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")[cardinalIndex(bearingDeg)]

    /** 0 = N, 1 = NE, … 7 = NW. */
    fun cardinalIndex(bearingDeg: Double): Int = (((normalizeDeg(bearingDeg) + 22.5) / 45.0).toInt()) % 8

    /** Human distance ("8 m", "120 m", "1.2 km", "12 km"); see [app.fieldtick.model.UnitFormat.distance]. */
    fun formatDistance(meters: Double, locale: Locale = Locale.ROOT): String = app.fieldtick.model.UnitFormat.distance(meters, locale)
}

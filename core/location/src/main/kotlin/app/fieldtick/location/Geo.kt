package app.fieldtick.location

import android.location.Location
import app.fieldtick.model.GeoFix

/** Pure geodesy helpers (WGS-84 sphere approximation, ample for walking-scale tracks). */
object Geo {
    /** Mean Earth radius in metres (IUGG); the constant lives in `:core:geo`. */
    const val EARTH_RADIUS_M: Double = app.fieldtick.geo.Geo.EARTH_RADIUS_M

    /** Great-circle distance between two lat/lon points in metres (haversine, see `:core:geo`). */
    fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double =
        app.fieldtick.geo.Geo.distanceM(lat1, lon1, lat2, lon2)

    /** Distance between two fixes in metres. */
    fun distanceM(a: GeoFix, b: GeoFix): Double = distanceM(a.lat, a.lon, b.lat, b.lon)
}

/** Accuracy reported for fixes that carry none; large enough to fail any sane accuracy gate. */
const val UNKNOWN_ACCURACY_M: Float = 9_999f

/**
 * Converts a platform [Location] to a [GeoFix].
 *
 * - `wallMs` = [Location.getTime] (UTC epoch ms, GNSS-derived for GPS fixes).
 * - `elapsedMs` = [Location.getElapsedRealtimeNanos] / 1e6 — the monotonic clock shared with
 *   [app.fieldtick.model.Sample.elapsedMs], so fixes and readings can be aligned without wall-clock jumps.
 * - Missing accuracy becomes [UNKNOWN_ACCURACY_M]; optional fields are null when absent.
 */
fun Location.toGeoFix(): GeoFix = GeoFix(
    wallMs = time,
    elapsedMs = elapsedRealtimeNanos / 1_000_000L,
    lat = latitude,
    lon = longitude,
    accuracyM = if (hasAccuracy()) accuracy else UNKNOWN_ACCURACY_M,
    // Some providers (and emulators) flag an altitude of exactly 0.0 as present: that is "unknown", not sea level.
    altitudeM = if (hasAltitude() && altitude != 0.0) altitude else null,
    speedMps = if (hasSpeed()) speed else null,
    bearingDeg = if (hasBearing()) bearing else null,
)

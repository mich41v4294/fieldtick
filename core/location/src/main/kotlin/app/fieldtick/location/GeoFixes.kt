package app.fieldtick.location

import android.location.Location
import app.fieldtick.geo.Geo
import app.fieldtick.model.GeoFix

/** Distance to [other] in metres (haversine from `:core:geo`). */
fun GeoFix.distanceTo(other: GeoFix): Double = Geo.distanceM(lat, lon, other.lat, other.lon)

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

package app.fieldtick.geo

import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max

/**
 * The privacy grid snap behind every "blurred" coordinate (find cards, exports, MQTT/integration payloads).
 *
 * PRIVACY: the output of this function is what leaves the device. Changing any line here changes which coordinates are
 * published, so the arithmetic is pinned by golden tests (`GridSnapTest`) and by the callers' own tests. Callers add
 * their own presentation policy (rounding decimals, accuracy, altitude) on top; they must not re-implement the snap.
 *
 * The point is snapped to the **centre of a grid cell** of roughly [meters] on each side. Latitude is snapped first;
 * the longitude grid is then sized with the cosine of the *snapped* latitude, so every point in a cell maps to exactly
 * the same output (repeated shares of nearby finds never "average out" to the true spot).
 */
object GridSnap {
    /**
     * Snaps ([lat], [lon]) to the centre of a ~[meters] cell. Requires `meters > 0` and a valid coordinate
     * (validation and the `meters <= 0` "exact" case are the caller's policy).
     */
    fun snap(lat: Double, lon: Double, meters: Int): GeoPoint {
        require(meters > 0) { "meters must be positive" }
        val dLat = meters / Geo.METERS_PER_DEG_LAT
        val sLat = ((floor(lat / dLat) + 0.5) * dLat).coerceIn(-90.0 + dLat / 2.0, 90.0 - dLat / 2.0)
        val cosLat = max(cos(Math.toRadians(sLat)), 1e-6)
        val dLon = (meters / (Geo.METERS_PER_DEG_LAT * cosLat)).coerceAtMost(360.0)
        var sLon = (floor((lon + 180.0) / dLon) + 0.5) * dLon - 180.0
        if (sLon > 180.0) sLon -= 360.0
        if (sLon < -180.0) sLon += 360.0
        return GeoPoint(sLat, sLon)
    }
}

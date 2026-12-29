package app.fieldtick.geo

/**
 * A WGS84 position in degrees. The one canonical coordinate value type; `core:model` re-exports it as
 * `app.fieldtick.model.coverage.GeoPoint` (typealias) and the map's `LatLon` has the same shape.
 */
data class GeoPoint(val lat: Double, val lon: Double) {
    val isValid: Boolean
        get() = lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0
}

/** Axis-aligned WGS84 box that does not cross the antimeridian ([west] <= [east]). */
data class GeoBounds(val south: Double, val west: Double, val north: Double, val east: Double) {
    val isValid: Boolean
        get() = south.isFinite() && west.isFinite() && north.isFinite() && east.isFinite() &&
            south <= north && west <= east && south >= -90.0 && north <= 90.0 && west >= -180.0 && east <= 180.0

    val center: GeoPoint get() = GeoPoint((south + north) / 2.0, (west + east) / 2.0)

    operator fun contains(p: GeoPoint): Boolean = p.lat in south..north && p.lon in west..east

    /** Smallest box containing this one and [p]. */
    fun including(p: GeoPoint): GeoBounds =
        GeoBounds(minOf(south, p.lat), minOf(west, p.lon), maxOf(north, p.lat), maxOf(east, p.lon))

    companion object {
        /** Bounding box of [points], or null when empty. Does not handle antimeridian-crossing sets. */
        fun of(points: Iterable<GeoPoint>): GeoBounds? {
            var b: GeoBounds? = null
            for (p in points) b = b?.including(p) ?: GeoBounds(p.lat, p.lon, p.lat, p.lon)
            return b
        }
    }
}

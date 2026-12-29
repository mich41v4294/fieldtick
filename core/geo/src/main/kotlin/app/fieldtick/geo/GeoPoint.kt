package app.fieldtick.geo

import kotlin.math.max
import kotlin.math.min

/**
 * A WGS84 position in degrees. The one canonical coordinate value type; `core:model` re-exports it as
 * `app.fieldtick.model.coverage.GeoPoint` and the map module as `LatLon` (typealiases).
 */
data class GeoPoint(val lat: Double, val lon: Double) {
    /** Finite and inside the WGS84 ranges (see [Coordinates.isValid]). */
    val isValid: Boolean get() = Coordinates.isValid(lat, lon)

    /** [isValid] and not the null island (0, 0), which receivers report when they have no fix at all (see [Coordinates.isUsable]). */
    val isUsable: Boolean get() = Coordinates.isUsable(lat, lon)
}

/**
 * The one definition of "is this a coordinate". Two strengths, chosen per call site:
 *  - [isValid]: a real WGS84 position range check (an equator/meridian point is legitimate, e.g. a test fixture or a survey at sea).
 *  - [isUsable]: additionally rejects the null island (exactly 0, 0), the value GNSS chips and broken exports emit for "no fix".
 */
object Coordinates {
    fun isValid(lat: Double, lon: Double): Boolean =
        lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0

    fun isUsable(lat: Double, lon: Double): Boolean = isValid(lat, lon) && !(lat == 0.0 && lon == 0.0)
}

/** Axis-aligned WGS84 box that does not cross the antimeridian ([west] <= [east]). */
data class GeoBounds(val south: Double, val west: Double, val north: Double, val east: Double) {
    val isValid: Boolean
        get() = south.isFinite() && west.isFinite() && north.isFinite() && east.isFinite() &&
            south <= north && west <= east && south >= -90.0 && north <= 90.0 && west >= -180.0 && east <= 180.0

    val center: GeoPoint get() = GeoPoint((south + north) / 2.0, (west + east) / 2.0)

    operator fun contains(p: GeoPoint): Boolean = p.lat in south..north && p.lon in west..east

    fun intersects(o: GeoBounds): Boolean = !(o.west > east || o.east < west || o.south > north || o.north < south)

    /** Intersection, or null when disjoint. */
    fun intersect(o: GeoBounds): GeoBounds? =
        if (!intersects(o)) null else GeoBounds(max(south, o.south), max(west, o.west), min(north, o.north), min(east, o.east))

    fun union(o: GeoBounds): GeoBounds =
        GeoBounds(min(south, o.south), min(west, o.west), max(north, o.north), max(east, o.east))

    /** Smallest box containing this one and [p]. */
    fun including(p: GeoPoint): GeoBounds =
        GeoBounds(min(south, p.lat), min(west, p.lon), max(north, p.lat), max(east, p.lon))

    /** Grows the box by [meters] on every side (clamped to the Web-Mercator latitude limit and valid longitudes). */
    fun expandedBy(meters: Double): GeoBounds {
        val dLat = meters / Geo.METERS_PER_DEG_LAT
        val dLon = meters / Geo.metersPerDegLon(center.lat)
        return GeoBounds(
            (south - dLat).coerceAtLeast(-EXPAND_MAX_LAT),
            (west - dLon).coerceAtLeast(-180.0),
            (north + dLat).coerceAtMost(EXPAND_MAX_LAT),
            (east + dLon).coerceAtMost(180.0),
        )
    }

    val widthMeters: Double get() = Geo.distanceM(center.lat, west, center.lat, east)
    val heightMeters: Double get() = Geo.distanceM(south, center.lon, north, center.lon)

    companion object {
        /** Slightly below [Geo.MAX_MERCATOR_LAT] so an expanded box still tiles; the historic map value. */
        private const val EXPAND_MAX_LAT = 85.0511

        /** Smallest box containing every valid point (invalid ones are skipped), or null when there is none. Does not handle antimeridian-crossing sets. */
        fun of(points: Iterable<GeoPoint>): GeoBounds? {
            var b: GeoBounds? = null
            for (p in points) {
                if (!p.isValid) continue
                b = b?.including(p) ?: GeoBounds(p.lat, p.lon, p.lat, p.lon)
            }
            return b
        }
    }
}

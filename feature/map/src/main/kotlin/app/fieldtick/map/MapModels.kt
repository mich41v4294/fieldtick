package app.fieldtick.map

import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.GeoFix
import kotlin.math.max
import kotlin.math.min

/*
 * Plain UI models consumed by the map composables. Pure Kotlin (no Android, no MapLibre) so the
 * app layer can build them in a ViewModel and tests can construct them freely.
 */

data class LatLon(val lat: Double, val lon: Double) {
    val isValid: Boolean
        get() = lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0
}

/** Axis-aligned WGS84 bounding box. Never crosses the antimeridian (irrelevant for CZ/SK). */
data class GeoBounds(val south: Double, val west: Double, val north: Double, val east: Double) {
    val isValid: Boolean
        get() = south.isFinite() && west.isFinite() && north.isFinite() && east.isFinite() &&
            south <= north && west <= east && south >= -90.0 && north <= 90.0 && west >= -180.0 && east <= 180.0

    val center: LatLon get() = LatLon((south + north) / 2.0, (west + east) / 2.0)

    operator fun contains(p: LatLon): Boolean = p.lat in south..north && p.lon in west..east

    fun intersects(o: GeoBounds): Boolean = !(o.west > east || o.east < west || o.south > north || o.north < south)

    /** Intersection, or null when disjoint. */
    fun intersect(o: GeoBounds): GeoBounds? =
        if (!intersects(o)) null else GeoBounds(max(south, o.south), max(west, o.west), min(north, o.north), min(east, o.east))

    fun union(o: GeoBounds): GeoBounds =
        GeoBounds(min(south, o.south), min(west, o.west), max(north, o.north), max(east, o.east))

    fun include(p: LatLon): GeoBounds =
        GeoBounds(min(south, p.lat), min(west, p.lon), max(north, p.lat), max(east, p.lon))

    /** Grows the box by [meters] on every side (clamped to valid WGS84). */
    fun expandedBy(meters: Double): GeoBounds {
        val dLat = meters / GeoMath.METERS_PER_DEG_LAT
        val dLon = meters / GeoMath.metersPerDegLon(center.lat)
        return GeoBounds(
            (south - dLat).coerceAtLeast(-85.0511),
            (west - dLon).coerceAtLeast(-180.0),
            (north + dLat).coerceAtMost(85.0511),
            (east + dLon).coerceAtMost(180.0),
        )
    }

    val widthMeters: Double get() = GeoMath.distanceMeters(center.lat, west, center.lat, east)
    val heightMeters: Double get() = GeoMath.distanceMeters(south, center.lon, north, center.lon)

    companion object {
        /** Smallest box containing every point, or null for an empty/invalid input. */
        fun of(points: Iterable<LatLon>): GeoBounds? {
            var s = Double.POSITIVE_INFINITY
            var w = Double.POSITIVE_INFINITY
            var n = Double.NEGATIVE_INFINITY
            var e = Double.NEGATIVE_INFINITY
            var any = false
            for (p in points) {
                if (!p.isValid) continue
                any = true
                s = min(s, p.lat); n = max(n, p.lat); w = min(w, p.lon); e = max(e, p.lon)
            }
            return if (any) GeoBounds(s, w, n, e) else null
        }
    }
}

/** One recorded track sample. [level] is the alarm level the app computed at that moment. */
data class MapTrackPoint(
    val lat: Double,
    val lon: Double,
    val doseRateMicroSvH: Double,
    val level: AlarmLevel = AlarmLevel.NONE,
    val elapsedMs: Long = 0L,
    /** Wall-clock time used to correlate a recorded sample with the session chart. */
    val wallMs: Long? = null,
)

/** A find / waypoint marker. */
data class MapFind(
    val id: String,
    val lat: Double,
    val lon: Double,
    val title: String,
    val doseRateMicroSvH: Double? = null,
    val level: AlarmLevel = AlarmLevel.NONE,
    /** When it was marked (epoch ms), for the tap callout; null when unknown. */
    val wallMs: Long? = null,
)

/** The phone's current position as shown on the map. */
data class MapPosition(
    val lat: Double,
    val lon: Double,
    /** Horizontal accuracy radius (68 %), metres. */
    val accuracyM: Float,
    /**
     * Direction the user faces (compass) or moves (GPS course), degrees clockwise from north.
     * Compass input is magnetic-north referenced; GPS course is true-north referenced.
     */
    val headingDeg: Float? = null,
    /** Fix age is the caller's business; a stale fix can be drawn greyed out. */
    val stale: Boolean = false,
)

fun GeoFix.toMapPosition(compassHeadingDeg: Float? = null, stale: Boolean = false): MapPosition =
    MapPosition(lat, lon, accuracyM, compassHeadingDeg ?: bearingDeg, stale)

/** Last position where the detector was still delivering data ("find my detector"). */
data class DetectorLastKnown(
    val lat: Double,
    val lon: Double,
    val wallMs: Long,
    val accuracyM: Float = 10f,
)

enum class MapOrientation { NORTH_UP, HEADING_UP }

/** What the camera currently shows; reported on camera idle. */
data class MapViewport(
    val bounds: GeoBounds,
    val zoom: Double,
    val center: LatLon,
    val bearingDeg: Double,
)

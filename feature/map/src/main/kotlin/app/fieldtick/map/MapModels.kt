package app.fieldtick.map

import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.GeoFix

/*
 * Plain UI models consumed by the map composables. Pure Kotlin (no Android, no MapLibre) so the
 * app layer can build them in a ViewModel and tests can construct them freely.
 */

/** The map's name for a WGS84 position; the type itself lives in `:core:geo`. */
typealias LatLon = app.fieldtick.geo.GeoPoint

/** Axis-aligned WGS84 bounding box (never crosses the antimeridian); the type lives in `:core:geo`. */
typealias GeoBounds = app.fieldtick.geo.GeoBounds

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

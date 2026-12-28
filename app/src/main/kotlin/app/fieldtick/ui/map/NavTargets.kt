package app.fieldtick.ui.map

import app.fieldtick.map.LatLon

/**
 * What "Navigate to" can point at. Every kind ends up as one [MapFocus.Target] shown by the same card (bearing arrow,
 * distance, accuracy, optional voice guidance); the kind only changes the accent colour and the subtitle.
 */
enum class NavKind {
    /** One of the user's finds. */
    FIND,
    /** Where the detector was last heard (lost link). */
    DETECTOR,
    /** A waypoint of an imported layer. */
    WAYPOINT,
    /** A point long-pressed on the map. */
    MAP_POINT,
    /** A group member (live: the position follows them). */
    MEMBER,
    /** A place from a community source. */
    PLACE,
    /** A spot marked "to revisit" while driving in car mode (the target's [MapFocus.Target.spotWallMs] says when). */
    REVISIT_SPOT,
    /** The peak locator's estimated peak position (docs/design/PEAK_LOCATOR.md). */
    PEAK,
}

internal object NavTargets {
    fun mapPoint(at: LatLon, name: String) = MapFocus.Target(at.lat, at.lon, name, kind = NavKind.MAP_POINT)

    fun waypoint(lat: Double, lon: Double, name: String) = MapFocus.Target(lat, lon, name, kind = NavKind.WAYPOINT)

    /** A spot marked in car mode at [wallMs]. */
    fun revisitSpot(lat: Double, lon: Double, name: String, wallMs: Long) =
        MapFocus.Target(lat, lon, name, kind = NavKind.REVISIT_SPOT, spotWallMs = wallMs.takeIf { it > 0L })

    fun peak(lat: Double, lon: Double, name: String) = MapFocus.Target(lat, lon, name, kind = NavKind.PEAK)

    fun find(lat: Double, lon: Double, name: String) = MapFocus.Target(lat, lon, name, kind = NavKind.FIND)

    /** A group member; [id] is the opaque member id the live positions are keyed by. */
    fun member(id: String, name: String, at: LatLon) = MapFocus.Target(at.lat, at.lon, name, kind = NavKind.MEMBER, liveId = id)

    /**
     * The focus with the freshest coordinates of a moving target. A target without a live id, or whose member has not
     * reported, is returned unchanged (the last known position stays).
     */
    fun resolve(focus: MapFocus?, live: Map<String, LatLon>): MapFocus? {
        val t = focus as? MapFocus.Target ?: return focus
        val id = t.liveId ?: return focus
        val at = live[id]?.takeIf { it.isValid } ?: return focus
        return if (at.lat == t.lat && at.lon == t.lon) focus else t.copy(lat = at.lat, lon = at.lon)
    }
}

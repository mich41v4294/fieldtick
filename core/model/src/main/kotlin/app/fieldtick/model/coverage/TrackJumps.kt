package app.fieldtick.model.coverage

import app.fieldtick.geo.Geo

/**
 * When two consecutive fixes of a recorded track are a jump and not a walk: the first fix after a GNSS cold start far from
 * the last one, a recording resumed elsewhere, an emulator teleport. Drawing, GPX/KML/GeoJSON export and the coverage all
 * break the line there instead of connecting the two points with a straight line across the map.
 *
 * A jump is a distance over [MIN_JUMP_M] covered at an implausible ground speed ([MAX_PLAUSIBLE_MPS], 162 km/h: a car
 * on a motorway is not a jump, a 300 m hop within one second is). Without a usable time difference only the distance counts.
 */
object TrackJumps {
    const val MIN_JUMP_M = 200.0
    const val MAX_PLAUSIBLE_MPS = 45.0

    /** A time gap longer than this makes any large displacement implausible for a walker (the driving speed limit still applies). */
    const val LONG_GAP_MS = 60_000L

    fun isJump(distanceM: Double, dtMs: Long?): Boolean {
        if (!distanceM.isFinite() || distanceM <= MIN_JUMP_M) return false
        if (dtMs == null || dtMs <= 0L) return true
        return distanceM / (dtMs / 1000.0) > MAX_PLAUSIBLE_MPS
    }

    fun isJump(lat1: Double, lon1: Double, lat2: Double, lon2: Double, dtMs: Long?): Boolean =
        isJump(Geo.distanceM(lat1, lon1, lat2, lon2), dtMs)
}

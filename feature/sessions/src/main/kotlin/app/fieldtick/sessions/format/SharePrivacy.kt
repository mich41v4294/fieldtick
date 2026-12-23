package app.fieldtick.sessions.format

import app.fieldtick.export.CoordinateBlur
import app.fieldtick.export.ExportFind
import app.fieldtick.export.ExportTrackPoint

/**
 * Applies the user's coordinate blur to data that leaves the phone for others (Žhavá místa, shared
 * finds). Uses the same deterministic grid snapping as `CoordinateBlur`, so repeated shares never
 * average out to the true spot. Altitude is dropped (it narrows the position down) and accuracy is
 * reported as the blur size.
 */
object SharePrivacy {
    private fun valid(lat: Double, lon: Double) = lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0

    /** Track with every point snapped to the [meters] grid; points with invalid positions are dropped. `meters <= 0` = unchanged. */
    fun blurTrack(points: List<ExportTrackPoint>, meters: Int): List<ExportTrackPoint> {
        if (meters <= 0) return points
        return points.filter { valid(it.lat, it.lon) }.map { p ->
            val b = CoordinateBlur.blur(p.lat, p.lon, meters)
            p.copy(lat = b.lat, lon = b.lon, accuracyM = meters.toDouble(), altitudeM = null)
        }
    }

    /** Find with its position snapped to the [meters] grid (invalid positions become NaN). `meters <= 0` = unchanged. */
    fun blurFind(f: ExportFind, meters: Int): ExportFind {
        if (meters <= 0) return f
        if (!valid(f.lat, f.lon)) return f.copy(lat = Double.NaN, lon = Double.NaN, altitudeM = null)
        val b = CoordinateBlur.blur(f.lat, f.lon, meters)
        return f.copy(lat = b.lat, lon = b.lon, accuracyM = meters.toDouble(), altitudeM = null)
    }
}

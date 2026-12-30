package app.fieldtick.export

import app.fieldtick.geo.Geo
import app.fieldtick.model.CustomMapArea
import app.fieldtick.model.CustomMapLayer
import app.fieldtick.model.CustomMapPathKind
import app.fieldtick.model.CustomMapPoint
import app.fieldtick.model.CustomMapSegment
import java.io.InputStream
import kotlin.math.hypot

/**
 * GPX has no polygon element; exporters (OsmAnd, geology/mining data sets) encode an area as a track segment whose
 * last point repeats the first. A segment is an **area** when it has at least [MIN_POINTS] points and either ends
 * on its start point ([EXACT_M], i.e. a deliberately closed ring), or ends within [NEAR_M] of it while the document
 * also holds waypoints typed `Area...` (the centroid markers of such exports). Everything else - adit lines,
 * ordinary recorded loops - stays a line. A route (`rte`) is read the same way as a track.
 */
object GpxAreas {
    const val MIN_POINTS = 4
    const val EXACT_M = 0.5
    const val NEAR_M = 3.0

    const val NOT_CLOSED = 0
    const val NEAR = 1
    const val EXACT = 2

    /** Closure class of a segment of [count] points from (lat0, lon0) to (lat1, lon1). */
    fun closure(count: Int, lat0: Double, lon0: Double, lat1: Double, lon1: Double): Int {
        if (count < MIN_POINTS) return NOT_CLOSED
        val dy = (lat1 - lat0) * Geo.METERS_PER_DEG_LAT
        val dx = (lon1 - lon0) * Geo.metersPerDegLon((lat0 + lat1) / 2)
        val d = hypot(dx, dy)
        return when {
            d <= EXACT_M -> EXACT
            d <= NEAR_M -> NEAR
            else -> NOT_CLOSED
        }
    }

    fun isAreaMarker(type: String): Boolean = type.startsWith("area", ignoreCase = true)

    /** Whether a segment of closure class [closure] is an area, given whether area marker waypoints exist. */
    fun isArea(closure: Int, hasMarkers: Boolean): Boolean = closure == EXACT || (closure == NEAR && hasMarkers)

    /** What an import preview shows. */
    class Analysis(
        val result: GpxReader.Result,
        val lineSegments: Int,
        val areaSegments: Int,
        val markers: Int,
        /** Path points that belong to the [areaSegments] (dropped when areas are not imported). */
        val areaPoints: Int = 0,
    )

    /** Validating pass like [GpxReader.scan], but also classifies track segments into lines and areas. */
    fun analyze(input: InputStream, maxBytes: Int = GpxReader.DEFAULT_MAX_BYTES): Analysis {
        val probe = Probe()
        val result = GpxReader.streamForMap(input, probe, maxBytes)
        val hasMarkers = probe.markers > 0
        val areas = probe.exact + if (hasMarkers) probe.near else 0
        return Analysis(result, probe.segments - areas, areas, probe.markers, probe.exactPoints + if (hasMarkers) probe.nearPoints else 0)
    }

    private class Probe : GpxReader.PointSink {
        var segments = 0; var exact = 0; var near = 0; var markers = 0; var exactPoints = 0; var nearPoints = 0
        private var n = 0
        private var la0 = 0.0; private var lo0 = 0.0; private var la1 = 0.0; private var lo1 = 0.0
        override fun waypoint(point: CustomMapPoint) { if (isAreaMarker(point.type)) markers++ }
        override fun beginSegment(kind: CustomMapPathKind, name: String, style: app.fieldtick.model.CustomMapStyle) {
            n = 0
        }
        override fun pathPoint(lat: Double, lon: Double) {
            if (n == 0) { la0 = lat; lo0 = lon }
            la1 = lat; lo1 = lon; n++
        }
        override fun endSegment() {
            if (n < 2) return
            segments++
            // Closed routes (rte) are areas like closed tracks.
            when (closure(n, la0, lo0, la1, lo1)) { EXACT -> { exact++; exactPoints += n }; NEAR -> { near++; nearPoints += n } }
        }
    }

    /**
     * Small (in-memory) layers: closed track segments become [CustomMapArea]s, or are dropped when [importAreas] is
     * false. Area marker waypoints stay as ordinary points. A layer without closed segments is returned unchanged.
     */
    fun apply(layer: CustomMapLayer, importAreas: Boolean): CustomMapLayer {
        val hasMarkers = layer.waypoints.any { isAreaMarker(it.type) }
        var changed = false
        val areas = ArrayList(layer.areas)
        // Closed tracks and closed routes (rte) are both rings.
        fun split(paths: List<app.fieldtick.model.CustomMapPath>): List<app.fieldtick.model.CustomMapPath> {
            val out = ArrayList<app.fieldtick.model.CustomMapPath>()
            for (path in paths) {
                val keep = ArrayList<CustomMapSegment>()
                for (seg in path.segments) {
                    val p = seg.points
                    val first = p.firstOrNull(); val last = p.lastOrNull()
                    val c = if (first != null && last != null) closure(p.size, first.lat, first.lon, last.lat, last.lon) else NOT_CLOSED
                    if (isArea(c, hasMarkers)) {
                        changed = true
                        if (importAreas) areas += CustomMapArea(name = path.name, description = path.description, rings = listOf(p), style = path.style)
                    } else keep += seg
                }
                if (keep.size == path.segments.size) out += path else if (keep.isNotEmpty()) out += path.copy(segments = keep)
            }
            return out
        }
        val tracks = split(layer.tracks)
        val routes = split(layer.routes)
        if (!changed) return layer
        return layer.copy(tracks = tracks, routes = routes, areas = if (importAreas) areas else layer.areas)
    }
}

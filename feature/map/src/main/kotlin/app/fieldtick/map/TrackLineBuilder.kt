package app.fieldtick.map

import app.fieldtick.model.Argb
import app.fieldtick.model.coverage.TrackJumps

/**
 * Incremental, colour-banded track geometry for ~1 Hz updates over long (30 k+ point) sessions.
 *
 * The track is split into:
 * - a **frozen** part: older points, distance-gated + Douglas–Peucker simplified, grouped into one
 *   LineString per run of equal [MapBand]. Rebuilt only when a chunk of [chunkPoints] closes
 *   (≈ every 3 min at 1 Hz), so the big GeoJSON source is re-sent rarely;
 * - a **tail**: the last ≤ [tailPoints] raw points, re-sent every tick (tiny).
 *
 * Runs share their boundary vertex so the line is visually continuous across colour changes and
 * across the frozen/tail seam. Not thread-safe.
 */
class TrackLineBuilder(
    val tailPoints: Int = 240,
    val chunkPoints: Int = 180,
    val minStepMeters: Double = 1.0,
    val epsilonMeters: Double = 1.0,
    val maxFrozenVertices: Int = 20_000,
) {
    init {
        require(tailPoints >= 2 && chunkPoints >= 1)
    }

    private class Run(val band: MapBand) {
        var lats = DoubleArray(16)
        var lons = DoubleArray(16)
        var size = 0
        fun add(lat: Double, lon: Double) {
            if (size == lats.size) {
                lats = lats.copyOf(size * 2); lons = lons.copyOf(size * 2)
            }
            lats[size] = lat; lons[size] = lon; size++
        }
    }

    private val frozen = ArrayList<Run>()
    private var frozenEnd = 0
    private var consumed = 0
    private var first: MapTrackPoint? = null
    private var scale: DoseColorScale? = null
    private var epsilon = epsilonMeters
    private var frozenJson: String = GeoJsonBuilder.EMPTY
    private var tailJson: String = GeoJsonBuilder.EMPTY

    /** Number of vertices currently in the frozen geometry (for tests/diagnostics). */
    val frozenVertexCount: Int get() = frozen.sumOf { it.size }

    data class Change(val frozenChanged: Boolean, val tailChanged: Boolean)

    fun update(points: List<MapTrackPoint>, scale: DoseColorScale): Change {
        val reset = scale != this.scale || points.size < consumed ||
            (points.isNotEmpty() && first != null && points[0] != first) || (points.isEmpty() && consumed > 0)
        var frozenChanged = false
        if (reset) {
            val hadFrozen = frozen.isNotEmpty()
            frozen.clear(); frozenEnd = 0; consumed = 0; first = null; epsilon = epsilonMeters
            this.scale = scale
            if (hadFrozen) { frozenJson = GeoJsonBuilder.EMPTY; frozenChanged = true }
        }
        if (points.isEmpty()) {
            val tailChanged = tailJson != GeoJsonBuilder.EMPTY
            tailJson = GeoJsonBuilder.EMPTY
            return Change(frozenChanged, tailChanged)
        }
        if (first == null) first = points[0]
        val target = (points.size - tailPoints).coerceAtLeast(0)
        if (target - frozenEnd >= chunkPoints || (reset && target > frozenEnd)) {
            freeze(points, frozenEnd, target, scale)
            frozenEnd = target
            frozenJson = writeRuns(frozen)
            frozenChanged = true
        }
        val tailChanged = reset || points.size != consumed
        if (tailChanged) tailJson = writeTail(points, scale)
        consumed = points.size
        return Change(frozenChanged, tailChanged)
    }

    fun frozenGeoJson(): String = frozenJson
    fun tailGeoJson(): String = tailJson

    private fun freeze(points: List<MapTrackPoint>, from: Int, to: Int, scale: DoseColorScale) {
        // Include the previous point so the new chunk connects to the existing frozen line.
        val start = (from - 1).coerceAtLeast(0)
        val chunkRuns = buildRuns(points, start, to, scale)
        for ((ri, run) in chunkRuns.withIndex()) {
            val simplified = simplify(run)
            val last = frozen.lastOrNull()
            if (ri == 0 && last != null && last.band == simplified.band && from > 0) {
                // Continue the existing run; skip the duplicated seam vertex.
                for (i in 1 until simplified.size) last.add(simplified.lats[i], simplified.lons[i])
            } else {
                frozen += simplified
            }
        }
        if (frozenVertexCount > maxFrozenVertices) {
            // Budget exceeded: coarsen everything (rare; > ~6 h of walking).
            // Deliberately not Simplify.fitIndices, which fits ONE polyline to its own kept count: this budget spans
            // every frozen run at one shared tolerance, is capped at 64 m, and the coarser epsilon persists for the
            // next chunks. fitIndices also evaluates its start tolerance first, and Douglas-Peucker is not idempotent
            // (re-running it at the tolerance the runs were just simplified with coarsens them further), so the first
            // coarsening has to happen after the first doubling, not at the current epsilon.
            while (frozenVertexCount > maxFrozenVertices && epsilon < 64.0) {
                epsilon *= 2
                for (i in frozen.indices) frozen[i] = simplify(frozen[i])
            }
        }
    }

    private fun buildRuns(points: List<MapTrackPoint>, from: Int, to: Int, scale: DoseColorScale): List<Run> {
        val runs = ArrayList<Run>()
        var cur: Run? = null
        var prevLat = 0.0
        var prevLon = 0.0
        var prev: MapTrackPoint? = null
        for (i in from until to) {
            val p = points[i]
            if (!LatLon(p.lat, p.lon).isValid) continue
            val band = scale.band(p.doseRateMicroSvH, p.level)
            val c = cur
            // A teleport (first fix far from the last, resumed elsewhere) starts a new line instead of a straight one across the map.
            val jump = c != null && prev != null && TrackJumps.isJump(prev.lat, prev.lon, p.lat, p.lon, dtMs(prev, p))
            if (jump) {
                cur = Run(band).also { it.add(p.lat, p.lon); runs += it }
            } else if (c == null) {
                cur = Run(band).also { it.add(p.lat, p.lon); runs += it }
            } else if (c.band == band) {
                c.add(p.lat, p.lon)
            } else {
                // New colour: start at the previous vertex for continuity.
                cur = Run(band).also { it.add(prevLat, prevLon); it.add(p.lat, p.lon); runs += it }
            }
            prevLat = p.lat; prevLon = p.lon
            prev = p
        }
        return runs
    }

    /** Time between two points: wall clock when both have it, else the survey clock, else unknown. */
    private fun dtMs(a: MapTrackPoint, b: MapTrackPoint): Long? = when {
        a.wallMs != null && b.wallMs != null -> b.wallMs - a.wallMs
        a.elapsedMs != 0L || b.elapsedMs != 0L -> b.elapsedMs - a.elapsedMs
        else -> null
    }

    private fun simplify(run: Run): Run {
        if (run.size <= 2) return run
        val lats = run.lats.copyOf(run.size)
        val lons = run.lons.copyOf(run.size)
        val gated = TrackSimplifier.distanceGate(lats, lons, minStepMeters)
        val gl = DoubleArray(gated.size) { lats[gated[it]] }
        val go = DoubleArray(gated.size) { lons[gated[it]] }
        val mask = TrackSimplifier.douglasPeucker(gl, go, epsilon)
        val out = Run(run.band)
        for (i in gl.indices) if (mask[i]) out.add(gl[i], go[i])
        return out
    }

    private fun writeRuns(runs: List<Run>): String {
        val lines = runs.filter { it.size >= 2 } // a lone point (before or after a jump) is no line
        if (lines.isEmpty()) return GeoJsonBuilder.EMPTY
        val b = GeoJsonBuilder(lines.sumOf { it.size } * 24 + lines.size * 64)
        for (r in lines) b.lineString(r.lats, r.lons, 0, r.size, props(r.band))
        return b.build()
    }

    private fun writeTail(points: List<MapTrackPoint>, scale: DoseColorScale): String {
        val start = (frozenEnd - 1).coerceAtLeast(0)
        val runs = buildRuns(points, start, points.size, scale)
        if (runs.isEmpty()) return GeoJsonBuilder.EMPTY
        // A lone trailing point (e.g. first fix) still deserves a dot; LineString needs 2 vertices.
        if (runs.none { it.size >= 2 }) {
            val r = runs.last()
            return GeoJsonBuilder(256).point(r.lats[r.size - 1], r.lons[r.size - 1], props(r.band)).build()
        }
        return writeRuns(runs)
    }

    private fun props(band: MapBand): Map<String, Any?> {
        val s = scale ?: DoseColorScale()
        return mapOf(OverlayGeoJson.P_BAND to band.ordinal, OverlayGeoJson.P_COLOR to Argb.hex(s.colorArgb(band)))
    }
}

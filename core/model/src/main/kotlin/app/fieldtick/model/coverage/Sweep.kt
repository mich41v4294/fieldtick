package app.fieldtick.model.coverage

import app.fieldtick.geo.Geo
import app.fieldtick.geo.LocalProjection
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * One pass over the area: a polyline (two points for a straight line, many for a line that follows a contour).
 * [index] is the position in walking (boustrophedon) order and is what claims and the group split refer to.
 */
data class SweepLine(
    val index: Int,
    /** Parallel track number (0 at the start side); a concave area or a hole can give one track several lines. */
    val track: Int,
    val points: List<GeoPoint>,
    val lengthM: Double,
    /** True for a ring round a heap: the first and the last point are equal and the line is walked in one direction. */
    val closed: Boolean = false,
    /** Mean ground height of a contour line, metres in the plan's elevation source; null for straight lines. */
    val elevationM: Double? = null,
) {
    constructor(index: Int, track: Int, start: GeoPoint, end: GeoPoint, lengthM: Double) :
        this(index, track, listOf(start, end), lengthM)

    val start: GeoPoint get() = points.first()
    val end: GeoPoint get() = points.last()
}

/** Which planner produced a plan. AUTO is only a request; a plan carries the mode actually used. */
enum class SweepMode { AUTO, STRAIGHT, ALONG_SLOPE, FOLLOW_CONTOURS }

/**
 * A set of lines over an area.
 * @property bearingDeg direction of the lines (straight modes), degrees clockwise from north, in [0, 180) when chosen
 *   automatically; for contour plans the mean contour direction (informational).
 * @property terrain where the elevation came from (null for plain straight lines)
 * @property estimatedSeconds walking time estimate (Tobler on the elevation data when there is any), 0 when unknown
 */
data class SweepPlan(
    val bearingDeg: Double,
    val spacingM: Double,
    val lines: List<SweepLine>,
    val mode: SweepMode = SweepMode.STRAIGHT,
    val terrain: app.fieldtick.model.terrain.TerrainInfo? = null,
    val estimatedSeconds: Double = 0.0,
) {
    val totalLengthM: Double get() = lines.sumOf { it.lengthM }
}

sealed interface SweepResult {
    data class Ok(val plan: SweepPlan) : SweepResult
    enum class Failure : SweepResult { BAD_POLYGON, BAD_SPACING, TOO_MANY_LINES, NO_LINES, NO_ELEVATION }
}

/** Generates boustrophedon sweep lines clipped to a polygon (convex, concave, with holes). */
object SweepPlanner {
    const val MIN_SPACING_M = 0.5
    const val MAX_SPACING_M = 100.0
    const val MAX_LINES = 5_000

    /** Pieces shorter than this are dropped: nobody walks 80 cm. */
    const val MIN_LINE_M = 1.0

    /**
     * @param spacingM distance between neighbouring lines
     * @param bearingDeg direction of the lines; null = automatic ([autoBearing])
     * @param startNear when given, the order and first direction are chosen so the first line starts as close to
     *   this position as possible (it only picks among the four mirror orders of the same line set)
     */
    fun plan(polygon: GeoPolygon, spacingM: Double, bearingDeg: Double? = null, startNear: GeoPoint? = null): SweepResult {
        if (!polygon.isUsable) return SweepResult.Failure.BAD_POLYGON
        if (!spacingM.isFinite() || spacingM < MIN_SPACING_M || spacingM > MAX_SPACING_M) return SweepResult.Failure.BAD_SPACING
        val rings = polygon.openRings()
        val proj = LocalProjection.around(rings.first())
        val planar = rings.map { r -> r.map(proj::toXY) }
        val bearing = bearingDeg?.takeIf { it.isFinite() }?.let(::normalize360) ?: autoBearingPlanar(planar.first())
        val rad = Math.toRadians(bearing)
        val ux = sin(rad)
        val uy = cos(rad)
        val vx = cos(rad)
        val vy = -sin(rad)
        // Rotated frame: u along the lines, v across them.
        val ru = planar.map { r -> r.map { DoubleArray(2).also { a -> a[0] = it.x * ux + it.y * uy; a[1] = it.x * vx + it.y * vy } } }
        var vMin = Double.MAX_VALUE
        var vMax = -Double.MAX_VALUE
        for (p in ru.first()) { vMin = minOf(vMin, p[1]); vMax = maxOf(vMax, p[1]) }
        val extent = vMax - vMin
        if (extent <= 0.0) return SweepResult.Failure.NO_LINES
        // 5 cm of slack: a rectangle that is 40 m plus coordinate rounding still takes 10 tracks of 4 m, not 11.
        val tracks = ceil((extent - 0.05) / spacingM).toInt().coerceAtLeast(1)
        if (tracks > MAX_LINES) return SweepResult.Failure.TOO_MANY_LINES
        // Centre the lines so both edges of the area get the same margin.
        val v0 = vMin + (extent - (tracks - 1) * spacingM) / 2.0

        // Per track: intervals [u0, u1] (ascending).
        val perTrack = ArrayList<List<DoubleArray>>(tracks)
        var pieces = 0
        for (k in 0 until tracks) {
            val c = v0 + k * spacingM
            val xs = ArrayList<Double>()
            for (ring in ru) {
                var q = ring.size - 1
                for (i in ring.indices) {
                    val a = ring[i]
                    val b = ring[q]
                    if ((a[1] <= c) != (b[1] <= c)) xs += a[0] + (c - a[1]) / (b[1] - a[1]) * (b[0] - a[0])
                    q = i
                }
            }
            xs.sort()
            val iv = ArrayList<DoubleArray>()
            var m = 0
            while (m + 1 < xs.size) {
                if (xs[m + 1] - xs[m] >= MIN_LINE_M) iv += doubleArrayOf(xs[m], xs[m + 1], c)
                m += 2
            }
            perTrack += iv
            pieces += iv.size
        }
        if (pieces == 0) return SweepResult.Failure.NO_LINES
        if (pieces > MAX_LINES) return SweepResult.Failure.TOO_MANY_LINES

        fun order(reverseTracks: Boolean, flipFirst: Boolean): List<SweepLine> {
            val out = ArrayList<SweepLine>(pieces)
            val seq = if (reverseTracks) (tracks - 1 downTo 0) else (0 until tracks)
            var parity = if (flipFirst) 1 else 0
            for (k in seq) {
                val iv = perTrack[k]
                if (iv.isEmpty()) continue
                val ordered = if (parity == 0) iv else iv.asReversed()
                for (seg in ordered) {
                    val fwd = parity == 0
                    val uA = if (fwd) seg[0] else seg[1]
                    val uB = if (fwd) seg[1] else seg[0]
                    val c = seg[2]
                    val a = toGeo(proj, uA, c, ux, uy, vx, vy)
                    val b = toGeo(proj, uB, c, ux, uy, vx, vy)
                    out += SweepLine(out.size, k, a, b, abs(seg[1] - seg[0]))
                }
                parity = 1 - parity
            }
            return out
        }

        val variants = listOf(false to false, false to true, true to false, true to true)
        val chosen = if (startNear == null || !startNear.isValid) variants[0] else {
            variants.minBy { (r, f) ->
                val first = order(r, f).first().start
                Geo.distanceM(startNear, first)
            }
        }
        return SweepResult.Ok(SweepPlan(bearing, spacingM, order(chosen.first, chosen.second)))
    }

    private fun toGeo(proj: LocalProjection, u: Double, v: Double, ux: Double, uy: Double, vx: Double, vy: Double): GeoPoint {
        // Inverse of the rotation: the frame is orthonormal.
        val x = u * ux + v * vx
        val y = u * uy + v * vy
        return proj.toGeo(LocalProjection.Pt(x, y))
    }

    /** The line direction that needs the fewest parallel tracks: along the long axis of the area. Degrees [0, 180). */
    fun autoBearing(polygon: GeoPolygon): Double? {
        if (!polygon.isUsable) return null
        val ring = polygon.openRings().first()
        val proj = LocalProjection.around(ring)
        return autoBearingPlanar(ring.map(proj::toXY))
    }

    private fun autoBearingPlanar(ring: List<LocalProjection.Pt>): Double {
        val candidates = ArrayList<Double>()
        var d = 0.0
        while (d < 180.0) { candidates += d; d += 5.0 }
        // The longest edges: a rectangle or a straight-sided dump aligns exactly with one of them.
        val edges = ring.indices.map { i ->
            val a = ring[i]
            val b = ring[(i + 1) % ring.size]
            val len = hypot(b.x - a.x, b.y - a.y)
            len to normalize180(Math.toDegrees(Math.atan2(b.x - a.x, b.y - a.y)))
        }.sortedByDescending { it.first }.take(64)
        for ((_, brg) in edges) candidates += brg
        var best = 0.0
        var bestExtent = Double.MAX_VALUE
        for (cand in candidates.distinct().sorted()) {
            val rad = Math.toRadians(cand)
            val vx = cos(rad)
            val vy = -sin(rad)
            var lo = Double.MAX_VALUE
            var hi = -Double.MAX_VALUE
            for (p in ring) {
                val v = p.x * vx + p.y * vy
                if (v < lo) lo = v
                if (v > hi) hi = v
            }
            val extent = hi - lo
            if (extent < bestExtent - 1e-6) { bestExtent = extent; best = cand }
        }
        return best
    }

    private fun normalize360(d: Double): Double { val v = d % 360.0; return if (v < 0) v + 360.0 else v }
    private fun normalize180(d: Double): Double { val v = normalize360(d) % 180.0; return v }
}

/** How much of each line is covered, and which line is next. */
object SweepProgress {
    const val DONE_FRACTION = 0.8
    const val SAMPLE_STEP_M = 1.5

    /** Fraction (0..1) of [line] whose sample points fall on covered cells. */
    fun fraction(line: SweepLine, covered: CoverageLookup, stepM: Double = SAMPLE_STEP_M): Double {
        val n = Polyline.intervals(line.lengthM, stepM)
        val pts = if (line.points.size == 2) null else Polyline.sample(line.points, n)
        var hit = 0
        for (i in 0..n) {
            val p = pts?.get(i) ?: lerp(line.start, line.end, i.toDouble() / n)
            if (covered.isCovered(CoverageGrid.cellOf(p))) hit++
        }
        return hit.toDouble() / (n + 1)
    }

    fun fractions(plan: SweepPlan, covered: CoverageLookup): DoubleArray =
        DoubleArray(plan.lines.size) { fraction(plan.lines[it], covered) }

    /**
     * The next line to walk: the first line of [order] (walking order, e.g. one member's assigned lines) whose
     * coverage is below [doneFraction]. Null when all of them are done.
     */
    /** A lane the walker reached the far end of counts as done from this coverage, even below [DONE_FRACTION]. */
    const val PASSED_MIN_FRACTION = 0.4

    /** How close to the end (fraction of the line's length) a fix has to be to count as "at the end". */
    const val END_ALONG = 0.97

    /**
     * True when [position] is at the far end of the open [line] (within [toleranceM] of it sideways) and at least
     * [PASSED_MIN_FRACTION] of it was covered: the lane was walked even if GNSS jitter, a slow footprint or a short
     * cut left holes in the coverage. Closed rings are never "passed": they are done by their coverage alone.
     */
    fun walkedPastEnd(line: SweepLine, fraction: Double, position: GeoPoint, toleranceM: Double): Boolean {
        if (line.closed || !position.isValid || fraction < PASSED_MIN_FRACTION) return false
        val fix = Polyline.nearest(position, line.points)
        return fix.along >= END_ALONG && fix.distanceM <= toleranceM
    }

    /** [fractions] with every lane in [passed] raised to at least [DONE_FRACTION] (the "is it done" view; not for percentages). */
    fun withPassed(fractions: DoubleArray, passed: Set<Int>): DoubleArray {
        if (passed.isEmpty()) return fractions
        val out = fractions.copyOf()
        for (i in passed) if (i in out.indices && out[i] < DONE_FRACTION) out[i] = DONE_FRACTION
        return out
    }

    fun next(fractions: DoubleArray, order: List<Int>, doneFraction: Double = DONE_FRACTION): Int? =
        order.firstOrNull { it in fractions.indices && fractions[it] < doneFraction }

    fun doneCount(fractions: DoubleArray, order: List<Int>, doneFraction: Double = DONE_FRACTION): Int =
        order.count { it in fractions.indices && fractions[it] >= doneFraction }

    /** Linear interpolation in the local plane (short lines; antimeridian-safe via the projection). */
    fun lerp(a: GeoPoint, b: GeoPoint, t: Double): GeoPoint {
        val dLon = Geo.wrapLonDelta(b.lon - a.lon)
        return GeoPoint(a.lat + (b.lat - a.lat) * t, Geo.wrapLon(a.lon + dLon * t))
    }
}

/** Audio / UI events of the sweep helper. */
sealed interface SweepCue {
    /**
     * Start walking line number [ordinal] (1-based among this walker's lines) of [total]. [ring] marks a closed contour;
     * [deltaM] is the whole metres of ground height gained (positive) or lost since the previous line of this walker, 0 when
     * the plan has no elevation or the change is under a metre.
     */
    data class NextLine(val lineIndex: Int, val ordinal: Int, val total: Int, val ring: Boolean = false, val deltaM: Int = 0) : SweepCue

    /** Walked [offsetM] metres off the line; [lineIsOnRight] tells which way to steer. */
    data class OffLine(val offsetM: Double, val lineIsOnRight: Boolean) : SweepCue

    /** Back on the line after an [OffLine] cue. */
    data object BackOnLine : SweepCue

    data object AllDone : SweepCue
}

/**
 * Rate-limited cue generator. Feed it the position and the current coverage fractions; it returns the cues to
 * announce now. Hysteresis keeps it from nagging: off-line fires when the lateral error exceeds
 * `max(spacing / 2, 3 m)` for [driftHoldMs] and again at most every [driftRepeatMs]; "back on line" fires once.
 */
class SweepCueTracker(
    private val plan: SweepPlan,
    private val order: List<Int>,
    private val driftHoldMs: Long = 4_000,
    private val driftRepeatMs: Long = 20_000,
) {
    private var announcedLine: Int? = null
    private var offSince: Long? = null
    private var lastDriftCue: Long? = null
    private var wasOff = false
    private var finished = false

    /** The line the walker should be on now (first not-done line), or null when finished. */
    var currentLine: Int? = null
        private set

    fun update(nowMs: Long, position: GeoPoint?, fractions: DoubleArray, passed: Set<Int> = emptySet()): List<SweepCue> {
        val cues = ArrayList<SweepCue>(2)
        val next = SweepProgress.next(SweepProgress.withPassed(fractions, passed), order)
        currentLine = next
        if (next == null) {
            if (!finished && order.isNotEmpty()) { finished = true; cues += SweepCue.AllDone }
            return cues
        }
        finished = false
        if (announcedLine != next) {
            announcedLine = next
            offSince = null
            wasOff = false
            val ordinal = order.indexOf(next) + 1
            val here = plan.lines[next]
            val prev = order.getOrNull(ordinal - 2)?.let { plan.lines.getOrNull(it) }
            val delta = if (here.elevationM != null && prev?.elevationM != null) Math.round(here.elevationM - prev.elevationM).toInt() else 0
            cues += SweepCue.NextLine(next, ordinal, order.size, here.closed, delta)
        }
        if (position != null && position.isValid) {
            val line = plan.lines[next]
            val fix = Polyline.nearest(position, line.points)
            // Beyond the ends of an open line the "off-line" distance would measure the approach, not the drift: ignore it there.
            val lateral = if (line.closed || (fix.along > 0.0 && fix.along < 1.0)) fix.distanceM else 0.0
            val limit = maxOf(plan.spacingM / 2.0, 3.0)
            if (lateral > limit) {
                val since = offSince ?: nowMs.also { offSince = it }
                if (nowMs - since >= driftHoldMs && (lastDriftCue?.let { nowMs - it >= driftRepeatMs } ?: true)) {
                    lastDriftCue = nowMs
                    wasOff = true
                    // The point is on the right of travel when the signed offset is positive, so the line is on the left.
                    cues += SweepCue.OffLine(lateral, lineIsOnRight = fix.signedOffsetM < 0)
                }
            } else {
                offSince = null
                if (wasOff) { wasOff = false; cues += SweepCue.BackOnLine }
            }
        }
        return cues
    }
}

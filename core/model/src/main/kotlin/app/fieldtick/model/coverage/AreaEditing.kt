package app.fieldtick.model.coverage

import app.fieldtick.model.chart.Series
import app.fieldtick.model.terrain.ElevationSample
import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/*
 * Pure logic behind the area tools of the Map tab: the polygon editor (draw, move, delete, insert, undo), the
 * boundary walk (a GPS track becomes a polygon) and the circle. No Android, no map engine: the UI only draws handles
 * and forwards gestures.
 */

/** Geometry helpers for editable rings. */
object RingGeometry {
    /** Length of the closed ring in metres (an open path of two points counts once). */
    fun perimeterM(points: List<GeoPoint>): Double {
        if (points.size < 2) return 0.0
        var s = 0.0
        for (i in 0 until points.size - 1) s += Geo.distanceM(points[i], points[i + 1])
        if (points.size >= 3) s += Geo.distanceM(points.last(), points.first())
        return s
    }

    fun midpoint(a: GeoPoint, b: GeoPoint): GeoPoint =
        GeoPoint((a.lat + b.lat) / 2, LocalProjection.wrapLon(a.lon + LocalProjection.wrapLonDelta(b.lon - a.lon) / 2))

    /**
     * Whether two non-adjacent edges of the closed ring cross (a bow-tie). Edges that only touch at a shared corner are
     * fine. O(n squared), which is cheap for the few dozen corners a hand-edited area has.
     */
    fun selfIntersects(points: List<GeoPoint>): Boolean {
        val n = points.size
        if (n < 4) return false
        val proj = LocalProjection.around(points)
        val p = points.map(proj::toPoint)
        for (i in 0 until n) {
            val a1 = p[i]
            val a2 = p[(i + 1) % n]
            for (j in i + 1 until n) {
                // Neighbouring edges share a corner.
                if (j == i + 1 || (i == 0 && j == n - 1)) continue
                if (properlyIntersect(a1, a2, p[j], p[(j + 1) % n])) return true
            }
        }
        return false
    }

    private fun cross(o: LocalProjection.Pt, a: LocalProjection.Pt, b: LocalProjection.Pt) = (a.x - o.x) * (b.y - o.y) - (a.y - o.y) * (b.x - o.x)

    private fun properlyIntersect(a: LocalProjection.Pt, b: LocalProjection.Pt, c: LocalProjection.Pt, d: LocalProjection.Pt): Boolean {
        val d1 = cross(c, d, a)
        val d2 = cross(c, d, b)
        val d3 = cross(a, b, c)
        val d4 = cross(a, b, d)
        if (((d1 > 0 && d2 < 0) || (d1 < 0 && d2 > 0)) && ((d3 > 0 && d4 < 0) || (d3 < 0 && d4 > 0))) return true
        // Collinear overlap or a corner lying on another edge counts too (within 1 cm).
        fun onSeg(p: LocalProjection.Pt, q: LocalProjection.Pt, r: LocalProjection.Pt, tol: Double = 0.01) =
            kotlin.math.abs(cross(p, q, r)) <= tol * max(1.0, hypot(q.x - p.x, q.y - p.y)) &&
                r.x >= min(p.x, q.x) - tol && r.x <= max(p.x, q.x) + tol && r.y >= min(p.y, q.y) - tol && r.y <= max(p.y, q.y) + tol
        return onSeg(c, d, a) || onSeg(c, d, b) || onSeg(a, b, c) || onSeg(a, b, d)
    }
}

/**
 * The polygon editor as an immutable state machine: every operation returns the next state. Gestures that change the
 * ring in many small steps (dragging a corner) call [checkpoint] once and then [moveLive] without history.
 *
 * @property holes carried unchanged (the editor edits the outer ring)
 */
data class AreaEditor(
    val points: List<GeoPoint> = emptyList(),
    val holes: List<List<GeoPoint>> = emptyList(),
    private val undoStack: List<List<GeoPoint>> = emptyList(),
    private val redoStack: List<List<GeoPoint>> = emptyList(),
) {
    val size: Int get() = points.size
    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()

    /** The area being edited, null below three corners. */
    val polygon: GeoPolygon? get() = if (points.size >= 3) GeoPolygon(points, holes).takeIf { it.isUsable } else null
    val areaM2: Double get() = polygon?.let(Geo::areaM2) ?: 0.0
    val perimeterM: Double get() = RingGeometry.perimeterM(points)
    val selfIntersecting: Boolean get() = RingGeometry.selfIntersects(points)

    /** Saving needs three corners and a real area (the same floor as the sweep helper). */
    val canFinish: Boolean get() = polygon != null && areaM2 >= MIN_AREA_M2

    /** Number of midpoint handles: one per edge (the closing edge only from three corners). */
    val midpointCount: Int get() = when { points.size < 2 -> 0; points.size == 2 -> 1; else -> points.size }

    fun midpoint(edge: Int): GeoPoint? =
        if (edge in 0 until midpointCount) RingGeometry.midpoint(points[edge], points[(edge + 1) % points.size]) else null

    private fun commit(next: List<GeoPoint>): AreaEditor =
        copy(points = next, undoStack = (undoStack + listOf(points)).takeLast(MAX_HISTORY), redoStack = emptyList())

    /** Adds a corner at the end of the ring. */
    fun add(p: GeoPoint): AreaEditor = if (!p.isValid || points.size >= MAX_CORNERS) this else commit(points + p)

    /** Moves a corner in one undoable step. */
    fun move(index: Int, p: GeoPoint): AreaEditor =
        if (index !in points.indices || !p.isValid) this else commit(points.toMutableList().also { it[index] = p })

    /** Starts a drag: records the current ring as one undo step. */
    fun checkpoint(): AreaEditor = copy(undoStack = (undoStack + listOf(points)).takeLast(MAX_HISTORY), redoStack = emptyList())

    /** Moves a corner without recording history (between [checkpoint] and the end of the drag). */
    fun moveLive(index: Int, p: GeoPoint): AreaEditor =
        if (index !in points.indices || !p.isValid) this else copy(points = points.toMutableList().also { it[index] = p })

    fun delete(index: Int): AreaEditor =
        if (index !in points.indices) this else commit(points.toMutableList().also { it.removeAt(index) })

    /** Inserts a corner on [edge] (between corner `edge` and the next) at its middle, or at [at]. The new corner has index `edge + 1`. */
    fun insertOnEdge(edge: Int, at: GeoPoint? = null): AreaEditor {
        val mid = at ?: midpoint(edge) ?: return this
        if (points.size >= MAX_CORNERS) return this
        return commit(points.toMutableList().also { it.add(edge + 1, mid) })
    }

    fun undo(): AreaEditor {
        val prev = undoStack.lastOrNull() ?: return this
        return copy(points = prev, undoStack = undoStack.dropLast(1), redoStack = redoStack + listOf(points))
    }

    fun redo(): AreaEditor {
        val next = redoStack.lastOrNull() ?: return this
        return copy(points = next, redoStack = redoStack.dropLast(1), undoStack = undoStack + listOf(points))
    }

    /** Index of the corner nearest to [p] within [maxM], else null. */
    fun nearestCorner(p: GeoPoint, maxM: Double): Int? =
        points.indices.minByOrNull { Geo.distanceM(points[it], p) }?.takeIf { Geo.distanceM(points[it], p) <= maxM }

    companion object {
        const val MIN_AREA_M2 = 20.0
        const val MAX_CORNERS = 500
        const val MAX_HISTORY = 100

        fun of(polygon: GeoPolygon): AreaEditor {
            val ring = if (polygon.outer.size >= 2 && polygon.outer.first() == polygon.outer.last()) polygon.outer.dropLast(1) else polygon.outer
            return AreaEditor(ring, polygon.holes)
        }
    }
}

/** A position of a boundary walk. */
data class WalkFix(val lat: Double, val lon: Double, val accuracyM: Float, val altitudeM: Double? = null, val tMs: Long = 0)

/** Why a walk did not become an area. */
enum class BoundaryFailure { TOO_FEW_POINTS, TOO_SMALL }

sealed interface BoundaryOutcome {
    data class Ok(val result: BoundaryResult) : BoundaryOutcome
    data class Failed(val reason: BoundaryFailure) : BoundaryOutcome
}

/**
 * @property closingGapM how far the walk ended from where it started (the ring is closed with a straight edge)
 * @property medianAccuracyM median horizontal accuracy of the kept fixes
 */
data class BoundaryResult(
    val polygon: GeoPolygon,
    val closingGapM: Double,
    val medianAccuracyM: Double,
    val walkedM: Double,
    val rawPoints: Int,
    val elevations: List<ElevationSample>,
)

/**
 * Collects the fixes of a boundary walk. Fixes worse than [maxAccuracyM] and fixes closer than [minStepM] to the last
 * kept one are dropped; [finish] simplifies (Douglas-Peucker) and closes the ring.
 */
class BoundaryRecorder(private val maxAccuracyM: Float = MAX_ACCURACY_M, private val minStepM: Double = MIN_STEP_M) {
    private val kept = ArrayList<WalkFix>()
    private var walked = 0.0

    val count: Int get() = kept.size
    val walkedM: Double get() = walked
    val fixes: List<WalkFix> get() = kept
    val lastAccuracyM: Float? get() = kept.lastOrNull()?.accuracyM

    /** Returns true when the fix was kept. */
    fun add(f: WalkFix): Boolean {
        if (!GeoPoint(f.lat, f.lon).isValid || !f.accuracyM.isFinite() || f.accuracyM > maxAccuracyM) return false
        val last = kept.lastOrNull()
        if (last != null) {
            val d = Geo.distanceM(last.lat, last.lon, f.lat, f.lon)
            if (d < minStepM) return false
            walked += d
        }
        kept += f
        return true
    }

    fun clear() { kept.clear(); walked = 0.0 }

    fun finish(toleranceM: Double = TOLERANCE_M, maxPoints: Int = MAX_POINTS): BoundaryOutcome {
        if (kept.size < 3) return BoundaryOutcome.Failed(BoundaryFailure.TOO_FEW_POINTS)
        val raw = kept.map { GeoPoint(it.lat, it.lon) }
        val ring = BoundaryWalk.simplifyClosed(raw, toleranceM, maxPoints)
        val polygon = GeoPolygon(ring)
        if (!polygon.isUsable || Geo.areaM2(polygon) < AreaEditor.MIN_AREA_M2) return BoundaryOutcome.Failed(BoundaryFailure.TOO_SMALL)
        val medianAccuracyM = Series.upperMedian(DoubleArray(kept.size) { kept[it].accuracyM.toDouble() })
        return BoundaryOutcome.Ok(
            BoundaryResult(
                polygon = polygon,
                closingGapM = Geo.distanceM(raw.first(), raw.last()),
                medianAccuracyM = medianAccuracyM,
                walkedM = walked,
                rawPoints = raw.size,
                elevations = thin(kept.mapNotNull { f -> f.altitudeM?.takeIf { it.isFinite() }?.let { ElevationSample(f.lat, f.lon, it) } }),
            ),
        )
    }

    /** The area keeps at most [MAX_ELEVATIONS] altitudes, evenly spread along the walk (the rim is what a walk measures). */
    private fun thin(all: List<ElevationSample>): List<ElevationSample> {
        if (all.size <= MAX_ELEVATIONS) return all
        val step = all.size.toDouble() / MAX_ELEVATIONS
        return List(MAX_ELEVATIONS) { all[(it * step).toInt().coerceAtMost(all.size - 1)] }
    }

    companion object {
        const val MAX_ELEVATIONS = 400
        const val MAX_ACCURACY_M = 15f
        const val MIN_STEP_M = 1.0
        const val TOLERANCE_M = 2.0
        /** The group's sweep plan event holds at most 500 points. */
        const val MAX_POINTS = 500
    }
}

object BoundaryWalk {
    /**
     * Douglas-Peucker on the closed ring: the first point is repeated at the end so the closing edge is respected, then
     * the copy is dropped. When more than [maxPoints] remain the tolerance grows by half until it fits.
     */
    fun simplifyClosed(points: List<GeoPoint>, toleranceM: Double, maxPoints: Int = BoundaryRecorder.MAX_POINTS): List<GeoPoint> {
        val open = openRing(points)
        if (open.size <= 3) return open
        val ring = ClosedRing(open, LocalProjection.around(open))
        var tol = toleranceM.coerceAtLeast(0.0)
        var kept: List<GeoPoint>
        do {
            kept = ring.simplified(tol)
            tol = if (tol <= 0.0) 0.5 else tol * 1.5
        } while (kept.size > maxPoints)
        return kept
    }

    /** The ring without a repeated closing vertex. */
    fun openRing(points: List<GeoPoint>): List<GeoPoint> =
        if (points.size >= 2 && points.first() == points.last()) points.dropLast(1) else points

    /**
     * A ring projected once on [proj]'s plane (first point repeated at the end so the closing edge is respected); the one
     * close/project/Douglas-Peucker step shared by [simplifyClosed] and [PolygonSimplifier].
     */
    class ClosedRing(private val open: List<GeoPoint>, proj: LocalProjection) {
        private val path = open.map(proj::toPoint) + proj.toPoint(open.first())

        /** The vertices that stay at [toleranceM], in ring order, without the closing copy. */
        fun simplified(toleranceM: Double): List<GeoPoint> =
            douglasPeucker(path, toleranceM).dropLast(1).map { open[it] }
    }

    /** Indices (ascending, including both ends) of the points that stay. Iterative, so long walks cannot overflow the stack. */
    fun douglasPeucker(p: List<LocalProjection.Pt>, tolM: Double): List<Int> {
        val n = p.size
        if (n <= 2) return List(n) { it }
        val keep = BooleanArray(n)
        keep[0] = true; keep[n - 1] = true
        val stack = ArrayDeque<IntArray>()
        stack.addLast(intArrayOf(0, n - 1))
        while (stack.isNotEmpty()) {
            val (a, b) = stack.removeLast().let { it[0] to it[1] }
            if (b <= a + 1) continue
            var worst = -1.0
            var at = -1
            for (i in a + 1 until b) {
                val d = distToSegment(p[i], p[a], p[b])
                if (d > worst) { worst = d; at = i }
            }
            if (worst > tolM && at > 0) {
                keep[at] = true
                stack.addLast(intArrayOf(a, at)); stack.addLast(intArrayOf(at, b))
            }
        }
        return (0 until n).filter { keep[it] }
    }

    private fun distToSegment(p: LocalProjection.Pt, a: LocalProjection.Pt, b: LocalProjection.Pt): Double {
        val dx = b.x - a.x
        val dy = b.y - a.y
        val len2 = dx * dx + dy * dy
        val t = if (len2 <= 1e-12) 0.0 else (((p.x - a.x) * dx + (p.y - a.y) * dy) / len2).coerceIn(0.0, 1.0)
        return hypot(p.x - (a.x + t * dx), p.y - (a.y + t * dy))
    }
}

/** A circle around a point as a polygon. */
object CircleArea {
    const val MIN_RADIUS_M = 5.0
    const val MAX_RADIUS_M = 500.0
    const val MIN_SEGMENTS = 32
    const val MAX_SEGMENTS = 96

    /** Corners needed so the polygon's edges deviate from the circle by at most [sagittaM]. */
    fun segmentsFor(radiusM: Double, sagittaM: Double = 0.5): Int {
        val r = radiusM.coerceAtLeast(0.1)
        val ratio = (1.0 - sagittaM / r).coerceIn(-1.0, 1.0)
        val n = ceil(PI / acos(ratio)).toInt()
        return n.coerceIn(MIN_SEGMENTS, MAX_SEGMENTS)
    }

    /** Clockwise from north. Null for an invalid centre or radius. */
    fun polygon(center: GeoPoint, radiusM: Double): GeoPolygon? {
        if (!center.isValid || !radiusM.isFinite() || radiusM < MIN_RADIUS_M || radiusM > MAX_RADIUS_M) return null
        val n = segmentsFor(radiusM)
        return GeoPolygon(List(n) { Geo.destination(center, 360.0 * it / n, radiusM) })
    }
}

package app.fieldtick.model.terrain

import app.fieldtick.model.coverage.GeoPoint
import app.fieldtick.model.coverage.GeoPolygon
import app.fieldtick.model.coverage.LocalProjection
import app.fieldtick.model.coverage.Polyline
import app.fieldtick.model.coverage.SweepLine
import app.fieldtick.model.coverage.SweepMode
import app.fieldtick.model.coverage.SweepPlan
import app.fieldtick.model.coverage.SweepPlanner
import app.fieldtick.model.coverage.SweepResult
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** What to plan. [bearingDeg] is used by the straight mode only. */
data class SweepRequest(
    val polygon: GeoPolygon,
    val spacingM: Double,
    val mode: SweepMode = SweepMode.AUTO,
    val bearingDeg: Double? = null,
    val startNear: GeoPoint? = null,
)

/** One entry of the mode picker: the plan (with length and time) or why the mode is not available. */
data class ModePreview(val mode: SweepMode, val plan: SweepPlan?, val failure: SweepResult.Failure?)

/**
 * Elevation-aware sweep planner (pure Kotlin).
 *
 * - STRAIGHT: parallel straight lines ([SweepPlanner]).
 * - ALONG_SLOPE: parallel straight lines turned along the dominant contour direction, i.e. across the mean gradient
 *   (found by averaging the gradient *axis*, so the two flanks of a ridge agree instead of cancelling).
 * - FOLLOW_CONTOURS: level paths. Contours of the smoothed DEM (marching squares, Gaussian sigma = spacing / 2), clipped to
 *   the area, simplified to 1 m. Levels are chosen greedily: the step to the next level starts from spacing * sin(slope)
 *   (that is the surface distance between two levels on a plane) and is then corrected by *measuring* the 95th percentile
 *   of the 3D distance from the new contour to the previous one, so the widest gaps (where coverage would be missed) stay
 *   within about 10 % of the spacing; the steeper parts end up a little denser, which is the safe side. Ground flatter than
 *   5 degrees has no usable contours: it is swept with straight lines (clipped to the flat ground), so a plateau, a pit
 *   floor or a field in front of a heap is still covered. Closed contours are rings (walked in one direction, starting at
 *   the vertex nearest the previous line), open ones are walked back and forth in level order.
 * - AUTO: no usable DEM or mean slope below 8 degrees is STRAIGHT; a one-directional slope is ALONG_SLOPE; heaps and
 *   anything complex are FOLLOW_CONTOURS.
 *
 * Everything is deterministic: same inputs, same lines.
 */
object TerrainSweepPlanner {
    const val FLAT_SLOPE_DEG = 5.0
    const val AUTO_FLAT_MEAN_DEG = 8.0
    const val COHERENT = 0.75
    const val SIMPLIFY_M = 1.0

    /** Gap percentile that must stay within [GAP_TOLERANCE] x spacing. */
    private const val GAP_QUANTILE = 0.95
    private const val GAP_TOLERANCE = 1.10
    private const val MAX_WORKING_NODES = 700
    private const val MAX_LEVELS = 3000

    fun plan(req: SweepRequest, dem: DemGrid?, info: TerrainInfo?): SweepResult {
        val polygon = req.polygon
        if (!polygon.isUsable) return SweepResult.Failure.BAD_POLYGON
        if (!req.spacingM.isFinite() || req.spacingM < SweepPlanner.MIN_SPACING_M || req.spacingM > SweepPlanner.MAX_SPACING_M) return SweepResult.Failure.BAD_SPACING
        val ctx = if (dem != null) Ctx.build(req, dem) else null
        val mode = when (req.mode) {
            SweepMode.AUTO -> when {
                ctx == null -> SweepMode.STRAIGHT
                ctx.meanSlopeDeg < AUTO_FLAT_MEAN_DEG -> SweepMode.STRAIGHT
                ctx.coherence >= COHERENT -> SweepMode.ALONG_SLOPE
                else -> SweepMode.FOLLOW_CONTOURS
            }
            else -> req.mode
        }
        if (mode != SweepMode.STRAIGHT && ctx == null) return SweepResult.Failure.NO_ELEVATION
        return when (mode) {
            SweepMode.STRAIGHT, SweepMode.AUTO -> straight(req, ctx, info, SweepMode.STRAIGHT, req.bearingDeg)
            SweepMode.ALONG_SLOPE -> straight(req, ctx, info, SweepMode.ALONG_SLOPE, ctx!!.contourBearingDeg)
            SweepMode.FOLLOW_CONTOURS -> contours(req, ctx!!, info)
        }
    }

    /** Mean slope in degrees of the ground inside [polygon] (what Automatic looks at; smoothing follows [spacingM]), null without usable elevation. */
    fun meanSlopeDeg(polygon: GeoPolygon, dem: DemGrid?, spacingM: Double = 4.0): Double? {
        if (dem == null || !polygon.isUsable) return null
        return Ctx.build(SweepRequest(polygon, spacingM, SweepMode.AUTO, null, null), dem)?.meanSlopeDeg
    }

    /** One preview per concrete mode, in picker order (straight, along the slope, follow contours). */
    fun previewAll(req: SweepRequest, dem: DemGrid?, info: TerrainInfo?): List<ModePreview> =
        listOf(SweepMode.STRAIGHT, SweepMode.ALONG_SLOPE, SweepMode.FOLLOW_CONTOURS).map { m ->
            when (val r = plan(req.copy(mode = m), dem, info)) {
                is SweepResult.Ok -> ModePreview(m, r.plan, null)
                is SweepResult.Failure -> ModePreview(m, null, r)
            }
        }

    /** Walking time of [lines] in order (transitions between them included), Tobler on [dem] when given, else the flat pace. */
    fun estimateSeconds(lines: List<SweepLine>, dem: DemGrid?): Double {
        if (lines.isEmpty()) return 0.0
        val all = lines.flatMap { it.points }
        val proj = LocalProjection.around(all)
        val local = dem?.let { d ->
            val xy = all.map(proj::toPoint)
            LocalDem.from(d, proj, xy.minOf { it.x } - 2, xy.minOf { it.y } - 2, xy.maxOf { it.x } + 2, xy.maxOf { it.y } + 2, max(d.cellSizeM, 2.0))
        }
        return toblerSeconds(lines.map { l -> l.points.map { val q = proj.toPoint(it); V2(q.x, q.y) } }, local)
    }

    // ---- straight modes ----------------------------------------------------------------------------------------

    private fun straight(req: SweepRequest, ctx: Ctx?, info: TerrainInfo?, mode: SweepMode, bearing: Double?): SweepResult {
        val r = SweepPlanner.plan(req.polygon, req.spacingM, bearing, req.startNear)
        val base = (r as? SweepResult.Ok)?.plan ?: return r
        val elev = ctx?.let { c -> base.lines.map { l -> c.meanElevation(l.points) } }
        val lines = if (elev == null) base.lines else base.lines.mapIndexed { i, l -> l.copy(elevationM = elev[i]) }
        val secs = ctx?.let { toblerSeconds(lines.map { l -> l.points.map { ctx.toV2(it) } }, it.smoothed) } ?: flatSeconds(lines)
        return SweepResult.Ok(base.copy(lines = lines, mode = mode, terrain = if (ctx != null) info else null, estimatedSeconds = secs))
    }

    private fun flatSeconds(lines: List<SweepLine>): Double {
        var total = 0.0
        for (l in lines) total += l.lengthM
        for (i in 1 until lines.size) total += app.fieldtick.model.coverage.Geo.distanceM(lines[i - 1].end, lines[i].start)
        return total / (FLAT_PACE_MS)
    }

    // ---- contours -----------------------------------------------------------------------------------------------

    private class Piece(val pts: List<V2>, val closed: Boolean, val level: Double, val flatComp: Int = -1)

    private class Cluster(val level: Double, val pieces: List<Piece>, val flat: Boolean)

    private fun contours(req: SweepRequest, ctx: Ctx, info: TerrainInfo?): SweepResult {
        val spacing = req.spacingM
        // A coarse DEM (30 m world tiles) cannot say anything about a piece shorter than one of its cells: that is noise.
        val minLen = max(max(2 * spacing, 6.0), ctx.smoothed.cell)
        // Flat patches shorter than this inside a steep contour are walked through (the flat straight lines cover them anyway).
        val bridgeM = max(2.5 * spacing, 8.0)
        val sm = ctx.smoothed
        val steepTan = tan(Math.toRadians(FLAT_SLOPE_DEG))

        // Steep nodes inside the area: the range of heights and the slope that sets the first step.
        var zMin = Double.MAX_VALUE
        var zMax = -Double.MAX_VALUE
        val sins = ArrayList<Double>()
        for (k in sm.z.indices) {
            if (!ctx.inside[k]) continue
            val t = ctx.slopeTan[k]
            if (t.isNaN() || t < steepTan) continue
            val z = sm.z[k].toDouble()
            zMin = minOf(zMin, z)
            zMax = maxOf(zMax, z)
            sins += RasterOps.sinOfTan(t.toDouble())
        }
        val clusters = ArrayList<Cluster>()
        if (sins.isNotEmpty() && zMax > zMin) {
            sins.sort()
            val s5 = max(quantile(sins, 0.05), 0.05)
            val maxPerLevel = 4_000
            fun piecesAt(level: Double): List<Piece> {
                val out = ArrayList<Piece>()
                for (path in Contours.extract(sm, level)) {
                    for (clipped in Contours.clip(path, ctx.rings)) {
                        for (run in ctx.steepRuns(clipped, bridgeM)) {
                            val simp = Contours.simplify(run, SIMPLIFY_M)
                            if (Contours.length(simp.pts) >= minLen) out += Piece(ctx.orient(simp), simp.closed, level)
                        }
                    }
                    if (out.size > maxPerLevel) break
                }
                return out
            }

            // First level: half a step above the lowest steep ground.
            var level = zMin + 0.5 * spacing * s5
            var first = piecesAt(level)
            var guard = 0
            while (first.isEmpty() && level < zMax && guard++ < 200) { level += 0.5 * spacing * s5; first = piecesAt(level) }
            if (first.isNotEmpty()) {
                clusters += Cluster(level, first, false)
                var prevLevel = level
                var prev = first
                var levels = 1
                while (levels++ < MAX_LEVELS && prevLevel < zMax) {
                    val est = spacing * max(quantile(sampleSins(prev, ctx), 0.05), 0.05)
                    // The next level that has steep ground at all (a shelf between two benches has none).
                    var probe = prevLevel + est
                    var firstCand: List<Piece> = emptyList()
                    var scans = 0
                    while (probe <= zMax + 0.25 * est && scans++ < 400) {
                        firstCand = piecesAt(probe)
                        if (firstCand.isNotEmpty()) break
                        probe += est
                    }
                    if (firstCand.isEmpty()) break
                    var dz = probe - prevLevel
                    var pick: Triple<Double, List<Piece>, Double>
                    if (dz > est * 1.01) {
                        // Jumped a shelf: nothing of the previous contour is near, so there is no gap to measure.
                        pick = Triple(dz, firstCand, spacing)
                    } else {
                        var best: Triple<Double, List<Piece>, Double>? = null
                        var cand: List<Piece> = firstCand
                        var last = Triple(dz, cand, gapQuantile(cand, prev, dz, spacing, ctx))
                        for (iter in 0 until 5) {
                            val gap = last.third
                            if (gap <= GAP_TOLERANCE * spacing) {
                                if (best == null || last.first > best.first) best = last
                                if (gap >= 0.9 * spacing) break
                            }
                            dz *= spacing / gap * (if (gap > spacing) 0.97 else 1.0)
                            cand = piecesAt(prevLevel + dz)
                            if (cand.isEmpty()) break
                            last = Triple(dz, cand, gapQuantile(cand, prev, dz, spacing, ctx))
                        }
                        pick = best ?: last
                    }
                    prevLevel += pick.first
                    prev = pick.second
                    clusters += Cluster(prevLevel, prev, false)
                }
            }
        }

        // Flat ground: straight lines clipped to the flat components.
        val flat = flatClusters(req, ctx, minLen)
        clusters += flat
        if (clusters.isEmpty()) return SweepResult.Failure.NO_LINES

        val ordered = route(clusters, req.startNear?.let { ctx.toV2(it) })
        if (ordered.isEmpty()) return SweepResult.Failure.NO_LINES
        if (ordered.size > SweepPlanner.MAX_LINES) return SweepResult.Failure.TOO_MANY_LINES
        val lines = ArrayList<SweepLine>(ordered.size)
        val clusterIndex = HashMap<Double, Int>()
        for ((i, o) in ordered.withIndex()) {
            val geo = o.pts.map { ctx.toGeo(it) }
            val track = clusterIndex.getOrPut(o.level) { clusterIndex.size }
            val closed = o.closed
            val fixed = if (closed && geo.first() != geo.last()) geo + geo.first() else geo
            lines += SweepLine(i, track, fixed, Polyline.lengthM(fixed), closed, o.level)
        }
        val hasContours = clusters.any { !it.flat }
        val secs = toblerSeconds(ordered.map { it.pts }, sm)
        return SweepResult.Ok(
            SweepPlan(ctx.contourBearingDeg, spacing, lines, if (hasContours) SweepMode.FOLLOW_CONTOURS else SweepMode.STRAIGHT, info, secs),
        )
    }

    private fun sampleSins(pieces: List<Piece>, ctx: Ctx): List<Double> {
        val out = ArrayList<Double>()
        for (p in pieces) for (s in samplePoints(p.pts, max(ctx.smoothed.cell, 2.0))) {
            val t = ctx.slopeTanAt(s.x, s.y)
            if (!t.isNaN()) out += RasterOps.sinOfTan(t)
        }
        out.sort()
        return if (out.isEmpty()) listOf(0.5) else out
    }

    /** 95th percentile of the 3D distance of [cand] to [prev] (points with no previous contour nearby are a new peak, ignored). */
    private fun gapQuantile(cand: List<Piece>, prev: List<Piece>, dz: Double, spacing: Double, ctx: Ctx): Double {
        val segA = ArrayList<V2>()
        val segB = ArrayList<V2>()
        for (p in prev) for (i in 1 until p.pts.size) { segA += p.pts[i - 1]; segB += p.pts[i] }
        val gaps = ArrayList<Double>()
        val step = max(spacing / 2, ctx.smoothed.cell)
        for (c in cand) for (s in samplePoints(c.pts, step)) {
            var h = Double.MAX_VALUE
            for (k in segA.indices) {
                val d = Contours.pointSegDist(s, segA[k], segB[k])
                if (d < h) h = d
            }
            if (h > 3 * spacing) continue
            gaps += sqrt(h * h + dz * dz)
        }
        if (gaps.isEmpty()) return spacing
        gaps.sort()
        return quantile(gaps, GAP_QUANTILE)
    }

    private fun samplePoints(pts: List<V2>, step: Double): List<V2> {
        val out = ArrayList<V2>()
        var carry = 0.0
        out += pts.first()
        for (i in 1 until pts.size) {
            val a = pts[i - 1]
            val b = pts[i]
            val len = hypot(b.x - a.x, b.y - a.y)
            var pos = step - carry
            while (pos <= len) {
                out += V2(a.x + (b.x - a.x) * pos / len, a.y + (b.y - a.y) * pos / len)
                pos += step
            }
            carry = len - (pos - step)
        }
        return out
    }

    private fun quantile(sorted: List<Double>, q: Double): Double {
        val pos = q * (sorted.size - 1)
        val lo = pos.toInt()
        val hi = minOf(lo + 1, sorted.size - 1)
        return sorted[lo] + (sorted[hi] - sorted[lo]) * (pos - lo)
    }

    // ---- flat ground ---------------------------------------------------------------------------------------------

    private fun flatClusters(req: SweepRequest, ctx: Ctx, minLen: Double): List<Cluster> {
        val sm = ctx.smoothed
        val steepTan = tan(Math.toRadians(FLAT_SLOPE_DEG))
        val n = sm.z.size
        val comp = IntArray(n) { -1 }
        val sizes = ArrayList<Int>()
        val zSum = ArrayList<Double>()
        for (k in 0 until n) {
            if (comp[k] != -1 || !ctx.inside[k]) continue
            val t = ctx.slopeTan[k]
            if (t.isNaN() || t >= steepTan) continue
            val id = sizes.size
            var count = 0
            var zs = 0.0
            val stack = ArrayDeque<Int>()
            stack.addLast(k)
            comp[k] = id
            while (stack.isNotEmpty()) {
                val c = stack.removeLast()
                count++
                zs += sm.z[c]
                val i = c % sm.w
                val j = c / sm.w
                for ((di, dj) in NEIGH) {
                    val ii = i + di
                    val jj = j + dj
                    if (ii < 0 || jj < 0 || ii >= sm.w || jj >= sm.h) continue
                    val nk = jj * sm.w + ii
                    if (comp[nk] != -1 || !ctx.inside[nk]) continue
                    val nt = ctx.slopeTan[nk]
                    if (nt.isNaN() || nt >= steepTan) continue
                    comp[nk] = id
                    stack.addLast(nk)
                }
            }
            sizes += count
            zSum += zs
        }
        if (sizes.isEmpty()) return emptyList()
        val minArea = max(4 * req.spacingM * req.spacingM, 40.0)
        val keep = sizes.indices.filter { sizes[it] * sm.cell * sm.cell >= minArea }
        if (keep.isEmpty()) return emptyList()
        val base = (SweepPlanner.plan(req.polygon, req.spacingM, null, null) as? SweepResult.Ok)?.plan ?: return emptyList()
        val perComp = HashMap<Int, ArrayList<Piece>>()
        val step = max(sm.cell / 2, 0.5)
        for (line in base.lines) {
            val pts = line.points.map { ctx.toV2(it) }
            val dense = samplePoints(pts, step)
            var runStart = -1
            var runComp = -1
            fun flush(endIdx: Int) {
                if (runStart >= 0 && runComp in keep) {
                    val seg = dense.subList(runStart, endIdx + 1)
                    if (Contours.length(seg) >= max(req.spacingM, 3.0)) {
                        val level = zSum[runComp] / sizes[runComp]
                        perComp.getOrPut(runComp) { ArrayList() } += Piece(seg, false, level, runComp)
                    }
                }
                runStart = -1
                runComp = -1
            }
            for ((idx, s) in dense.withIndex()) {
                val c = comp[sm.nearestIndex(s.x, s.y)]
                if (c != runComp) {
                    if (runStart >= 0) flush(idx - 1)
                    if (c != -1) { runStart = idx; runComp = c }
                }
            }
            if (runStart >= 0) flush(dense.size - 1)
        }
        return keep.mapNotNull { id ->
            val pieces = perComp[id] ?: return@mapNotNull null
            Cluster(zSum[id] / sizes[id], simplifyPieces(pieces), true)
        }
    }

    private fun simplifyPieces(p: List<Piece>): List<Piece> = p.map { Piece(Contours.simplify(Path2(it.pts, false), 0.25).pts, false, it.level, it.flatComp) }

    // ---- ordering ------------------------------------------------------------------------------------------------

    private class Ordered(val pts: List<V2>, val closed: Boolean, val level: Double)

    /** Walks the clusters in level order, ascending or descending, whichever needs the shorter transitions. */
    private fun route(clusters: List<Cluster>, start: V2?): List<Ordered> {
        val asc = clusters.sortedWith(compareBy<Cluster> { it.level }.thenBy { if (it.flat) 1 else 0 }.thenBy { it.pieces.first().pts.first().x }.thenBy { it.pieces.first().pts.first().y })
        val a = walk(asc, start)
        val d = walk(asc.asReversed(), start)
        return if (cost(d, start) < cost(a, start) - 1e-9) d else a
    }

    private fun cost(o: List<Ordered>, start: V2?): Double {
        var total = 0.0
        var cur = start
        for (l in o) {
            if (cur != null) total += hypot(l.pts.first().x - cur.x, l.pts.first().y - cur.y)
            cur = l.pts.last()
        }
        return total
    }

    private fun walk(clusters: List<Cluster>, start: V2?): List<Ordered> {
        val out = ArrayList<Ordered>()
        var cur = start
        for (c in clusters) {
            if (c.flat) {
                val runs = c.pieces
                val fwdStart = runs.first().pts.first()
                val revStart = runs.last().pts.last()
                val reverse = cur != null && dist(cur, revStart) < dist(cur, fwdStart) - 1e-9
                val seq = if (reverse) runs.asReversed().map { Piece(it.pts.asReversed(), false, it.level) } else runs
                for (p in seq) { out += Ordered(p.pts, false, p.level); cur = p.pts.last() }
                continue
            }
            val left = c.pieces.sortedWith(compareBy<Piece> { it.pts.first().x }.thenBy { it.pts.first().y }).toMutableList()
            while (left.isNotEmpty()) {
                var bestI = 0
                var bestD = Double.MAX_VALUE
                if (cur == null) bestI = 0 else for ((i, p) in left.withIndex()) {
                    val dd = if (p.closed) nearestVertex(p.pts, cur).second else minOf(dist(cur, p.pts.first()), dist(cur, p.pts.last()))
                    if (dd < bestD - 1e-9) { bestD = dd; bestI = i }
                }
                val p = left.removeAt(bestI)
                val o = if (p.closed) {
                    val k = if (cur == null) 0 else nearestVertex(p.pts, cur).first
                    Ordered(rotateRing(p.pts, k), true, p.level)
                } else {
                    val rev = cur != null && dist(cur, p.pts.last()) < dist(cur, p.pts.first()) - 1e-9
                    Ordered(if (rev) p.pts.asReversed() else p.pts, false, p.level)
                }
                out += o
                cur = o.pts.last()
            }
        }
        return out
    }

    private fun dist(a: V2, b: V2) = hypot(a.x - b.x, a.y - b.y)

    private fun nearestVertex(ring: List<V2>, p: V2): Pair<Int, Double> {
        var bi = 0
        var bd = Double.MAX_VALUE
        for (i in 0 until ring.size - 1) {
            val d = dist(ring[i], p)
            if (d < bd) { bd = d; bi = i }
        }
        return bi to bd
    }

    private fun rotateRing(ring: List<V2>, k: Int): List<V2> {
        if (k == 0) return ring
        val n = ring.size - 1
        val out = ArrayList<V2>(n + 1)
        for (i in 0 until n) out += ring[(k + i) % n]
        out += ring[k]
        return out
    }

    // ---- Tobler -------------------------------------------------------------------------------------------------

    /** Flat pace of Tobler's hiking function (6 exp(-3.5 * 0.05) km/h) in m/s. */
    const val FLAT_PACE_MS = 6.0 * 0.8394 / 3.6

    private fun toblerSeconds(lines: List<List<V2>>, dem: LocalDem?): Double {
        var secs = 0.0
        var cur: V2? = null
        fun leg(a: V2, b: V2) {
            val len = dist(a, b)
            if (len < 1e-6) return
            val n = Math.ceil(len / 2.0).toInt().coerceAtLeast(1)
            var prevZ = dem?.zAt(a.x, a.y) ?: Double.NaN
            for (k in 1..n) {
                val x = a.x + (b.x - a.x) * k / n
                val y = a.y + (b.y - a.y) * k / n
                val dx = len / n
                val z = dem?.zAt(x, y) ?: Double.NaN
                val slope = if (z.isNaN() || prevZ.isNaN()) 0.0 else ((z - prevZ) / dx).coerceIn(-1.0, 1.0)
                if (!z.isNaN()) prevZ = z
                val kmh = 6.0 * exp(-3.5 * abs(slope + 0.05))
                secs += dx / (max(kmh, 0.5) / 3.6)
            }
        }
        for (l in lines) {
            if (cur != null && l.isNotEmpty()) leg(cur, l.first())
            for (i in 1 until l.size) leg(l[i - 1], l[i])
            if (l.isNotEmpty()) cur = l.last()
        }
        return secs
    }

    private val NEIGH = listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)

    // ---- context ---------------------------------------------------------------------------------------------------

    /** The DEM resampled to the local plane and smoothed, with slope and orientation statistics of the area. */
    private class Ctx(
        val proj: LocalProjection,
        val rings: List<List<V2>>,
        val smoothed: LocalDem,
        val inside: BooleanArray,
        val slopeTan: FloatArray,
        val meanSlopeDeg: Double,
        val coherence: Double,
        val contourBearingDeg: Double,
    ) {
        fun toV2(p: GeoPoint): V2 { val q = proj.toPoint(p); return V2(q.x, q.y) }
        fun toGeo(p: V2): GeoPoint = proj.toGeo(LocalProjection.Pt(p.x, p.y))

        fun slopeTanAt(x: Double, y: Double): Double {
            val s = slopeTan[smoothed.nearestIndex(x, y)]
            return if (s.isNaN()) Double.NaN else s.toDouble()
        }

        fun meanElevation(points: List<GeoPoint>): Double? {
            var s = 0.0
            var n = 0
            for (p in points) {
                val q = toV2(p)
                val z = smoothed.zAt(q.x, q.y)
                if (!z.isNaN()) { s += z; n++ }
            }
            return if (n == 0) null else s / n
        }

        /**
         * Splits [p] into the runs that lie on steep ground (vertex test); a closed path stays closed when all of it is steep.
         * Flat gaps of at most [bridgeM] metres between two steep runs are bridged, so a slope hovering at the threshold does not
         * chop a contour into dozens of fragments (each too short to keep, so the ground between them was lost).
         */
        fun steepRuns(p: Path2, bridgeM: Double = 0.0): List<Path2> {
            val hi = tan(Math.toRadians(FLAT_SLOPE_DEG))
            fun steepOf(pts: List<V2>): BooleanArray {
                val out = BooleanArray(pts.size)
                for (i in pts.indices) {
                    val t = slopeTanAt(pts[i].x, pts[i].y)
                    out[i] = !t.isNaN() && t >= hi
                }
                if (bridgeM > 0.0) bridge(pts, out, bridgeM)
                return out
            }
            var steep = steepOf(p.pts)
            if (steep.all { it }) return listOf(p)
            if (steep.none { it }) return emptyList()
            var pts = p.pts
            if (p.closed) {
                // Rotate to start on flat ground so no run wraps around the seam.
                val n = pts.size - 1
                val k = steep.indexOfFirst { !it }
                val rot = ArrayList<V2>(n + 1)
                for (i in 0 until n) rot += pts[(k + i) % n]
                rot += rot.first()
                pts = rot
                steep = steepOf(pts)
            }
            val out = ArrayList<Path2>()
            var cur = ArrayList<V2>()
            for (i in pts.indices) {
                if (steep[i]) cur += pts[i] else {
                    if (cur.size >= 2) out += Path2(cur, false)
                    cur = ArrayList()
                }
            }
            if (cur.size >= 2) out += Path2(cur, false)
            return out
        }

        /** Turns flat stretches of at most [maxLen] metres of path between two steep stretches into steep ones. */
        private fun bridge(pts: List<V2>, steep: BooleanArray, maxLen: Double) {
            var i = 0
            while (i < steep.size) {
                if (steep[i]) { i++; continue }
                var j = i
                while (j < steep.size && !steep[j]) j++
                // The flat stretch is [i, j); bridge when steep ground lies on both sides and the gap is short.
                if (i > 0 && j < steep.size) {
                    var len = 0.0
                    for (k in i - 1 until j) len += hypot(pts[k + 1].x - pts[k].x, pts[k + 1].y - pts[k].y)
                    if (len <= maxLen) for (k in i until j) steep[k] = true
                }
                i = j
            }
        }

        /** Closed rings are walked counter-clockwise so every ring turns the same way. */
        fun orient(p: Path2): List<V2> {
            if (!p.closed) return p.pts
            var a = 0.0
            for (i in 0 until p.pts.size - 1) a += p.pts[i].x * p.pts[i + 1].y - p.pts[i + 1].x * p.pts[i].y
            return if (a >= 0) p.pts else p.pts.asReversed()
        }

        companion object {
            fun build(req: SweepRequest, dem: DemGrid): Ctx? {
                val poly = req.polygon
                val ring0 = poly.outer.let { if (it.size >= 2 && it.first() == it.last()) it.dropLast(1) else it }
                val proj = LocalProjection.around(ring0)
                val rings = (listOf(poly.outer) + poly.holes).map { r ->
                    val open = if (r.size >= 2 && r.first() == r.last()) r.dropLast(1) else r
                    open.map { val q = proj.toPoint(it); V2(q.x, q.y) }
                }
                val minX = rings[0].minOf { it.x }
                val maxX = rings[0].maxOf { it.x }
                val minY = rings[0].minOf { it.y }
                val maxY = rings[0].maxOf { it.y }
                val extent = max(maxX - minX, maxY - minY)
                val spacing = req.spacingM
                val cell = maxOf(dem.cellSizeM, spacing / 3, extent / MAX_WORKING_NODES, 0.5)
                val sigma = max(spacing / 2, cell)
                val margin = 3 * sigma + 2 * cell
                val raw = LocalDem.from(dem, proj, minX - margin, minY - margin, maxX + margin, maxY + margin, cell)
                val sm = RasterOps.smooth(raw, sigma)
                val inside = RasterOps.insideMask(sm, rings)
                val (gx, gy) = RasterOps.gradient(sm)
                val slope = FloatArray(sm.z.size) { RasterOps.slopeTan(gx[it], gy[it]).toFloat() }
                var valid = 0
                var inCount = 0
                var slopeSum = 0.0
                var sC = 0.0
                var sS = 0.0
                var sW = 0.0
                for (k in sm.z.indices) {
                    if (!inside[k]) continue
                    inCount++
                    if (sm.z[k].isNaN() || slope[k].isNaN()) continue
                    valid++
                    val t = slope[k].toDouble()
                    slopeSum += atan(t)
                    val th = atan2(gy[k].toDouble(), gx[k].toDouble())
                    val w = t * t
                    sC += w * cos(2 * th)
                    sS += w * sin(2 * th)
                    sW += w
                }
                if (inCount == 0 || valid < 0.7 * inCount) return null
                val meanDeg = Math.toDegrees(slopeSum / valid)
                val coherence = if (sW <= 0) 0.0 else hypot(sC, sS) / sW
                // Dominant gradient axis (math angle, counter-clockwise from east); contours run across it.
                val axis = 0.5 * atan2(sS, sC)
                val contourMath = axis + PI / 2
                var bearing = (90.0 - Math.toDegrees(contourMath)) % 180.0
                if (bearing < 0) bearing += 180.0
                return Ctx(proj, rings, sm, inside, slope, meanDeg, coherence, bearing)
            }
        }
    }
}

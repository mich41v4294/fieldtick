package app.fieldtick.model.terrain

import kotlin.math.abs
import kotlin.math.hypot

/** A contour: [pts] in the local plane; for a closed one the last point equals the first. */
internal class Path2(val pts: List<V2>, val closed: Boolean)

internal object Contours {
    /**
     * Marching squares at height [level] over [d] (no data = no segment). Deterministic: crossings are identified by grid
     * edge, chains start at the lowest edge id. A grid edge id is 2 * (j * w + i) for the edge from node (i, j) to (i + 1, j)
     * and 2 * (j * w + i) + 1 for the one to (i, j + 1).
     */
    fun extract(d: LocalDem, level: Double): List<Path2> {
        val w = d.w
        val nbrA = HashMap<Int, Int>()
        val nbrB = HashMap<Int, Int>()
        fun link(a: Int, b: Int) {
            if (nbrA.putIfAbsent(a, b) != null) nbrB[a] = b
            if (nbrA.putIfAbsent(b, a) != null) nbrB[b] = a
        }
        val z = d.z
        for (j in 0 until d.h - 1) for (i in 0 until w - 1) {
            val bl = z[j * w + i]
            val br = z[j * w + i + 1]
            val tl = z[(j + 1) * w + i]
            val tr = z[(j + 1) * w + i + 1]
            if (bl.isNaN() || br.isNaN() || tl.isNaN() || tr.isNaN()) continue
            var c = 0
            if (bl >= level) c = c or 1
            if (br >= level) c = c or 2
            if (tr >= level) c = c or 4
            if (tl >= level) c = c or 8
            if (c == 0 || c == 15) continue
            val base = 2 * (j * w + i)
            val eB = base
            val eL = base + 1
            val eR = 2 * (j * w + i + 1) + 1
            val eT = 2 * ((j + 1) * w + i)
            when (c) {
                1, 14 -> link(eL, eB)
                2, 13 -> link(eB, eR)
                3, 12 -> link(eL, eR)
                4, 11 -> link(eR, eT)
                6, 9 -> link(eB, eT)
                7, 8 -> link(eL, eT)
                5, 10 -> {
                    val center = (bl + br + tl + tr) / 4.0
                    val centerIn = center >= level
                    // 5: bl and tr inside; 10: br and tl inside.
                    val joinCorners = if (c == 5) centerIn else !centerIn
                    if (c == 5) {
                        if (joinCorners) { link(eB, eR); link(eL, eT) } else { link(eL, eB); link(eR, eT) }
                    } else {
                        if (joinCorners) { link(eL, eB); link(eR, eT) } else { link(eB, eR); link(eL, eT) }
                    }
                }
            }
        }
        if (nbrA.isEmpty()) return emptyList()
        val ids = nbrA.keys.sorted()
        val used = HashSet<Int>()
        val out = ArrayList<Path2>()

        fun nextOf(cur: Int, prev: Int): Int {
            val a = nbrA[cur] ?: -1
            val b = nbrB[cur] ?: -1
            return if (a != -1 && a != prev) a else if (b != -1 && b != prev) b else -1
        }

        fun walk(start: Int, first: Int): List<Int> {
            val chain = arrayListOf(start)
            used += start
            var prev = start
            var cur = first
            while (cur != -1 && cur != start) {
                if (!used.add(cur)) break
                chain += cur
                val n = nextOf(cur, prev)
                prev = cur
                cur = n
            }
            return chain
        }

        fun pointOf(e: Int): V2 {
            val cellIdx = e / 2
            val i = cellIdx % w
            val j = cellIdx / w
            val a = z[cellIdx].toDouble()
            return if (e % 2 == 0) {
                val b = z[cellIdx + 1].toDouble()
                V2(d.xOf(i) + (level - a) / (b - a) * d.cell, d.yOf(j))
            } else {
                val b = z[cellIdx + w].toDouble()
                V2(d.xOf(i), d.yOf(j) + (level - a) / (b - a) * d.cell)
            }
        }
        // Open chains first (domain edge or no-data border), starting from their lowest end.
        for (e in ids) {
            if (e in used || nbrB.containsKey(e)) continue
            val chain = walk(e, nbrA[e]!!)
            out += Path2(chain.map(::pointOf), false)
        }
        for (e in ids) {
            if (e in used) continue
            val chain = walk(e, nbrA[e]!!)
            val pts = chain.map(::pointOf)
            out += Path2(pts + pts.first(), true)
        }
        return out.filter { it.pts.size >= 2 }
    }

    /** Douglas-Peucker; for a closed path the two farthest-apart anchor points keep the ring a ring. */
    fun simplify(p: Path2, tol: Double): Path2 {
        val pts = p.pts
        if (pts.size <= 3) return p
        if (!p.closed) return Path2(dp(pts, tol), false)
        val n = pts.size - 1
        var far = 0
        var best = -1.0
        for (i in 1 until n) {
            val dd = hypot(pts[i].x - pts[0].x, pts[i].y - pts[0].y)
            if (dd > best) { best = dd; far = i }
        }
        val a = dp(pts.subList(0, far + 1), tol)
        val b = dp(pts.subList(far, pts.size), tol)
        val merged = a + b.drop(1)
        return if (merged.size < 4) Path2(pts, true) else Path2(merged, true)
    }

    private fun dp(pts: List<V2>, tol: Double): List<V2> {
        val keep = BooleanArray(pts.size)
        keep[0] = true
        keep[pts.size - 1] = true
        val stack = ArrayDeque<IntArray>()
        stack.addLast(intArrayOf(0, pts.size - 1))
        while (stack.isNotEmpty()) {
            val (s, e) = stack.removeLast()
            if (e <= s + 1) continue
            var maxD = -1.0
            var idx = -1
            for (i in s + 1 until e) {
                val dist = pointSegDist(pts[i], pts[s], pts[e])
                if (dist > maxD) { maxD = dist; idx = i }
            }
            if (maxD > tol) {
                keep[idx] = true
                stack.addLast(intArrayOf(s, idx))
                stack.addLast(intArrayOf(idx, e))
            }
        }
        return pts.filterIndexed { i, _ -> keep[i] }
    }

    fun pointSegDist(p: V2, a: V2, b: V2): Double {
        val dx = b.x - a.x
        val dy = b.y - a.y
        val l2 = dx * dx + dy * dy
        val t = if (l2 <= 1e-12) 0.0 else (((p.x - a.x) * dx + (p.y - a.y) * dy) / l2).coerceIn(0.0, 1.0)
        return hypot(p.x - (a.x + t * dx), p.y - (a.y + t * dy))
    }

    /**
     * Pieces of [path] inside the polygon [rings] (even-odd). Crossings are computed exactly, so the pieces end on the
     * boundary. A closed path that never leaves the polygon stays closed.
     */
    fun clip(path: Path2, rings: List<List<V2>>): List<Path2> {
        val pts = path.pts
        // Fast path: every vertex inside and no edge crosses the boundary.
        val pieces = ArrayList<Path2>()
        var cur = ArrayList<V2>()
        var insideAll = true
        var anyInside = false
        for (s in 0 until pts.size - 1) {
            val a = pts[s]
            val b = pts[s + 1]
            val ts = crossings(a, b, rings)
            val bounds = ArrayList<Double>(ts.size + 2)
            bounds += 0.0
            bounds += ts
            bounds += 1.0
            for (k in 0 until bounds.size - 1) {
                val t0 = bounds[k]
                val t1 = bounds[k + 1]
                if (t1 - t0 < 1e-12) continue
                val tm = (t0 + t1) / 2
                val inside = RasterOps.pointInRings(a.x + (b.x - a.x) * tm, a.y + (b.y - a.y) * tm, rings)
                if (inside) {
                    anyInside = true
                    val p0 = V2(a.x + (b.x - a.x) * t0, a.y + (b.y - a.y) * t0)
                    val p1 = V2(a.x + (b.x - a.x) * t1, a.y + (b.y - a.y) * t1)
                    if (cur.isEmpty()) cur += p0
                    cur += p1
                } else {
                    insideAll = false
                    if (cur.size >= 2) pieces += Path2(cur, false)
                    cur = ArrayList()
                }
            }
        }
        if (cur.size >= 2) pieces += Path2(cur, false)
        if (!anyInside) return emptyList()
        if (insideAll && path.closed) return listOf(path)
        // A closed path that left the polygon: join the last piece to the first when both touch the start point.
        if (path.closed && pieces.size >= 2) {
            val first = pieces.first()
            val last = pieces.last()
            val s = pts.first()
            if (hypot(first.pts.first().x - s.x, first.pts.first().y - s.y) < 1e-6 && hypot(last.pts.last().x - s.x, last.pts.last().y - s.y) < 1e-6) {
                return listOf(Path2(last.pts + first.pts.drop(1), false)) + pieces.subList(1, pieces.size - 1)
            }
        }
        return pieces
    }

    private fun crossings(a: V2, b: V2, rings: List<List<V2>>): List<Double> {
        val out = ArrayList<Double>()
        val minX = minOf(a.x, b.x)
        val maxX = maxOf(a.x, b.x)
        val minY = minOf(a.y, b.y)
        val maxY = maxOf(a.y, b.y)
        val rx = b.x - a.x
        val ry = b.y - a.y
        for (ring in rings) {
            var q = ring.size - 1
            for (p in ring.indices) {
                val c = ring[q]
                val e = ring[p]
                q = p
                if (maxOf(c.x, e.x) < minX || minOf(c.x, e.x) > maxX || maxOf(c.y, e.y) < minY || minOf(c.y, e.y) > maxY) continue
                val sx = e.x - c.x
                val sy = e.y - c.y
                val den = rx * sy - ry * sx
                if (abs(den) < 1e-12) continue
                val t = ((c.x - a.x) * sy - (c.y - a.y) * sx) / den
                val u = ((c.x - a.x) * ry - (c.y - a.y) * rx) / den
                if (t > 1e-9 && t < 1 - 1e-9 && u >= 0.0 && u < 1.0) out += t
            }
        }
        out.sort()
        return out
    }

    fun length(pts: List<V2>): Double {
        var s = 0.0
        for (i in 1 until pts.size) s += hypot(pts[i].x - pts[i - 1].x, pts[i].y - pts[i - 1].y)
        return s
    }
}

package app.fieldtick.group

import kotlin.math.cos
import kotlin.math.hypot

/** Douglas-Peucker polyline simplification for `TrackSummary` (metres on a local flat plane). */
object Simplify {
    fun track(points: List<TrackPoint>, maxPoints: Int = Limits.MAX_SUMMARY_POINTS): List<SummaryPoint> {
        if (points.isEmpty()) return emptyList()
        var eps = 3.0
        var keep = dp(points, eps)
        while (keep.size > maxPoints) { eps *= 1.6; keep = dp(points, eps) }
        return keep.map { SummaryPoint(points[it].tMs, points[it].latE7, points[it].lonE7) }
    }

    private fun dp(p: List<TrackPoint>, eps: Double): List<Int> {
        val n = p.size
        if (n <= 2) return p.indices.toList()
        val lat0 = p[0].lat
        val kx = 111_320.0 * cos(Math.toRadians(lat0)); val ky = 110_540.0
        val x = DoubleArray(n) { p[it].lon * kx }; val y = DoubleArray(n) { p[it].lat * ky }
        val keep = BooleanArray(n); keep[0] = true; keep[n - 1] = true
        val stack = ArrayDeque<IntArray>(); stack.add(intArrayOf(0, n - 1))
        while (stack.isNotEmpty()) {
            val (a, b) = stack.removeLast()
            var maxD = -1.0; var idx = -1
            for (i in a + 1 until b) { val d = dist(x[i], y[i], x[a], y[a], x[b], y[b]); if (d > maxD) { maxD = d; idx = i } }
            if (idx >= 0 && maxD > eps) { keep[idx] = true; stack.add(intArrayOf(a, idx)); stack.add(intArrayOf(idx, b)) }
        }
        return (0 until n).filter { keep[it] }
    }

    private fun dist(px: Double, py: Double, ax: Double, ay: Double, bx: Double, by: Double): Double {
        val dx = bx - ax; val dy = by - ay
        val len2 = dx * dx + dy * dy
        if (len2 == 0.0) return hypot(px - ax, py - ay)
        val t = (((px - ax) * dx + (py - ay) * dy) / len2).coerceIn(0.0, 1.0)
        return hypot(px - (ax + t * dx), py - (ay + t * dy))
    }
}

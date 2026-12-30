package app.fieldtick.geo

import kotlin.math.hypot

/**
 * The one Douglas-Peucker implementation of the app (planar metres, iterative so 30 000-point walks cannot overflow the
 * stack). Callers keep their own tolerance policy (start tolerance, budget loop, closed rings) on top of [mask].
 * The layer index writer has a different, importance-ranking variant on purpose; it is not this.
 */
object Simplify {
    /**
     * Keep-mask for the polyline ([xs], [ys]): the ends are always kept and no dropped point lies farther than [tol]
     * from the simplified line (a point exactly at [tol] is dropped). A negative [tol] keeps every point.
     */
    fun mask(xs: DoubleArray, ys: DoubleArray, tol: Double): BooleanArray {
        val n = xs.size
        require(ys.size == n)
        if (n == 0) return BooleanArray(0)
        if (n <= 2 || tol < 0.0) return BooleanArray(n) { true }
        val keep = BooleanArray(n)
        keep[0] = true
        keep[n - 1] = true
        val tol2 = tol * tol
        val stack = IntArray(2 * n + 2)
        var sp = 0
        stack[sp++] = 0
        stack[sp++] = n - 1
        while (sp > 0) {
            val b = stack[--sp]
            val a = stack[--sp]
            if (b - a < 2) continue
            var maxD = -1.0
            var idx = -1
            for (i in a + 1 until b) {
                val d = segmentDistance2(xs[i], ys[i], xs[a], ys[a], xs[b], ys[b])
                if (d > maxD) { maxD = d; idx = i }
            }
            if (maxD > tol2) {
                keep[idx] = true
                stack[sp++] = a; stack[sp++] = idx
                stack[sp++] = idx; stack[sp++] = b
            }
        }
        return keep
    }

    /**
     * Keep-mask for a closed ring given by its vertices WITHOUT the repeated closing point. The ring is split at the
     * vertex farthest from vertex 0 and each half is simplified on its own, so the result is still a ring (a plain
     * polyline DP would collapse it to the segment between its two ends). Rings of three or fewer vertices keep all.
     */
    fun closedMask(xs: DoubleArray, ys: DoubleArray, tol: Double): BooleanArray {
        val n = xs.size
        require(ys.size == n)
        if (n <= 3 || tol < 0.0) return BooleanArray(n) { true }
        var far = 1
        var best = -1.0
        for (i in 1 until n) {
            val d = hypot(xs[i] - xs[0], ys[i] - ys[0])
            if (d > best) { best = d; far = i }
        }
        val keep = BooleanArray(n)
        fun half(idx: IntArray) {
            val m = mask(DoubleArray(idx.size) { xs[idx[it]] }, DoubleArray(idx.size) { ys[idx[it]] }, tol)
            for (k in idx.indices) if (m[k]) keep[idx[k]] = true
        }
        half(IntArray(far + 1) { it })
        half(IntArray(n - far + 1) { if (it == n - far) 0 else far + it }) // wraps back to vertex 0
        return keep
    }

    /**
     * The shared "grow the tolerance until it fits" loop: [simplify] returns the kept indices for a tolerance; the
     * tolerance starts at [startTol] and is multiplied by [growth] (a zero start jumps to [ZERO_START_STEP_M]) until at most
     * [maxKept] remain. A [maxKept] below 2 is treated as 2, the least a polyline keeps, so the loop always ends.
     */
    fun fitIndices(startTol: Double, growth: Double, maxKept: Int, simplify: (Double) -> List<Int>): List<Int> {
        require(growth > 1.0)
        var tol = startTol.coerceAtLeast(0.0)
        var kept = simplify(tol)
        while (kept.size > maxKept.coerceAtLeast(2)) {
            tol = if (tol <= 0.0) ZERO_START_STEP_M else tol * growth
            kept = simplify(tol)
        }
        return kept
    }

    /** First non-zero tolerance of [fitIndices] after a zero start, metres. */
    const val ZERO_START_STEP_M = 0.5

    /** Indices (ascending) kept by [mask]. */
    fun indices(xs: DoubleArray, ys: DoubleArray, tol: Double): List<Int> {
        val m = mask(xs, ys, tol)
        return m.indices.filter { m[it] }
    }

    /** Squared distance from (px, py) to the segment (ax, ay)-(bx, by); a zero-length segment is a point. */
    fun segmentDistance2(px: Double, py: Double, ax: Double, ay: Double, bx: Double, by: Double): Double {
        val dx = bx - ax
        val dy = by - ay
        val len2 = dx * dx + dy * dy
        val t = if (len2 <= 0.0) 0.0 else (((px - ax) * dx + (py - ay) * dy) / len2).coerceIn(0.0, 1.0)
        val ex = ax + t * dx - px
        val ey = ay + t * dy - py
        return ex * ex + ey * ey
    }
}

package app.fieldtick.geo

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

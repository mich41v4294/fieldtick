package app.fieldtick.map

import kotlin.math.hypot

/** Track thinning: distance gating and Douglas–Peucker, on a local metric projection. */
object TrackSimplifier {

    /**
     * Indices of points to keep so consecutive kept points are at least [minMeters] apart.
     * First and last are always kept; indices for which [mustKeep] is true (e.g. a colour-band
     * change) are kept too.
     */
    fun distanceGate(
        lats: DoubleArray,
        lons: DoubleArray,
        minMeters: Double,
        mustKeep: (Int) -> Boolean = { false },
    ): IntArray {
        val n = lats.size
        require(lons.size == n)
        if (n <= 2) return IntArray(n) { it }
        val proj = LocalProjection(lats[0], lons[0])
        val out = IntArrayBuilder(n)
        out.add(0)
        var lx = proj.x(lons[0])
        var ly = proj.y(lats[0])
        for (i in 1 until n - 1) {
            val x = proj.x(lons[i])
            val y = proj.y(lats[i])
            if (mustKeep(i) || hypot(x - lx, y - ly) >= minMeters) {
                out.add(i)
                lx = x; ly = y
            }
        }
        out.add(n - 1)
        return out.toArray()
    }

    /**
     * Douglas–Peucker: returns a keep-mask for points so that no dropped point deviates more than
     * [epsilonMeters] from the simplified line. Iterative (no recursion depth issues at 30 k points).
     */
    fun douglasPeucker(lats: DoubleArray, lons: DoubleArray, epsilonMeters: Double): BooleanArray {
        val n = lats.size
        require(lons.size == n)
        val keep = BooleanArray(n)
        if (n == 0) return keep
        keep[0] = true
        keep[n - 1] = true
        if (n <= 2 || epsilonMeters <= 0.0) return BooleanArray(n) { true }
        val proj = LocalProjection(lats[0], lons[0])
        val xs = DoubleArray(n) { proj.x(lons[it]) }
        val ys = DoubleArray(n) { proj.y(lats[it]) }
        val stack = ArrayDeque<Long>()
        stack.addLast(pack(0, n - 1))
        val eps2 = epsilonMeters * epsilonMeters
        while (stack.isNotEmpty()) {
            val p = stack.removeLast()
            val a = (p ushr 32).toInt()
            val b = (p and 0xFFFFFFFFL).toInt()
            if (b - a < 2) continue
            var maxD = -1.0
            var idx = -1
            for (i in a + 1 until b) {
                val d = segDist2(xs[i], ys[i], xs[a], ys[a], xs[b], ys[b])
                if (d > maxD) { maxD = d; idx = i }
            }
            if (maxD > eps2) {
                keep[idx] = true
                stack.addLast(pack(a, idx))
                stack.addLast(pack(idx, b))
            }
        }
        return keep
    }

    /** Simplify with DP, increasing the tolerance until at most [maxPoints] remain. */
    fun simplifyToBudget(lats: DoubleArray, lons: DoubleArray, startEpsilonMeters: Double, maxPoints: Int): BooleanArray {
        var eps = startEpsilonMeters.coerceAtLeast(0.1)
        var mask = douglasPeucker(lats, lons, eps)
        var guard = 0
        while (mask.count { it } > maxPoints && guard++ < 20) {
            eps *= 2
            mask = douglasPeucker(lats, lons, eps)
        }
        return mask
    }

    private fun pack(a: Int, b: Int): Long = (a.toLong() shl 32) or (b.toLong() and 0xFFFFFFFFL)

    /** Squared distance from (px,py) to segment (ax,ay)-(bx,by). */
    internal fun segDist2(px: Double, py: Double, ax: Double, ay: Double, bx: Double, by: Double): Double {
        val dx = bx - ax
        val dy = by - ay
        val len2 = dx * dx + dy * dy
        val t = if (len2 == 0.0) 0.0 else (((px - ax) * dx + (py - ay) * dy) / len2).coerceIn(0.0, 1.0)
        val ex = ax + t * dx - px
        val ey = ay + t * dy - py
        return ex * ex + ey * ey
    }
}

internal class IntArrayBuilder(capacity: Int) {
    private var a = IntArray(capacity.coerceAtLeast(4))
    var size = 0
        private set

    fun add(v: Int) {
        if (size == a.size) a = a.copyOf(a.size * 2)
        a[size++] = v
    }

    fun toArray(): IntArray = a.copyOf(size)
}

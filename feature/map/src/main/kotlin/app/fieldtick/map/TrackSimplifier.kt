package app.fieldtick.map

import app.fieldtick.geo.LocalProjection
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
     * Douglas–Peucker (the shared `:core:geo` implementation) on a local projection: returns a keep-mask so that no
     * dropped point deviates more than [epsilonMeters] from the simplified line.
     */
    fun douglasPeucker(lats: DoubleArray, lons: DoubleArray, epsilonMeters: Double): BooleanArray {
        val n = lats.size
        require(lons.size == n)
        if (n <= 2 || epsilonMeters <= 0.0) return BooleanArray(n) { true }
        val proj = LocalProjection(lats[0], lons[0])
        val xs = DoubleArray(n) { proj.x(lons[it]) }
        val ys = DoubleArray(n) { proj.y(lats[it]) }
        return app.fieldtick.geo.Simplify.mask(xs, ys, epsilonMeters)
    }

    /** Simplify with DP, increasing the tolerance until at most [maxPoints] remain. */
    fun simplifyToBudget(lats: DoubleArray, lons: DoubleArray, startEpsilonMeters: Double, maxPoints: Int): BooleanArray {
        require(lons.size == lats.size)
        val keep = BooleanArray(lats.size)
        app.fieldtick.geo.Simplify.fitIndices(startEpsilonMeters.coerceAtLeast(0.1), 2.0, maxPoints) { eps ->
            val mask = douglasPeucker(lats, lons, eps)
            mask.indices.filter { mask[it] }
        }.forEach { keep[it] = true }
        return keep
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

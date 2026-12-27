package app.fieldtick.export.layerindex

import kotlin.math.abs

/**
 * Douglas-Peucker "importance" of every point of a polyline: the tolerance (metres) below which the point is
 * dropped. Keeping exactly the points whose importance is >= t yields the Douglas-Peucker simplification with
 * tolerance t, so one array serves every zoom level. Importance is made monotone along the recursion
 * (a child never outranks its parent) so the survivor sets nest and every dropped point lies within t of the result.
 */
internal object Simplify {
    /** Importance of the end points: never dropped. */
    const val KEEP = Float.MAX_VALUE

    /**
     * Computes importances for points `[from, to)` of the coordinate arrays (E7 degrees) into [out] (same
     * indexing). Iterative, O(n log n) typical, no recursion, bounded extra memory.
     */
    fun importance(lat: IntArray, lon: IntArray, from: Int, to: Int, out: FloatArray) {
        val n = to - from
        if (n <= 0) return
        out[from] = KEEP
        if (n == 1) return
        out[to - 1] = KEEP
        if (n == 2) return
        var latSum = 0.0
        for (i in from until to) latSum += lat[i]
        val lat0 = latSum / n / Geo.E7
        val kx = Geo.kxMetersPerDegLon(lat0) / Geo.E7
        val ky = Geo.KY_METERS_PER_DEG_LAT / Geo.E7
        val ox = lon[from].toDouble()
        val oy = lat[from].toDouble()
        fun px(i: Int) = (lon[i] - ox) * kx
        fun py(i: Int) = (lat[i] - oy) * ky

        var stack = IntArray(64 * 3)
        var sp = 0
        fun push(a: Int, b: Int, parent: Float) {
            if (b - a < 2) return
            if ((sp + 1) * 3 > stack.size) stack = stack.copyOf(stack.size * 2)
            stack[sp * 3] = a
            stack[sp * 3 + 1] = b
            stack[sp * 3 + 2] = java.lang.Float.floatToRawIntBits(parent)
            sp++
        }
        push(from, to - 1, KEEP)
        while (sp > 0) {
            sp--
            val a = stack[sp * 3]
            val b = stack[sp * 3 + 1]
            val parent = java.lang.Float.intBitsToFloat(stack[sp * 3 + 2])
            val ax = px(a); val ay = py(a); val bx = px(b); val by = py(b)
            val dx = bx - ax; val dy = by - ay
            val len2 = dx * dx + dy * dy
            var best = -1.0
            var bestI = -1
            for (i in a + 1 until b) {
                val x = px(i); val y = py(i)
                val d = if (len2 == 0.0) {
                    Geo.hypot(x - ax, y - ay)
                } else {
                    val t = (((x - ax) * dx + (y - ay) * dy) / len2).coerceIn(0.0, 1.0)
                    Geo.hypot(x - (ax + t * dx), y - (ay + t * dy))
                }
                if (d > best) { best = d; bestI = i }
            }
            val imp = minOf(best.toFloat(), parent)
            out[bestI] = imp
            push(a, bestI, imp)
            push(bestI, b, imp)
        }
    }

    /** Max distance (metres) of [pts] (E7 lat/lon pairs) from the polyline through the kept indices; test helper. */
    fun maxDeviation(lat: IntArray, lon: IntArray, from: Int, keep: List<Int>): Double {
        var worst = 0.0
        val lat0 = lat[keep.first()] / Geo.E7
        val kx = Geo.kxMetersPerDegLon(lat0) / Geo.E7
        val ky = Geo.KY_METERS_PER_DEG_LAT / Geo.E7
        for (s in 0 until keep.size - 1) {
            val a = keep[s]; val b = keep[s + 1]
            val ax = lon[a] * kx; val ay = lat[a] * ky
            val bx = lon[b] * kx; val by = lat[b] * ky
            val dx = bx - ax; val dy = by - ay
            val len2 = dx * dx + dy * dy
            for (i in a..b) {
                val x = lon[i] * kx; val y = lat[i] * ky
                val d = if (len2 == 0.0) Geo.hypot(x - ax, y - ay) else {
                    val t = (((x - ax) * dx + (y - ay) * dy) / len2).coerceIn(0.0, 1.0)
                    Geo.hypot(x - (ax + t * dx), y - (ay + t * dy))
                }
                worst = maxOf(worst, abs(d))
            }
        }
        return worst
    }
}

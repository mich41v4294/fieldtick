package app.fieldtick.model.terrain

import app.fieldtick.model.coverage.LocalProjection
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sqrt

/** A point in the planner's local metre plane (x east, y north). */
internal class V2(@JvmField val x: Double, @JvmField val y: Double)

/**
 * A height raster in the local metre plane. Node (i, j) sits at (x0 + i * cell, y0 + j * cell); row 0 is the south.
 * NaN marks no data.
 */
internal class LocalDem(val x0: Double, val y0: Double, val cell: Double, val w: Int, val h: Int, val z: FloatArray) {
    fun xOf(i: Int) = x0 + i * cell
    fun yOf(j: Int) = y0 + j * cell
    fun idx(i: Int, j: Int) = j * w + i

    /** Bilinear height at a plane position, NaN outside or on no data. */
    fun zAt(x: Double, y: Double): Double {
        val fx = (x - x0) / cell
        val fy = (y - y0) / cell
        if (fx < 0 || fy < 0 || fx > w - 1 || fy > h - 1) return Double.NaN
        val i = floor(fx).toInt().coerceAtMost(w - 2)
        val j = floor(fy).toInt().coerceAtMost(h - 2)
        val tx = fx - i
        val ty = fy - j
        val a = z[idx(i, j)].toDouble()
        val b = z[idx(i + 1, j)].toDouble()
        val c = z[idx(i, j + 1)].toDouble()
        val d = z[idx(i + 1, j + 1)].toDouble()
        if (a.isNaN() || b.isNaN() || c.isNaN() || d.isNaN()) return Double.NaN
        return (a * (1 - tx) + b * tx) * (1 - ty) + (c * (1 - tx) + d * tx) * ty
    }

    fun nearestIndex(x: Double, y: Double): Int {
        val i = Math.round((x - x0) / cell).toInt().coerceIn(0, w - 1)
        val j = Math.round((y - y0) / cell).toInt().coerceIn(0, h - 1)
        return idx(i, j)
    }

    companion object {
        /** Resamples [dem] onto a metre grid covering [minX]..[maxX] x [minY]..[maxY] with node spacing [cell]. */
        fun from(dem: DemGrid, proj: LocalProjection, minX: Double, minY: Double, maxX: Double, maxY: Double, cell: Double): LocalDem {
            val w = (Math.ceil((maxX - minX) / cell).toInt() + 1).coerceAtLeast(2)
            val h = (Math.ceil((maxY - minY) / cell).toInt() + 1).coerceAtLeast(2)
            val z = FloatArray(w * h)
            for (j in 0 until h) {
                val lat = proj.lat(minY + j * cell)
                for (i in 0 until w) {
                    z[j * w + i] = dem.sample(lat, proj.lon(minX + i * cell)).toFloat()
                }
            }
            return LocalDem(minX, minY, cell, w, h, z)
        }
    }
}

internal object RasterOps {
    /** Gaussian smoothing that ignores NaN (weights renormalised); sigma and result in cells / metres of [src]. */
    fun smooth(src: LocalDem, sigmaM: Double): LocalDem {
        val sigma = sigmaM / src.cell
        if (sigma < 0.4) return src
        val r = Math.ceil(sigma * 3).toInt()
        val k = DoubleArray(2 * r + 1) { exp(-0.5 * ((it - r) / sigma) * ((it - r) / sigma)) }
        val tmp = FloatArray(src.z.size)
        val out = FloatArray(src.z.size)
        for (j in 0 until src.h) for (i in 0 until src.w) {
            var s = 0.0
            var ws = 0.0
            for (d in -r..r) {
                val ii = i + d
                if (ii < 0 || ii >= src.w) continue
                val v = src.z[j * src.w + ii]
                if (v.isNaN()) continue
                s += v * k[d + r]
                ws += k[d + r]
            }
            tmp[j * src.w + i] = if (ws > 0) (s / ws).toFloat() else Float.NaN
        }
        for (j in 0 until src.h) for (i in 0 until src.w) {
            if (src.z[j * src.w + i].isNaN()) { out[j * src.w + i] = Float.NaN; continue }
            var s = 0.0
            var ws = 0.0
            for (d in -r..r) {
                val jj = j + d
                if (jj < 0 || jj >= src.h) continue
                val v = tmp[jj * src.w + i]
                if (v.isNaN()) continue
                s += v * k[d + r]
                ws += k[d + r]
            }
            out[j * src.w + i] = if (ws > 0) (s / ws).toFloat() else Float.NaN
        }
        return LocalDem(src.x0, src.y0, src.cell, src.w, src.h, out)
    }

    /** Gradient (dz/dx, dz/dy) per node by central differences (one-sided at the edge / next to no data); NaN where unknown. */
    fun gradient(d: LocalDem): Pair<FloatArray, FloatArray> {
        val gx = FloatArray(d.z.size) { Float.NaN }
        val gy = FloatArray(d.z.size) { Float.NaN }
        for (j in 0 until d.h) for (i in 0 until d.w) {
            val c = d.z[d.idx(i, j)]
            if (c.isNaN()) continue
            val l = if (i > 0) d.z[d.idx(i - 1, j)] else Float.NaN
            val rr = if (i < d.w - 1) d.z[d.idx(i + 1, j)] else Float.NaN
            val b = if (j > 0) d.z[d.idx(i, j - 1)] else Float.NaN
            val t = if (j < d.h - 1) d.z[d.idx(i, j + 1)] else Float.NaN
            val dx = when {
                !l.isNaN() && !rr.isNaN() -> (rr - l) / (2 * d.cell)
                !rr.isNaN() -> (rr - c) / d.cell
                !l.isNaN() -> (c - l) / d.cell
                else -> Float.NaN
            }
            val dy = when {
                !b.isNaN() && !t.isNaN() -> (t - b) / (2 * d.cell)
                !t.isNaN() -> (t - c) / d.cell
                !b.isNaN() -> (c - b) / d.cell
                else -> Float.NaN
            }
            gx[d.idx(i, j)] = dx.toFloat()
            gy[d.idx(i, j)] = dy.toFloat()
        }
        return gx to gy
    }

    /** Node mask: true where the node lies inside the polygon (even-odd over all [rings]). */
    fun insideMask(d: LocalDem, rings: List<List<V2>>): BooleanArray {
        val mask = BooleanArray(d.w * d.h)
        val xs = ArrayList<Double>()
        for (j in 0 until d.h) {
            val y = d.yOf(j) + 1e-7
            xs.clear()
            for (ring in rings) {
                var q = ring.size - 1
                for (p in ring.indices) {
                    val a = ring[p]
                    val b = ring[q]
                    if ((a.y <= y) != (b.y <= y)) xs += a.x + (y - a.y) / (b.y - a.y) * (b.x - a.x)
                    q = p
                }
            }
            xs.sort()
            var m = 0
            while (m + 1 < xs.size) {
                val i0 = Math.ceil((xs[m] - d.x0) / d.cell).toInt().coerceAtLeast(0)
                val i1 = floor((xs[m + 1] - d.x0) / d.cell).toInt().coerceAtMost(d.w - 1)
                for (i in i0..i1) mask[d.idx(i, j)] = true
                m += 2
            }
        }
        return mask
    }

    fun pointInRings(x: Double, y: Double, rings: List<List<V2>>): Boolean {
        var inside = false
        for (ring in rings) {
            var q = ring.size - 1
            for (p in ring.indices) {
                val a = ring[p]
                val b = ring[q]
                if ((a.y > y) != (b.y > y) && x < a.x + (y - a.y) / (b.y - a.y) * (b.x - a.x)) inside = !inside
                q = p
            }
        }
        return inside
    }

    fun slopeTan(gx: Float, gy: Float): Double = if (gx.isNaN() || gy.isNaN()) Double.NaN else hypot(gx.toDouble(), gy.toDouble())

    fun sinOfTan(t: Double): Double = t / sqrt(1 + t * t)
}

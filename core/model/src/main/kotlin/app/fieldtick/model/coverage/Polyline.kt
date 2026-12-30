package app.fieldtick.model.coverage

import app.fieldtick.geo.Geo
import app.fieldtick.geo.LocalProjection
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.sqrt

/** Geometry of walkable polylines (sweep lines): length, even sampling and the nearest point, in a local metre plane. */
object Polyline {
    /** Length in metres (planar approximation around the first point; antimeridian-safe). */
    fun lengthM(points: List<GeoPoint>): Double {
        if (points.size < 2) return 0.0
        val proj = LocalProjection(points[0].lat, points[0].lon)
        var sum = 0.0
        var prev = proj.toXY(points[0])
        for (i in 1 until points.size) {
            val c = proj.toXY(points[i])
            sum += hypot(c.x - prev.x, c.y - prev.y)
            prev = c
        }
        return sum
    }

    /**
     * [n] + 1 points at equal arc-length spacing from the first to the last point ([n] >= 1). For a straight two-point line
     * this is the same as linear interpolation.
     */
    fun sample(points: List<GeoPoint>, n: Int): List<GeoPoint> {
        require(n >= 1)
        if (points.size == 1) return List(n + 1) { points[0] }
        val proj = LocalProjection(points[0].lat, points[0].lon)
        val xy = points.map(proj::toXY)
        val cum = DoubleArray(xy.size)
        for (i in 1 until xy.size) cum[i] = cum[i - 1] + hypot(xy[i].x - xy[i - 1].x, xy[i].y - xy[i - 1].y)
        val total = cum.last()
        val out = ArrayList<GeoPoint>(n + 1)
        var seg = 1
        for (k in 0..n) {
            val d = total * k / n
            while (seg < xy.size - 1 && cum[seg] < d) seg++
            val len = cum[seg] - cum[seg - 1]
            val t = if (len <= 1e-9) 0.0 else ((d - cum[seg - 1]) / len).coerceIn(0.0, 1.0)
            out += if (k == 0) points.first() else if (k == n) points.last() else proj.toGeo(
                LocalProjection.Pt(xy[seg - 1].x + (xy[seg].x - xy[seg - 1].x) * t, xy[seg - 1].y + (xy[seg].y - xy[seg - 1].y) * t),
            )
        }
        return out
    }

    /** Number of sample intervals for a [lengthM] polyline at [stepM] spacing. */
    fun intervals(lengthM: Double, stepM: Double): Int = ceil(lengthM / stepM).toInt().coerceAtLeast(1)

    /**
     * Nearest point of the polyline to [p].
     * @property along arc-length fraction of the nearest point, 0 at the start and 1 at the end
     * @property signedOffsetM positive when [p] is to the right of the walking direction at the nearest segment
     */
    data class Fix(val distanceM: Double, val along: Double, val signedOffsetM: Double)

    fun nearest(p: GeoPoint, points: List<GeoPoint>): Fix {
        if (points.size == 1) return Fix(Geo.distanceM(p, points[0]), 0.0, 0.0)
        val proj = LocalProjection(points[0].lat, points[0].lon)
        val xy = points.map(proj::toXY)
        val pp = proj.toXY(p)
        var total = 0.0
        var bestD = Double.MAX_VALUE
        var bestAlong = 0.0
        var bestSide = 0.0
        for (i in 1 until xy.size) {
            val a = xy[i - 1]
            val b = xy[i]
            val dx = b.x - a.x
            val dy = b.y - a.y
            val len2 = dx * dx + dy * dy
            val len = sqrt(len2)
            val t = if (len2 <= 1e-9) 0.0 else (((pp.x - a.x) * dx + (pp.y - a.y) * dy) / len2).coerceIn(0.0, 1.0)
            val cx = a.x + t * dx
            val cy = a.y + t * dy
            val d = hypot(pp.x - cx, pp.y - cy)
            if (d < bestD - 1e-9) {
                bestD = d
                bestAlong = total + t * len
                bestSide = if (len2 <= 1e-9) 0.0 else -(dx * (pp.y - a.y) - dy * (pp.x - a.x)) / len
            }
            total += len
        }
        return Fix(bestD, if (total <= 1e-9) 0.0 else bestAlong / total, bestSide)
    }
}

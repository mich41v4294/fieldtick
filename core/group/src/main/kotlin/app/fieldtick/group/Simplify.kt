package app.fieldtick.group

import app.fieldtick.geo.Geo
import app.fieldtick.geo.Simplify as GeoSimplify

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
        val kx = Geo.metersPerDegLon(p[0].lat)
        val x = DoubleArray(n) { p[it].lon * kx }; val y = DoubleArray(n) { p[it].lat * Geo.METERS_PER_DEG_LAT }
        return GeoSimplify.indices(x, y, eps)
    }
}

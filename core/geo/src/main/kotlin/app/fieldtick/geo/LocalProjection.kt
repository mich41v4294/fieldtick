package app.fieldtick.geo

import kotlin.math.cos

/**
 * Equirectangular local metre plane around an origin (x east, y north), using [Geo.METERS_PER_DEG_LAT] and
 * `cos(originLat)` for longitude. Longitude differences are wrapped so a walk across the antimeridian stays contiguous.
 * Accurate to well under a metre per kilometre within a few kilometres of the origin; not a general-purpose projection.
 */
class LocalProjection(val originLat: Double, val originLon: Double) {
    /** Metres per degree of longitude at [originLat]: the [x] scale, floored like [Geo.metersPerDegLon] so the poles do not divide by 0. */
    val metersPerLonDeg: Double = Geo.metersPerDegLon(originLat)

    fun x(lon: Double): Double = Geo.wrapLonDelta(lon - originLon) * metersPerLonDeg
    fun y(lat: Double): Double = (lat - originLat) * Geo.METERS_PER_DEG_LAT

    fun lon(x: Double): Double = Geo.wrapLon(originLon + x / metersPerLonDeg)
    fun lat(y: Double): Double = (originLat + y / Geo.METERS_PER_DEG_LAT).coerceIn(-90.0, 90.0)

    fun toXY(p: GeoPoint): Pt = Pt(x(p.lon), y(p.lat))
    fun toGeo(p: Pt): GeoPoint = GeoPoint(lat(p.y), lon(p.x))

    /** Closed polygon ring (first point repeated last) approximating a circle of [radiusM] around ([lat], [lon]). */
    fun circle(lat: Double, lon: Double, radiusM: Double, segments: Int = 48): List<GeoPoint> {
        val cx = x(lon)
        val cy = y(lat)
        val ring = ArrayList<GeoPoint>(segments + 1)
        for (i in 0 until segments) {
            val a = 2 * Math.PI * i / segments
            ring += GeoPoint(lat(cy + radiusM * cos(a)), lon(cx + radiusM * kotlin.math.sin(a)))
        }
        ring += ring.first()
        return ring
    }

    data class Pt(val x: Double, val y: Double)

    companion object {
        /** Projection centred on the bounding box of [points] (longitudes taken relative to the first point). */
        fun around(points: List<GeoPoint>): LocalProjection {
            require(points.isNotEmpty())
            val lon0 = points.first().lon
            var minLat = Double.MAX_VALUE
            var maxLat = -Double.MAX_VALUE
            var minD = Double.MAX_VALUE
            var maxD = -Double.MAX_VALUE
            for (p in points) {
                minLat = minOf(minLat, p.lat)
                maxLat = maxOf(maxLat, p.lat)
                val d = Geo.wrapLonDelta(p.lon - lon0)
                minD = minOf(minD, d)
                maxD = maxOf(maxD, d)
            }
            return LocalProjection((minLat + maxLat) / 2, Geo.wrapLon(lon0 + (minD + maxD) / 2))
        }
    }
}

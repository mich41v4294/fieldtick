package app.fieldtick.map

import java.util.Locale
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** Small, allocation-free geodesy helpers. Accuracy is ample for walking-scale distances. */
object GeoMath {
    const val EARTH_RADIUS_M = 6_371_008.8

    /** Metres per degree of latitude (mean); also the equatorial metres per degree of longitude. */
    const val METERS_PER_DEG_LAT = 111_320.0

    private const val DEG = PI / 180.0

    fun metersPerDegLon(latDeg: Double): Double = METERS_PER_DEG_LAT * cos(latDeg * DEG).coerceAtLeast(1e-6)

    /** Great-circle (haversine) distance in metres. */
    fun distanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = lat1 * DEG
        val p2 = lat2 * DEG
        val dp = (lat2 - lat1) * DEG
        val dl = (lon2 - lon1) * DEG
        val a = sin(dp / 2).let { it * it } + cos(p1) * cos(p2) * sin(dl / 2).let { it * it }
        return 2 * EARTH_RADIUS_M * asin(sqrt(a.coerceIn(0.0, 1.0)))
    }

    fun distanceMeters(a: LatLon, b: LatLon): Double = distanceMeters(a.lat, a.lon, b.lat, b.lon)

    /** Initial great-circle bearing from 1 to 2, degrees clockwise from true north in [0, 360). */
    fun bearingDeg(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = lat1 * DEG
        val p2 = lat2 * DEG
        val dl = (lon2 - lon1) * DEG
        val y = sin(dl) * cos(p2)
        val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
        return normalizeDeg(atan2(y, x) / DEG)
    }

    fun bearingDeg(from: LatLon, to: LatLon): Double = bearingDeg(from.lat, from.lon, to.lat, to.lon)

    /** Normalises any angle into [0, 360). */
    fun normalizeDeg(d: Double): Double {
        if (!d.isFinite()) return 0.0
        val r = d % 360.0
        return if (r < 0) r + 360.0 else if (r >= 360.0) 0.0 else r
    }

    /** Signed difference `target - reference` folded into (-180, 180]; positive = turn right. */
    fun relativeDeg(targetDeg: Double, referenceDeg: Double): Double {
        val d = normalizeDeg(targetDeg - referenceDeg)
        return if (d > 180.0) d - 360.0 else d
    }

    /** Destination after travelling [distanceM] on [bearingDeg] (spherical). */
    fun destination(lat: Double, lon: Double, bearingDeg: Double, distanceM: Double): LatLon {
        val d = distanceM / EARTH_RADIUS_M
        val b = bearingDeg * DEG
        val p1 = lat * DEG
        val l1 = lon * DEG
        val p2 = asin(sin(p1) * cos(d) + cos(p1) * sin(d) * cos(b))
        val l2 = l1 + atan2(sin(b) * sin(d) * cos(p1), cos(d) - sin(p1) * sin(p2))
        return LatLon(p2 / DEG, normalizeLon(l2 / DEG))
    }

    fun normalizeLon(lon: Double): Double {
        val r = (lon + 180.0) % 360.0
        return (if (r < 0) r + 360.0 else r) - 180.0
    }

    /** 8-wind compass point for a bearing ("N", "NE", ...). English; the UI localises via [cardinalIndex]. */
    fun cardinal(bearingDeg: Double): String = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")[cardinalIndex(bearingDeg)]

    /** 0 = N, 1 = NE, … 7 = NW. */
    fun cardinalIndex(bearingDeg: Double): Int = (((normalizeDeg(bearingDeg) + 22.5) / 45.0).toInt()) % 8

    /** Human distance: "8 m", "87 m", "125 m", "1.2 km", "12 km" ([locale]'s decimal separator). */
    fun formatDistance(meters: Double, locale: Locale = Locale.ROOT): String = when {
        !meters.isFinite() || meters < 0 -> "–"
        meters < 100 -> "${meters.roundToInt()} m"
        meters < 995 -> "${(meters / 5).roundToInt() * 5} m"
        meters < 10_000 -> String.format(locale, "%.1f km", meters / 1000)
        else -> "${(meters / 1000).roundToInt()} km"
    }

    // --- Web Mercator / slippy-tile maths ----------------------------------------------------

    const val MAX_MERCATOR_LAT = 85.0511287798066

    /** Fractional tile X at zoom [z]. */
    fun lonToTileX(lon: Double, z: Int): Double = (lon + 180.0) / 360.0 * (1 shl z)

    /** Fractional tile Y at zoom [z] (0 = north). */
    fun latToTileY(lat: Double, z: Int): Double {
        val l = lat.coerceIn(-MAX_MERCATOR_LAT, MAX_MERCATOR_LAT) * DEG
        return (1.0 - ln(tan(l) + 1.0 / cos(l)) / PI) / 2.0 * (1 shl z)
    }

    fun tileXToLon(x: Double, z: Int): Double = x / (1 shl z) * 360.0 - 180.0

    fun tileYToLat(y: Double, z: Int): Double {
        val n = PI - 2.0 * PI * y / (1 shl z)
        return atan(0.5 * (exp(n) - exp(-n))) / DEG
    }

    /** Bounds of slippy tile z/x/y. */
    fun tileBounds(z: Int, x: Int, y: Int): GeoBounds =
        GeoBounds(tileYToLat((y + 1).toDouble(), z), tileXToLon(x.toDouble(), z), tileYToLat(y.toDouble(), z), tileXToLon((x + 1).toDouble(), z))

    /** EPSG:3857 metres for a WGS84 point. */
    fun toWebMercator(lat: Double, lon: Double): Pair<Double, Double> {
        val r = 6_378_137.0
        val x = r * lon * DEG
        val y = r * ln(tan(PI / 4 + lat.coerceIn(-MAX_MERCATOR_LAT, MAX_MERCATOR_LAT) * DEG / 2))
        return x to y
    }

    /** Approximate ground resolution (m/px) for a 512-px-tile renderer (MapLibre) at [zoom]. */
    fun metersPerPixel(latDeg: Double, zoom: Double): Double =
        cos(latDeg * DEG) * 2 * PI * 6_378_137.0 / (512.0 * Math.pow(2.0, zoom))

    fun floorInt(v: Double): Int = floor(v).toInt()
}

/**
 * Local equirectangular projection to metres around an origin. Exact enough (< 0.1 %) over a few
 * kilometres, which is all track simplification and accuracy circles need.
 */
class LocalProjection(val originLat: Double, val originLon: Double) {
    private val mPerLon = GeoMath.metersPerDegLon(originLat)

    fun x(lon: Double): Double = (lon - originLon) * mPerLon
    fun y(lat: Double): Double = (lat - originLat) * GeoMath.METERS_PER_DEG_LAT
    fun lon(x: Double): Double = originLon + x / mPerLon
    fun lat(y: Double): Double = originLat + y / GeoMath.METERS_PER_DEG_LAT

    /** Closed polygon ring approximating a circle of [radiusM] around ([lat],[lon]). */
    fun circle(lat: Double, lon: Double, radiusM: Double, segments: Int = 48): List<LatLon> {
        val cx = x(lon)
        val cy = y(lat)
        val ring = ArrayList<LatLon>(segments + 1)
        for (i in 0 until segments) {
            val a = 2 * PI * i / segments
            ring += LatLon(lat(cy + radiusM * cos(a)), lon(cx + radiusM * sin(a)))
        }
        ring += ring.first()
        return ring
    }
}

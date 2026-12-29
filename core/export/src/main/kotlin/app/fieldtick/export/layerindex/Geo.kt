package app.fieldtick.export.layerindex

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Web-Mercator quantisation shared by the layer index writer and reader. A point becomes two 15-bit tile
 * coordinates interleaved into a 30-bit Morton (Z-order) code, so every quadtree cell of level L (a Web-Mercator
 * tile of zoom L) is one contiguous range of codes and a sorted code array is a complete spatial index.
 */
internal object Geo {
    const val BITS = 15
    const val AXIS = 1 shl BITS
    const val E7 = 1e7
    private const val MAX_LAT = app.fieldtick.geo.Geo.MAX_MERCATOR_LAT

    fun e7(degrees: Double): Int = Math.round(degrees * E7).toInt()

    fun tileX(lon: Double): Int = (((lon + 180.0) / 360.0) * AXIS).toInt().coerceIn(0, AXIS - 1)

    fun tileY(lat: Double): Int {
        val phi = Math.toRadians(lat.coerceIn(-MAX_LAT, MAX_LAT))
        val y = (1.0 - ln(tan(PI / 4 + phi / 2)) / PI) / 2.0
        return (y * AXIS).toInt().coerceIn(0, AXIS - 1)
    }

    /** Spreads the low 15 bits of [v] to the even bit positions. */
    fun spread(v: Int): Int {
        var x = v and 0x7fff
        x = (x or (x shl 8)) and 0x00ff00ff
        x = (x or (x shl 4)) and 0x0f0f0f0f
        x = (x or (x shl 2)) and 0x33333333
        x = (x or (x shl 1)) and 0x55555555
        return x
    }

    fun morton(x: Int, y: Int): Int = spread(x) or (spread(y) shl 1)

    fun morton(lat: Double, lon: Double): Int = morton(tileX(lon), tileY(lat))

    /** Planar metres around [lat0Deg] (equirectangular), accurate enough for sub-pixel simplification. */
    fun kxMetersPerDegLon(lat0Deg: Double): Double = app.fieldtick.geo.Geo.metersPerDegLon(lat0Deg)

    const val KY_METERS_PER_DEG_LAT = app.fieldtick.geo.Geo.METERS_PER_DEG_LAT

    /** Metres covered by one screen pixel at [zoom] (512 px tiles, as MapLibre) at latitude [latDeg]. */
    fun metersPerPixel(latDeg: Double, zoom: Double): Double =
        (2.0 * PI * app.fieldtick.geo.Geo.WEB_MERCATOR_RADIUS_M / 512.0) * cos(Math.toRadians(latDeg.coerceIn(-85.0, 85.0))) / Math.pow(2.0, zoom)

    fun hypot(a: Double, b: Double): Double = sqrt(a * a + b * b)
}

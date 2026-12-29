package app.fieldtick.geo

import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.sinh
import kotlin.math.tan

/**
 * Web-Mercator (EPSG:3857) slippy-tile maths, the single copy of it: longitude/latitude to fractional tile
 * coordinates and back, integer tile indices, EPSG:3857 metres and ground resolution. Latitudes are clamped to
 * [Geo.MAX_MERCATOR_LAT], the square's edge.
 */
object WebMercator {
    /** Tile size of the MapLibre renderer, pixels (the OSM raster convention is 256). */
    const val MAPLIBRE_TILE_PX: Double = 512.0

    /** Circumference of the Web-Mercator sphere, metres. */
    const val CIRCUMFERENCE_M: Double = 2.0 * PI * Geo.WEB_MERCATOR_RADIUS_M

    private fun clampLat(lat: Double): Double = lat.coerceIn(-Geo.MAX_MERCATOR_LAT, Geo.MAX_MERCATOR_LAT)

    /** Normalised x in [0, 1] (0 = antimeridian west), longitude not wrapped. */
    fun unitX(lon: Double): Double = (lon + 180.0) / 360.0

    /** Normalised y in [0, 1], 0 at the north edge. */
    fun unitY(lat: Double): Double {
        val r = Math.toRadians(clampLat(lat))
        return (1.0 - ln(tan(r) + 1.0 / cos(r)) / PI) / 2.0
    }

    /** Longitude of normalised x. */
    fun lonOfUnitX(x: Double): Double = x * 360.0 - 180.0

    /** Latitude of normalised y. */
    fun latOfUnitY(y: Double): Double = Math.toDegrees(atan(sinh(PI * (1.0 - 2.0 * y))))

    /** Fractional tile x at zoom [z]. */
    fun lonToTileX(lon: Double, z: Int): Double = unitX(lon) * (1L shl z)

    /** Fractional tile y at zoom [z] (0 = north). */
    fun latToTileY(lat: Double, z: Int): Double = unitY(lat) * (1L shl z)

    fun tileXToLon(x: Double, z: Int): Double = lonOfUnitX(x / (1L shl z))

    fun tileYToLat(y: Double, z: Int): Double = latOfUnitY(y / (1L shl z))

    /** Integer tile column containing [lon] at zoom [z], clamped to the grid. */
    fun tileX(lon: Double, z: Int): Int {
        val n = 1L shl z
        return floor(lonToTileX(lon, z)).toLong().coerceIn(0L, n - 1).toInt()
    }

    /** Integer tile row containing [lat] at zoom [z], clamped to the grid. */
    fun tileY(lat: Double, z: Int): Int {
        val n = 1L shl z
        return floor(latToTileY(lat, z)).toLong().coerceIn(0L, n - 1).toInt()
    }

    /** Bounds of slippy tile z/x/y. */
    fun tileBounds(z: Int, x: Int, y: Int): GeoBounds =
        GeoBounds(tileYToLat((y + 1).toDouble(), z), tileXToLon(x.toDouble(), z), tileYToLat(y.toDouble(), z), tileXToLon((x + 1).toDouble(), z))

    /** EPSG:3857 metres (x east, y north) of a WGS84 point. */
    fun toMeters(lat: Double, lon: Double): Pair<Double, Double> {
        val r = Geo.WEB_MERCATOR_RADIUS_M
        return r * Math.toRadians(lon) to r * ln(tan(PI / 4 + Math.toRadians(clampLat(lat)) / 2))
    }

    /** Ground resolution (m/px) at [latDeg] and (fractional) [zoom] for tiles of [tilePx] pixels. */
    fun metersPerPixel(latDeg: Double, zoom: Double, tilePx: Double = MAPLIBRE_TILE_PX): Double =
        cos(Math.toRadians(latDeg)) * CIRCUMFERENCE_M / (tilePx * Math.pow(2.0, zoom))

    /** Edge length of one tile at zoom [z] at [latDeg], metres. */
    fun tileEdgeM(z: Int, latDeg: Double): Double = CIRCUMFERENCE_M * cos(Math.toRadians(latDeg)) / (1L shl z)
}

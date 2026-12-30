package app.fieldtick.community.data

import app.fieldtick.geo.WebMercator
import app.fieldtick.map.GeoBounds
import app.fieldtick.map.GeoMath
import app.fieldtick.map.LatLon
import kotlin.math.ceil
import kotlin.math.floor

/** The visible map area a viewport-driven query is made for. */
data class AreaQuery(val bounds: GeoBounds, val zoom: Double)

/** A quantised query box: [bounds] snapped outwards to a tile grid, [key] identical for small pans. */
data class GridBox(val bounds: GeoBounds, val key: String, val gridZoom: Int)

/**
 * Snaps view boxes outwards to the web-mercator tile grid at a zoom derived from the view, so that
 * small pans produce the *same* query (cache hit, no request). Shared by every viewport-driven source.
 */
object AreaGrid {
    /** Grid zoom = floor(view zoom) − [coarser], clamped to [minGrid]..[maxGrid]. */
    fun quantize(b: GeoBounds, viewZoom: Double, coarser: Int = 1, minGrid: Int = 2, maxGrid: Int = 14): GridBox {
        val z = (floor(viewZoom).toInt() - coarser).coerceIn(minGrid, maxGrid)
        val x0 = floor(WebMercator.lonToTileX(b.west, z)).toInt()
        val x1 = ceil(WebMercator.lonToTileX(b.east, z)).toInt()
        val y0 = floor(WebMercator.latToTileY(b.north, z)).toInt()
        val y1 = ceil(WebMercator.latToTileY(b.south, z)).toInt()
        val max = 1 shl z
        val cx0 = x0.coerceIn(0, max)
        val cx1 = x1.coerceIn(0, max)
        val cy0 = y0.coerceIn(0, max)
        val cy1 = y1.coerceIn(0, max)
        val snapped = GeoBounds(
            south = WebMercator.tileYToLat(cy1.toDouble(), z),
            west = WebMercator.tileXToLon(cx0.toDouble(), z),
            north = WebMercator.tileYToLat(cy0.toDouble(), z),
            east = WebMercator.tileXToLon(cx1.toDouble(), z),
        )
        return GridBox(snapped, "z$z/$cx0-$cx1/$cy0-$cy1", z)
    }

    /**
     * Centre and radius (m) of the smallest circle around [b], for APIs that only take
     * "latitude, longitude, distance" instead of a box. Results must be clipped back to [b].
     */
    fun enclosingCircle(b: GeoBounds): Pair<LatLon, Double> {
        val c = LatLon((b.south + b.north) / 2, (b.west + b.east) / 2)
        val r = listOf(
            GeoMath.distanceMeters(c.lat, c.lon, b.south, b.west),
            GeoMath.distanceMeters(c.lat, c.lon, b.north, b.west),
            GeoMath.distanceMeters(c.lat, c.lon, b.south, b.east),
            GeoMath.distanceMeters(c.lat, c.lon, b.north, b.east),
        ).max()
        return c to r
    }

    fun contains(b: GeoBounds, lat: Double, lon: Double): Boolean =
        lat >= b.south && lat <= b.north && lon >= b.west && lon <= b.east
}

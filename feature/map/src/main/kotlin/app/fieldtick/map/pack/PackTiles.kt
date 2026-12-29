package app.fieldtick.map.pack

import app.fieldtick.geo.WebMercator
import app.fieldtick.map.GeoBounds
import app.fieldtick.map.OfflinePlanner
import app.fieldtick.map.TileSourceSpec
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.pow

data class TileCoord(val z: Int, val x: Int, val y: Int)

/** Enumeration of the tiles of an area; mirrors [OfflinePlanner.tileCount] so the list and the estimate never disagree. */
object PackTiles {
    /** All XYZ tiles of [bounds] at zoom [z]. Longitudes that wrap the antimeridian are handled like MapLibre does. */
    fun enumerate(bounds: GeoBounds, z: Int): Sequence<TileCoord> = sequence {
        if (z == 0) { yield(TileCoord(0, 0, 0)); return@sequence }
        val maxTile = 2.0.pow(z)
        val n = maxTile.toInt()
        val x1 = floor(WebMercator.lonToTileX(bounds.west, z)).toInt()
        val x2 = ceil(WebMercator.lonToTileX(bounds.east, z)).toInt() - 1
        val y1 = floor(WebMercator.latToTileY(bounds.north, z)).coerceIn(0.0, maxTile - 1).toInt()
        val y2 = floor(WebMercator.latToTileY(bounds.south, z)).coerceIn(0.0, maxTile - 1).toInt()
        val dx = if (x1 > x2) (n - x1) + x2 else x2 - x1
        for (i in 0..dx) for (y in y1..y2) yield(TileCoord(z, (x1 + i) % n, y))
    }

    /** Tiles MapLibre fetches for [src] over [minZoom]..[maxZoom], restricted to the source's coverage. */
    fun enumerate(src: TileSourceSpec, bounds: GeoBounds, minZoom: Int, maxZoom: Int): Sequence<TileCoord> = sequence {
        val area = if (src.coverage == null) bounds else bounds.intersect(src.coverage) ?: return@sequence
        val range = OfflinePlanner.coveringRange(src, minZoom.toDouble(), maxZoom.toDouble()) ?: return@sequence
        for (z in range) yieldAll(enumerate(area, z))
    }
}

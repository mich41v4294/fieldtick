package app.fieldtick.terrain

import app.fieldtick.model.coverage.GeoPolygon
import app.fieldtick.model.terrain.DemGrid
import app.fieldtick.model.terrain.ElevationSample
import app.fieldtick.model.terrain.TerrainInfo
import app.fieldtick.model.terrain.WalkElevation

sealed interface DemLoad {
    /** [fromCache] is true when nothing was fetched. */
    data class Ok(val grid: DemGrid, val info: TerrainInfo, val fromCache: Boolean) : DemLoad

    /** Nothing cached, nothing recorded, and the caller did not allow the network. */
    data object NeedsNetwork : DemLoad
    data class Failed(val reason: DemFailure) : DemLoad
}

/**
 * Elevation of an area, in order: the copy kept on the device, a fetch (only when [load] is called with `fetchOnline`, i.e.
 * the user pressed "Get elevation for this area"), then the user's own recorded altitudes. A grid is never mixed with another
 * source: one area, one source, one vertical datum. Blocking.
 */
class TerrainRepository(private val cache: DemCache, private val fetcher: DemFetcher?) {
    fun cachedInfo(areaKey: String): TerrainInfo? = cache.load(areaKey)?.info

    fun hasCache(areaKey: String): Boolean = cache.has(areaKey)

    fun load(
        areaKey: String,
        polygon: GeoPolygon,
        walks: List<ElevationSample> = emptyList(),
        fetchOnline: Boolean = false,
        refresh: Boolean = false,
        onProgress: (String) -> Unit = {},
    ): DemLoad {
        val box = fetcher?.boxOf(polygon)
        if (!refresh) {
            cache.load(areaKey)?.let { c ->
                // The copy must still cover the area (the shape may have been edited since).
                if (box == null || covers(c.grid, polygon)) return DemLoad.Ok(c.grid, c.info, true)
            }
        }
        var failure: DemFailure? = null
        if (fetchOnline && fetcher != null) {
            when (val r = fetcher.fetch(polygon, onProgress)) {
                is FetchOutcome.Ok -> {
                    cache.save(areaKey, DemCache.Entry(r.grid, r.info))
                    return DemLoad.Ok(r.grid, r.info, false)
                }
                is FetchOutcome.Failed -> failure = r.reason
            }
        }
        WalkElevation.grid(walks, polygon)?.let { return DemLoad.Ok(it, WalkElevation.INFO, false) }
        return failure?.let { DemLoad.Failed(it) } ?: DemLoad.NeedsNetwork
    }

    fun delete(areaKey: String) = cache.delete(areaKey)

    private fun covers(g: DemGrid, polygon: GeoPolygon): Boolean =
        polygon.outer.all { g.contains(it.lat, it.lon) }
}

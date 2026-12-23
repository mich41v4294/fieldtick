package app.fieldtick.map

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

/** A requested offline area. */
data class OfflineRequest(
    val name: String,
    val baseMap: BaseMap,
    val bounds: GeoBounds,
    val minZoom: Int,
    val maxZoom: Int,
)

data class ProviderEstimate(val provider: TileProvider, val tiles: Long, val bytes: Long)

data class OfflineEstimate(
    val request: OfflineRequest,
    val perProvider: List<ProviderEstimate>,
    /** Null when the download may start; otherwise a user-facing reason. */
    val blockedReason: String?,
) {
    val tiles: Long get() = perProvider.sumOf { it.tiles }
    val bytes: Long get() = perProvider.sumOf { it.bytes }
    val allowed: Boolean get() = blockedReason == null

    /** Runtime byte guard: the download is paused if it grows beyond this (null = no guard). */
    val byteGuard: Long?
        get() {
            val capped = perProvider.filter { it.provider.maxBytesPerDownload != null }
            if (capped.isEmpty()) return null
            // Capped providers get their cap; uncapped ones (DEM) only their estimate, so the
            // OpenFreeMap 50 MB cap cannot be exceeded by "borrowing" unused DEM headroom.
            // (MapLibre reports tile bytes for all sources together.)
            return capped.sumOf { it.provider.maxBytesPerDownload!! } +
                perProvider.filter { it.provider.maxBytesPerDownload == null }.sumOf { it.bytes }
        }
}

/**
 * Pre-download sizing that mirrors MapLibre Native's offline tile cover
 * (`platform/default/src/mln/storage/offline_download.cpp`, `src/mln/util/tile_cover.cpp`):
 *
 * - covering zoom = zoom + log2(512 / tileSize), **floored** for vector, **rounded** for raster/DEM;
 * - clamped to the source's [minZoom, maxZoom];
 * - per zoom, tile count of the bounding box (`util::tileCount(bounds, z)`).
 *
 * Differences on purpose: tiles outside a source's [TileSourceSpec.coverage] are not counted
 * (MapLibre still *requests* them, but [MapProxy] answers those locally with 404 so they cost
 * nothing and are skipped by the downloader).
 */
object OfflinePlanner {
    /** Never download above this zoom regardless of style (over-zoom covers the rest). */
    const val ABSOLUTE_MAX_ZOOM = 19

    fun estimate(req: OfflineRequest): OfflineEstimate {
        val per = LinkedHashMap<TileProvider, LongArray>()
        if (req.bounds.isValid && req.minZoom in 0..req.maxZoom) {
            for (src in req.baseMap.sources) {
                val area = src.coverage?.let { req.bounds.intersect(it) } ?: req.bounds
                if (src.coverage != null && !req.bounds.intersects(src.coverage)) continue
                val range = coveringRange(src, req.minZoom.toDouble(), req.maxZoom.toDouble()) ?: continue
                var tiles = 0L
                for (z in range) tiles += tileCount(area, z)
                val acc = per.getOrPut(src.provider) { LongArray(2) }
                acc[0] += tiles
                acc[1] += tiles * src.provider.avgTileBytes
            }
        }
        val list = per.map { (p, a) -> ProviderEstimate(p, a[0], a[1]) }
        return OfflineEstimate(req, list, blockedReason(req, list))
    }

    private fun blockedReason(req: OfflineRequest, list: List<ProviderEstimate>): String? {
        if (!req.baseMap.offlineAllowed) return "Offline download is not available for ${req.baseMap.title}."
        if (!req.bounds.isValid) return "The selected area is invalid."
        if (req.minZoom < 0 || req.maxZoom < req.minZoom) return "Invalid zoom range."
        if (req.maxZoom > ABSOLUTE_MAX_ZOOM) return "Maximum zoom is $ABSOLUTE_MAX_ZOOM."
        if (list.sumOf { it.tiles } == 0L) return "No map data covers this area."
        for (e in list) {
            val maxT = e.provider.maxTilesPerDownload
            if (maxT != null && e.tiles > maxT) {
                return "Too large for one download: ${e.tiles} ${e.provider.displayName} tiles (limit $maxT). " +
                    "Zoom in, lower the maximum zoom, or download several smaller areas."
            }
            val maxB = e.provider.maxBytesPerDownload
            if (maxB != null && e.bytes > maxB) {
                return "Too large for one download: about ${formatBytes(e.bytes)} from ${e.provider.displayName} " +
                    "(limit ${formatBytes(maxB)}). Zoom in or lower the maximum zoom."
            }
        }
        return null
    }

    /** Tile zoom levels MapLibre will fetch for [src] when the region spans [minZoom, maxZoom]. */
    fun coveringRange(src: TileSourceSpec, minZoom: Double, maxZoom: Double): IntRange? {
        val lo = maxOf(coveringZoomLevel(minZoom, src), src.minZoom)
        val hi = minOf(coveringZoomLevel(maxZoom, src), src.maxZoom)
        return if (hi < lo) null else lo..hi
    }

    fun coveringZoomLevel(zoom: Double, src: TileSourceSpec): Int {
        val z = zoom + ln(512.0 / src.tileSize) / ln(2.0)
        return if (src.type == TileSourceType.VECTOR) floor(z).toInt() else z.roundToInt()
    }

    /** Port of MapLibre `util::tileCount(const LatLngBounds&, uint8_t)`. */
    fun tileCount(b: GeoBounds, z: Int): Long {
        if (z == 0) return 1
        val maxTile = 2.0.pow(z)
        val x1 = floor(GeoMath.lonToTileX(b.west, z))
        val x2 = ceil(GeoMath.lonToTileX(b.east, z)) - 1
        val y1 = floor(GeoMath.latToTileY(b.south, z)).coerceIn(0.0, maxTile - 1)
        val y2 = floor(GeoMath.latToTileY(b.north, z)).coerceIn(0.0, maxTile - 1)
        val dx = if (x1 > x2) (maxTile - x1) + x2 else x2 - x1
        val dy = y1 - y2
        return ((dx + 1) * (dy + 1)).toLong()
    }

    /**
     * Largest max-zoom (≤ [BaseMap.maxUsefulZoom]) for which [bounds] fits in one download, or null
     * if even [minZoom] does not fit. Used to pre-fill the zoom slider.
     */
    fun suggestMaxZoom(baseMap: BaseMap, bounds: GeoBounds, minZoom: Int): Int? {
        var best: Int? = null
        for (z in minZoom..baseMap.maxUsefulZoom) {
            val e = estimate(OfflineRequest("", baseMap, bounds, minZoom, z))
            if (e.allowed) best = z else if (best != null) break
        }
        return best
    }

    fun formatBytes(b: Long): String = when {
        b < 1024 -> "$b B"
        b < 1024 * 1024 -> "${(b / 1024.0).roundToInt()} kB"
        b < 1024L * 1024 * 1024 -> String.format(java.util.Locale.ROOT, "%.1f MB", b / (1024.0 * 1024))
        else -> String.format(java.util.Locale.ROOT, "%.2f GB", b / (1024.0 * 1024 * 1024))
    }
}

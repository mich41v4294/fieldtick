package app.fieldtick.map

import app.fieldtick.map.pack.OfflineProviderTermsRegistry
import app.fieldtick.map.pack.offlineCachingAllowed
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
    /** Include the optional national LIDAR raster sources in this region. */
    val lidarEnabled: Boolean = false,
    /** Optional satellite, terrain and tourist sources; [lidarEnabled] remains backward compatible. */
    val layers: MapLayerSelection = MapLayerSelection(),
) {
    val effectiveLayers: MapLayerSelection get() = layers.copy(lidar = layers.lidar || lidarEnabled)
}

data class ProviderEstimate(val provider: TileProvider, val tiles: Long, val bytes: Long)

/** Why an offline download may not start. Turned into text by [OfflineTexts.blocked]. */
sealed interface OfflineBlock {
    data class StyleNotAllowed(val baseMap: BaseMap) : OfflineBlock
    data object InvalidArea : OfflineBlock
    data object InvalidZoom : OfflineBlock
    data class ZoomTooHigh(val maxZoom: Int) : OfflineBlock
    data object NoCoverage : OfflineBlock
    data class TooManyTiles(val tiles: Long, val provider: TileProvider, val limit: Int) : OfflineBlock
    data class TooManyBytes(val bytes: Long, val provider: TileProvider, val limit: Long) : OfflineBlock
}

data class OfflineEstimate(
    val request: OfflineRequest,
    val perProvider: List<ProviderEstimate>,
    /** Null when the download may start; otherwise the reason (shown to the user). */
    val blocked: OfflineBlock?,
    /** Non-tile files the vector base map needs (glyph ranges, sprite sheet, TileJSON). MapLibre counts them with the tiles. */
    val styleResources: Long = 0,
) {
    val tiles: Long get() = perProvider.sumOf { it.tiles }

    /**
     * Files the download will fetch, tiles and style resources together: the same unit as the "N / M" progress of the
     * running download, so the estimate and the progress agree.
     */
    val files: Long get() = tiles + styleResources
    val bytes: Long get() = perProvider.sumOf { it.bytes }

    /** Plausible download size range: tile sizes vary a lot with terrain, so a single number would be false precision. */
    val bytesRange: LongRange
        get() = if (bytes == 0L) 0L..0L else (bytes * OfflinePlanner.LOW_FACTOR).toLong()..(bytes * OfflinePlanner.HIGH_FACTOR).toLong()
    val allowed: Boolean get() = blocked == null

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

    /**
     * Resources a vector style needs besides its tiles: the sprite sheet, TileJSON and above all the glyph (font)
     * ranges, which MapLibre downloads for every font stack regardless of the area (about 300 resources, measured
     * 6.3 MB on a 10-tile test region whose tiles were only 0.36 MB).
     */
    const val VECTOR_STYLE_OVERHEAD_BYTES = 6_300_000L

    /** Number of those resources (measured about 300: 296 on a 55-tile area, 351 files in total). */
    const val VECTOR_STYLE_OVERHEAD_RESOURCES = 300L

    /** The estimate is within roughly this factor of the real size (low .. high). */
    const val LOW_FACTOR = 0.7
    const val HIGH_FACTOR = 1.5

    fun estimate(req: OfflineRequest): OfflineEstimate {
        val per = LinkedHashMap<TileProvider, LongArray>()
        if (req.bounds.isValid && req.minZoom in 0..req.maxZoom) {
            val selection = req.effectiveLayers
            val optional = MapLayerProviders.enabled(selection).filter { it.offlineCachingAllowed }.map { it.tileSourceSpec() }
            val lidar = if (selection.lidar) LidarSources.ALL.filter { it.offlineCachingAllowed }.map { it.tileSourceSpec() } else emptyList()
            // A source can be shared by a base style and an overlay (notably CZ/SK aerial and
            // the AWS DEM). Count it once, and never prefetch an online-only provider.
            val sources = (req.baseMap.sources + optional + lidar)
                .distinctBy { it.id }
                .filter { it.offlineAllowed && OfflineProviderTermsRegistry.allowsOfflineCaching(it.provider) }
            for (src in sources) {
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
        // Fixed glyph / sprite cost of the vector base map (counted under its provider: MapLibre reports all bytes together).
        val vectorProvider = if (per.isEmpty()) null else req.baseMap.sources.firstOrNull { it.type == TileSourceType.VECTOR && it.provider in per.keys }?.provider
        if (vectorProvider != null) per.getValue(vectorProvider)[1] += VECTOR_STYLE_OVERHEAD_BYTES
        val list = per.map { (p, a) -> ProviderEstimate(p, a[0], a[1]) }
        return OfflineEstimate(req, list, blockedReason(req, list), styleResources = if (vectorProvider != null) VECTOR_STYLE_OVERHEAD_RESOURCES else 0L)
    }

    private fun blockedReason(req: OfflineRequest, list: List<ProviderEstimate>): OfflineBlock? {
        if (!req.baseMap.offlineAllowed) return OfflineBlock.StyleNotAllowed(req.baseMap)
        if (!req.bounds.isValid) return OfflineBlock.InvalidArea
        if (req.minZoom < 0 || req.maxZoom < req.minZoom) return OfflineBlock.InvalidZoom
        if (req.maxZoom > ABSOLUTE_MAX_ZOOM) return OfflineBlock.ZoomTooHigh(ABSOLUTE_MAX_ZOOM)
        if (list.sumOf { it.tiles } == 0L) return OfflineBlock.NoCoverage
        for (e in list) {
            val maxT = e.provider.maxTilesPerDownload
            if (maxT != null && e.tiles > maxT) return OfflineBlock.TooManyTiles(e.tiles, e.provider, maxT)
            val maxB = e.provider.maxBytesPerDownload
            if (maxB != null && e.bytes > maxB) return OfflineBlock.TooManyBytes(e.bytes, e.provider, maxB)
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
    fun suggestMaxZoom(
        baseMap: BaseMap,
        bounds: GeoBounds,
        minZoom: Int,
        lidarEnabled: Boolean = false,
        layers: MapLayerSelection = MapLayerSelection(),
    ): Int? {
        var best: Int? = null
        for (z in minZoom..baseMap.maxUsefulZoom) {
            val e = estimate(OfflineRequest("", baseMap, bounds, minZoom, z, lidarEnabled, layers))
            if (e.allowed) best = z else if (best != null) break
        }
        return best
    }

    /** "6.3 MB – 9.5 MB" for an estimate that is only good to a factor; a single value when both ends read the same. */
    fun formatBytesRange(r: LongRange, locale: java.util.Locale = java.util.Locale.ROOT): String {
        val lo = formatBytes(r.first, locale)
        val hi = formatBytes(r.last, locale)
        return if (lo == hi) lo else "$lo\u00A0–\u00A0$hi"
    }

    /** "12 kB", "3.4 MB" (no-break space before the unit; decimal separator of [locale]). */
    fun formatBytes(b: Long, locale: java.util.Locale = java.util.Locale.ROOT): String {
        // At most three significant digits (the app's number rule): 34.6 MB, 172 MB, 2.50 GB, 17.2 GB, 172 GB.
        val mb = b / (1024.0 * 1024)
        val gb = mb / 1024
        return when {
            b < 1024 -> "$b\u00A0B"
            b < 1024 * 1024 -> "${(b / 1024.0).roundToInt()}\u00A0kB"
            mb < 100 -> String.format(locale, "%.1f\u00A0MB", mb)
            mb < 1000 -> String.format(locale, "%.0f\u00A0MB", mb)
            gb < 10 -> String.format(locale, "%.2f\u00A0GB", gb)
            gb < 100 -> String.format(locale, "%.1f\u00A0GB", gb)
            else -> String.format(locale, "%.0f\u00A0GB", gb)
        }
    }
}

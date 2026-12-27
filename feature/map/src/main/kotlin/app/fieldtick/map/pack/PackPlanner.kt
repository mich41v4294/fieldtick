package app.fieldtick.map.pack

import app.fieldtick.map.BaseMap
import app.fieldtick.map.GeoBounds
import app.fieldtick.map.GeoMath
import app.fieldtick.map.LidarSources
import app.fieldtick.map.MapLayerProviders
import app.fieldtick.map.MapLayerSelection
import app.fieldtick.map.OfflineEstimate
import app.fieldtick.map.OfflinePlanner
import app.fieldtick.map.OfflineRequest
import app.fieldtick.map.TileProvider
import app.fieldtick.map.TileSourceSpec
import kotlin.math.ceil
import kotlin.math.min

/** The parts an offline pack can hold. */
enum class PackItemKind { MAP_TILES, DEM, PLACES, COMMUNITY, USER_LAYERS }

/** What the user asked for. */
data class PackRequest(
    val name: String,
    val bounds: GeoBounds,
    val minZoom: Int,
    val maxZoom: Int,
    val baseMap: BaseMap,
    val layers: MapLayerSelection = MapLayerSelection(),
    val includeDem: Boolean = true,
    val includeCommunity: Boolean = true,
    /** Id of the saved survey area the pack was made for (its elevation is then found by the sweep planner). */
    val savedAreaId: Long? = null,
)

enum class SkipReason {
    /** Terms prohibit offline use. */
    TERMS_PROHIBIT,

    /** No terms that allow offline use could be confirmed. */
    TERMS_UNVERIFIED,

    /** The area is wider than elevation download supports. */
    AREA_TOO_LARGE,

    /** Switched off by the user, or no such layer is enabled. */
    NOT_REQUESTED,

    /** Nothing to download: shipped inside the app or already on the device. */
    ON_DEVICE,

    /** The provider has no data for the area. */
    NO_COVERAGE,
}

data class ExcludedProvider(val terms: OfflineProviderTerms, val reason: SkipReason)

data class PlanItem(
    val kind: PackItemKind,
    val included: Boolean,
    val estimatedBytes: Long,
    val skip: SkipReason? = null,
    /** Free detail: layer names for the community item, whether the place names cover the area, ... */
    val detail: String? = null,
)

data class ZoomRow(val zoom: Int, val tiles: Long)

data class PackPlan(
    val request: PackRequest,
    val tiles: OfflineEstimate,
    val zoomRows: List<ZoomRow>,
    /** Providers asked for (by base map or layers) that are left out because of their terms. */
    val excluded: List<ExcludedProvider>,
    val items: List<PlanItem>,
) {
    val totalBytes: Long get() = items.filter { it.included }.sumOf { it.estimatedBytes }
    val blocked get() = tiles.blocked
    val allowed: Boolean get() = tiles.allowed
    fun item(kind: PackItemKind): PlanItem = items.first { it.kind == kind }
}

/** Pure planning of an offline pack: tile estimate, terms filtering, DEM / places / community items. */
object PackPlanner {
    /** Elevation download is refused beyond this longitude span (core:terrain `DemFetcher.boxOf`). */
    const val DEM_MAX_LON_SPAN = 1.0
    const val DEM_MAX_CELLS_PER_SIDE = 2000
    private const val DEM_CELL_M = 30.0
    private const val COMMUNITY_BYTES_PER_SOURCE = 1_000_000L

    /** Rough box of the offline place-name file (CZ, SK, PL, DE, AT, HU, UA). */
    val PLACES_COVERAGE = GeoBounds(44.0, 5.8, 55.1, 40.3)

    fun plan(request: PackRequest, communityLayers: List<String> = emptyList()): PackPlan {
        val tiles = OfflinePlanner.estimate(
            OfflineRequest(request.name, request.baseMap, request.bounds, request.minZoom, request.maxZoom, layers = request.layers),
        )
        val items = listOf(
            PlanItem(
                PackItemKind.MAP_TILES, tiles.tiles > 0, tiles.bytes,
                skip = if (tiles.tiles > 0) null else SkipReason.NO_COVERAGE,
            ),
            demItem(request),
            placesItem(request),
            communityItem(request, communityLayers),
            PlanItem(PackItemKind.USER_LAYERS, true, 0, SkipReason.ON_DEVICE),
        )
        return PackPlan(request, tiles, zoomRows(request), excludedProviders(request), items)
    }

    fun demItem(request: PackRequest): PlanItem {
        if (!request.includeDem) return PlanItem(PackItemKind.DEM, false, 0, SkipReason.NOT_REQUESTED)
        val b = request.bounds
        if (!b.isValid || b.east - b.west > DEM_MAX_LON_SPAN) return PlanItem(PackItemKind.DEM, false, 0, SkipReason.AREA_TOO_LARGE)
        val heightM = (b.north - b.south) * GeoMath.METERS_PER_DEG_LAT
        val widthM = (b.east - b.west) * GeoMath.metersPerDegLon((b.north + b.south) / 2)
        val rows = min(DEM_MAX_CELLS_PER_SIDE.toDouble(), ceil(heightM / DEM_CELL_M)).coerceAtLeast(2.0)
        val cols = min(DEM_MAX_CELLS_PER_SIDE.toDouble(), ceil(widthM / DEM_CELL_M)).coerceAtLeast(2.0)
        // Float32 grid, deflated (about 55 % in practice).
        return PlanItem(PackItemKind.DEM, true, (rows * cols * 4 * 0.55).toLong())
    }

    fun placesItem(request: PackRequest): PlanItem {
        val covered = request.bounds.center in PLACES_COVERAGE
        return PlanItem(PackItemKind.PLACES, true, 0, SkipReason.ON_DEVICE, detail = if (covered) "covered" else "not-covered")
    }

    fun communityItem(request: PackRequest, layers: List<String>): PlanItem {
        if (!request.includeCommunity || layers.isEmpty()) return PlanItem(PackItemKind.COMMUNITY, false, 0, SkipReason.NOT_REQUESTED)
        return PlanItem(PackItemKind.COMMUNITY, true, layers.size * COMMUNITY_BYTES_PER_SOURCE, detail = layers.joinToString(", "))
    }

    /** Tile counts of the base map per zoom level (the base map's own sources, as MapLibre will cover them). */
    fun zoomRows(request: PackRequest): List<ZoomRow> {
        val sources = request.baseMap.sources.filter { it.offlineAllowed && OfflineProviderTermsRegistry.allowsOfflineCaching(it.provider) }
        return (request.minZoom..request.maxZoom).map { z ->
            var n = 0L
            for (s in sources) {
                val range = OfflinePlanner.coveringRange(s, z.toDouble(), z.toDouble()) ?: continue
                val area = s.coverage?.let { request.bounds.intersect(it) } ?: request.bounds
                if (s.coverage != null && !request.bounds.intersects(s.coverage)) continue
                for (cz in range) n += OfflinePlanner.tileCount(area, cz)
            }
            ZoomRow(z, n)
        }
    }

    /** Every wanted source whose provider may not be stored offline, once per provider. */
    fun excludedProviders(request: PackRequest): List<ExcludedProvider> {
        val sel = request.layers
        val specs: List<TileSourceSpec> = request.baseMap.sources +
            MapLayerProviders.enabled(sel).filterNot { it.offlineCachingAllowed }.map { it.tileSourceSpec() } +
            (if (sel.lidar) LidarSources.ALL.filter { it.insideBorders(request.bounds) }.map { it.tileSourceSpec() } else emptyList())
        val out = LinkedHashMap<TileProvider, ExcludedProvider>()
        for (s in specs) {
            if (s.coverage != null && !request.bounds.intersects(s.coverage)) continue
            val terms = OfflineProviderTermsRegistry.of(s.provider)
            if (terms.allowsOfflineCaching && s.offlineAllowed) continue
            val reason = if (terms.basis == TermsBasis.UNVERIFIED) SkipReason.TERMS_UNVERIFIED else SkipReason.TERMS_PROHIBIT
            out.putIfAbsent(s.provider, ExcludedProvider(terms, reason))
        }
        return out.values.toList()
    }
}

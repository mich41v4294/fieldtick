package app.fieldtick.map

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Optional raster content which can be placed above any FieldTick base map. */
enum class MapLayerKind { SATELLITE, TERRAIN, TOURIST }

/** The optional sources included in a style variant and in an offline download. */
data class MapLayerSelection(
    val lidar: Boolean = false,
    val satellite: Boolean = false,
    val terrain: Boolean = false,
    val tourist: Boolean = false,
) {
    val isEmpty: Boolean get() = !lidar && !satellite && !terrain && !tourist
}

/**
 * A provider in the optional-layer registry.
 *
 * Coverage is a request-pruning bound, not a claim that every pixel in a border tile is populated.
 * The global bounds are the Web Mercator extent; providers can still return a genuine no-data tile.
 * [offlineAllowed] is false when the public tile terms prohibit prefetching/bulk downloads.
 */
enum class MapLayerProvider(
    val kind: MapLayerKind,
    val id: String,
    val coverage: GeoBounds,
    val minZoom: Int,
    val maxZoom: Int,
    val tileProvider: TileProvider,
    val sourceType: TileSourceType,
    val offlineAllowed: Boolean,
    val opacity: Float,
    val attribution: Attribution,
) {
    SATELLITE_CZ(
        kind = MapLayerKind.SATELLITE,
        id = "cz",
        coverage = StyleComposer.CZ_COVERAGE,
        minZoom = 7,
        maxZoom = 20,
        tileProvider = TileProvider.CUZK,
        sourceType = TileSourceType.RASTER,
        offlineAllowed = true,
        opacity = 0.9f,
        attribution = Attribution(
            "Ortofoto © ČÚZK – on-line (CC BY 4.0)",
            "https://www.cuzk.gov.cz/Predpisy/Podminky-poskytovani-prostor-dat-a-sitovych-sluzeb.aspx",
        ),
    ),
    SATELLITE_SK(
        kind = MapLayerKind.SATELLITE,
        id = "sk",
        coverage = StyleComposer.SK_COVERAGE,
        minZoom = 7,
        maxZoom = 19,
        tileProvider = TileProvider.GKU_SK,
        sourceType = TileSourceType.RASTER,
        offlineAllowed = true,
        opacity = 0.9f,
        attribution = Attribution(
            "Ortofotomozaika © GKÚ Bratislava, ÚGKK SR (CC BY 4.0)",
            "https://www.skgeodesy.sk/geoportal-en/zbgis/orthophotomosaic",
        ),
    ),
    SATELLITE_GLOBAL(
        kind = MapLayerKind.SATELLITE,
        id = "global",
        // Global Web Mercator coverage; the 2016 mosaic is CC BY 4.0. Native tiles were checked
        // through z18; higher map zooms are over-zoomed by MapLibre.
        coverage = GeoBounds(-85.0511, -180.0, 85.0511, 180.0),
        minZoom = 0,
        maxZoom = 18,
        tileProvider = TileProvider.EOX_SENTINEL2,
        sourceType = TileSourceType.RASTER,
        offlineAllowed = true,
        opacity = 0.9f,
        attribution = Attribution(
            "Sentinel-2 cloudless - https://s2maps.eu by EOX IT Services GmbH (Contains modified Copernicus Sentinel data 2016 & 2017; CC BY 4.0)",
            "https://s2maps.eu/#license",
        ),
    ),
    TERRAIN_GLOBAL(
        kind = MapLayerKind.TERRAIN,
        id = "aws",
        // AWS describes the terrain dataset as global. The app uses the same conservative
        // Web Mercator bounds as the other raster sources.
        coverage = GeoBounds(-85.0511, -180.0, 85.0511, 180.0),
        minZoom = 0,
        maxZoom = StyleComposer.DEM_MAX_ZOOM,
        tileProvider = TileProvider.AWS_TERRAIN,
        sourceType = TileSourceType.RASTER_DEM,
        offlineAllowed = true,
        opacity = 0.55f,
        attribution = Attribution(
            "Relief: Mapzen Terrain Tiles (EU-DEM © Copernicus, SRTM © USGS)",
            "https://github.com/tilezen/joerd/blob/master/docs/attribution.md",
        ),
    ),
    TOURIST_GLOBAL(
        kind = MapLayerKind.TOURIST,
        id = "opentopomap",
        // OpenTopoMap describes worldwide coverage; z17 is its documented native zoom.
        coverage = GeoBounds(-85.0511, -180.0, 85.0511, 180.0),
        minZoom = 0,
        maxZoom = 17,
        tileProvider = TileProvider.OPEN_TOPO_MAP,
        sourceType = TileSourceType.RASTER,
        // The public OpenTopoMap service asks apps not to make bulk downloads. Ambient MapLibre
        // caching is allowed, but an offline region must not prefetch this source.
        offlineAllowed = false,
        opacity = 0.92f,
        attribution = Attribution(
            "Map data © OpenStreetMap contributors, SRTM | Map style © OpenTopoMap (CC BY-SA 3.0)",
            "https://opentopomap.org/about",
        ),
    ),
    ;

    /** Reuse the existing aerial source IDs so an Aerial base map does not download CZ/SK twice. */
    val sourceId: String get() = when (this) {
        SATELLITE_CZ -> StyleComposer.CZ_SOURCE_ID
        SATELLITE_SK -> StyleComposer.SK_SOURCE_ID
        TERRAIN_GLOBAL -> StyleComposer.DEM_SOURCE_ID
        else -> "fieldtick-${kind.name.lowercase()}-$id"
    }

    val layerId: String get() = when (this) {
        SATELLITE_CZ -> "ortho-cz"
        SATELLITE_SK -> "ortho-sk"
        else -> "$sourceId-layer"
    }

    val virtualPath: String get() = "layers/${kind.name.lowercase()}/$id"
    val extension: String get() = if (this == SATELLITE_GLOBAL) "jpg" else "png"
    val attributionHtml: String get() = "<a href=\"${attribution.url}\">${attribution.text}</a>"

    fun tileTemplate(base: String): String = "$base/$virtualPath/{z}/{x}/{y}.$extension"

    fun tileSourceSpec(): TileSourceSpec = TileSourceSpec(
        id = sourceId,
        provider = tileProvider,
        type = sourceType,
        tileSize = 256,
        minZoom = minZoom,
        maxZoom = maxZoom,
        coverage = coverage,
        offlineAllowed = offlineAllowed,
    )

    fun covers(bounds: GeoBounds): Boolean = coverage.intersects(bounds)

    /** The real upstream URL; all virtual tile URLs remain stable for MapLibre's offline DB. */
    fun upstreamUrl(z: Int, x: Int, y: Int): String = when (this) {
        SATELLITE_CZ -> "${MapProxy.CZ_UPSTREAM}/$z/$y/$x"
        SATELLITE_SK -> MapProxy.skWmsUrl(z, x, y)
        SATELLITE_GLOBAL ->
            "https://tiles.maps.eox.at/wmts/1.0.0/s2cloudless_3857/default/g/$z/$y/$x.jpg"
        TERRAIN_GLOBAL -> "${MapProxy.DEM_UPSTREAM}/$z/$x/$y.png"
        TOURIST_GLOBAL -> "https://a.tile.opentopomap.org/$z/$x/$y.png"
    }
}

/** Source registry. Global imagery is first so national imagery wins on shared borders. */
object MapLayerProviders {
    val ALL: List<MapLayerProvider> = MapLayerProvider.entries.toList()

    fun forKind(kind: MapLayerKind): List<MapLayerProvider> = when (kind) {
        // Style layer arrays are painted in list order: global at the bottom, then SK, then CZ.
        MapLayerKind.SATELLITE -> listOf(MapLayerProvider.SATELLITE_GLOBAL, MapLayerProvider.SATELLITE_SK, MapLayerProvider.SATELLITE_CZ)
        MapLayerKind.TERRAIN -> listOf(MapLayerProvider.TERRAIN_GLOBAL)
        MapLayerKind.TOURIST -> listOf(MapLayerProvider.TOURIST_GLOBAL)
    }

    /** Null means that the camera has not reported a viewport yet; all providers may then load. */
    fun forBounds(kind: MapLayerKind, bounds: GeoBounds?): List<MapLayerProvider> {
        val providers = forKind(kind)
        return if (bounds == null || !bounds.isValid) providers else providers.filter { it.covers(bounds) }
    }

    fun enabled(selection: MapLayerSelection): List<MapLayerProvider> = buildList {
        if (selection.satellite) addAll(forKind(MapLayerKind.SATELLITE))
        if (selection.terrain) addAll(forKind(MapLayerKind.TERRAIN))
        if (selection.tourist) addAll(forKind(MapLayerKind.TOURIST))
    }
}

enum class MapLayerStatus { OFF, LOADING, READY, ERROR, UNAVAILABLE }

enum class MapLayerReason { OUTSIDE_COVERAGE, NO_DATA, NETWORK, HTTP, INVALID_RESPONSE }

/** UI state for one optional raster layer; provider details stay separate from localized labels. */
data class MapLayerState(
    val enabled: Boolean = false,
    val status: MapLayerStatus = MapLayerStatus.OFF,
    val reason: MapLayerReason? = null,
    val detail: String? = null,
)

/**
 * Small, thread-safe state holder shared by the proxy, map plugin and layers sheet.
 * A later successful tile recovers the ready state without requiring a restart.
 */
class MapLayerController(
    private val kind: MapLayerKind,
    private val providers: List<MapLayerProvider> = MapLayerProviders.forKind(kind),
) {
    private val _state = MutableStateFlow(MapLayerState())
    val state: StateFlow<MapLayerState> = _state.asStateFlow()

    @Volatile
    private var viewport: MapViewport? = null

    @Synchronized
    fun setEnabled(enabled: Boolean) {
        if (!enabled) {
            _state.value = MapLayerState()
            return
        }
        val outside = !hasCoverage()
        _state.value = MapLayerState(
            enabled = true,
            status = if (outside) MapLayerStatus.UNAVAILABLE else MapLayerStatus.LOADING,
            reason = if (outside) MapLayerReason.OUTSIDE_COVERAGE else null,
        )
    }

    @Synchronized
    fun onViewport(value: MapViewport) {
        val previous = viewport
        viewport = value
        if (!state.value.enabled || previous == value) return
        val sources = MapLayerProviders.forBounds(kind, value.bounds).filter { it in providers }
        if (sources.isEmpty()) {
            publish(MapLayerStatus.UNAVAILABLE, MapLayerReason.OUTSIDE_COVERAGE)
        } else {
            publish(MapLayerStatus.LOADING)
        }
    }

    @Synchronized
    fun onStyleReady() {
        if (!state.value.enabled) return
        if (!hasCoverage()) {
            publish(MapLayerStatus.UNAVAILABLE, MapLayerReason.OUTSIDE_COVERAGE)
        } else if (state.value.status == MapLayerStatus.LOADING) {
            publish(MapLayerStatus.READY)
        }
    }

    @Synchronized
    fun onTileResponse(provider: MapLayerProvider, code: Int, contentType: String?) {
        if (!state.value.enabled || !accepts(provider)) return
        when {
            code in 200..299 && contentType?.startsWith("image/") == true -> publish(MapLayerStatus.READY)
            code == 404 -> publish(MapLayerStatus.UNAVAILABLE, MapLayerReason.NO_DATA, "HTTP 404")
            code in 200..299 -> publish(MapLayerStatus.ERROR, MapLayerReason.INVALID_RESPONSE, "HTTP $code")
            else -> publish(MapLayerStatus.ERROR, MapLayerReason.HTTP, "HTTP $code")
        }
    }

    @Synchronized
    fun onTileError(provider: MapLayerProvider, error: String) {
        if (!state.value.enabled || !accepts(provider)) return
        publish(MapLayerStatus.ERROR, MapLayerReason.NETWORK, error.ifBlank { "Unknown network error" })
    }

    @Synchronized
    fun reset() {
        viewport = null
        _state.value = MapLayerState()
    }

    private fun hasCoverage(): Boolean = viewport?.let { value ->
        providers.any { it.covers(value.bounds) }
    } ?: true

    private fun accepts(provider: MapLayerProvider): Boolean =
        provider in providers && (viewport?.let { provider.covers(it.bounds) } ?: true)

    private fun publish(status: MapLayerStatus, reason: MapLayerReason? = null, detail: String? = null) {
        _state.value = state.value.copy(status = status, reason = reason, detail = detail)
    }
}

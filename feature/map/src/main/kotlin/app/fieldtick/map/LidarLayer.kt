package app.fieldtick.map

import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * National airborne-laser-scanning products exposed as WMS or direct XYZ hillshade tiles.
 *
 * The bounding boxes are deliberately used only to prune requests. They are not country polygons:
 * a tile on a border can still be empty, and the proxy reports that as an unavailable tile.
 */
enum class LidarProvider(
    val id: String,
    val coverage: GeoBounds,
    val minZoom: Int,
    val maxZoom: Int,
    val tileProvider: TileProvider,
    val wmsEndpoint: String,
    val wmsLayers: String,
    /** Direct XYZ template used when the national WMS is unavailable; null means WMS-only. */
    val upstreamTileTemplate: String? = null,
    val attribution: Attribution,
) {
    CZ(
        id = "cz",
        // ČÚZK DMR 5G WMS GetCapabilities EX_GeographicBoundingBox, checked 2026-12-24.
        coverage = GeoBounds(48.231993, 11.935918, 51.355160, 18.957139),
        minZoom = 5,
        maxZoom = 18,
        tileProvider = TileProvider.CUZK,
        wmsEndpoint = "https://ags.cuzk.gov.cz/arcgis2/services/dmr5g/ImageServer/WMSServer",
        wmsLayers = "dmr5g:GrayscaleHillshade",
        upstreamTileTemplate = null,
        attribution = Attribution(
            "LIDAR terrain © ČÚZK (CC BY 4.0)",
            "https://cuzk.gov.cz/Uvod/Produkty-a-sluzby/Otevrena-data/Otevrena-data-zakladni-informace.aspx",
        ),
    ),
    SK(
        id = "sk",
        // Archived WMS GetCapabilities (2026-02-10) EX_GeographicBoundingBox. The catalogue states
        // whole-country coverage; the live WMS was unavailable during the December 2026 outage.
        coverage = GeoBounds(47.619588, 16.618586, 49.718375, 22.630248),
        minZoom = 5,
        maxZoom = 18,
        tileProvider = TileProvider.FREEMAP_SK,
        wmsEndpoint = "https://zbgisws.skgeodesy.sk/zbgis_dmr_wms/service.svc/get",
        // GKÚ's DMR WMS layer 0 is the shaded relief; layer 1 is the elevation raster itself.
        wmsLayers = "0",
        // Freemap serves the same ÚGKK SR DMR 5.0 product as XYZ JPEG tiles. The XYZ y coordinate
        // is used directly (a TMS-flipped y returns 404 for the verified Slovak tile).
        upstreamTileTemplate = "https://dmr5-shading.tiles.freemap.sk/{z}/{x}/{y}.jpg",
        attribution = Attribution(
            "LIDAR terrain © ÚGKK SR, 2017-2023 / Freemap Slovakia (CC BY 4.0)",
            "https://wiki.openstreetmap.org/wiki/WikiProject_Slovakia/Sources#ÚGKK_SR_DMR_5.0",
        ),
    ),
    ;

    val sourceId: String get() = "fieldtick-lidar-$id"
    val layerId: String get() = "$sourceId-layer"
    val attributionHtml: String get() = "<a href=\"${attribution.url}\">${attribution.text}</a>"

    fun tileTemplate(base: String): String = "$base/lidar/$id/{z}/{x}/{y}.png"

    fun tileSourceSpec(): TileSourceSpec = TileSourceSpec(
        id = sourceId,
        provider = tileProvider,
        type = TileSourceType.RASTER,
        tileSize = 256,
        minZoom = minZoom,
        maxZoom = maxZoom,
        coverage = coverage,
    )

    fun covers(bounds: GeoBounds): Boolean = coverage.intersects(bounds)

    /** Upstream URL for one XYZ tile, using a direct raster source when one is available. */
    fun tileUrl(z: Int, x: Int, y: Int): String = upstreamTileTemplate
        ?.replace("{z}", z.toString())
        ?.replace("{x}", x.toString())
        ?.replace("{y}", y.toString())
        ?: wmsUrl(z, x, y)

    /** WMS 1.3.0 GetMap for one XYZ tile, in the Web Mercator CRS supported by the services. */
    fun wmsUrl(z: Int, x: Int, y: Int): String {
        val b = GeoMath.tileBounds(z, x, y)
        val (minX, minY) = GeoMath.toWebMercator(b.south, b.west)
        val (maxX, maxY) = GeoMath.toWebMercator(b.north, b.east)
        fun f(v: Double) = String.format(Locale.ROOT, "%.3f", v)
        return "$wmsEndpoint?SERVICE=WMS&VERSION=1.3.0&REQUEST=GetMap&LAYERS=$wmsLayers&STYLES=&CRS=EPSG:3857" +
            "&BBOX=${f(minX)},${f(minY)},${f(maxX)},${f(maxY)}&WIDTH=256&HEIGHT=256&FORMAT=image/png&TRANSPARENT=true"
    }
}

/** Source registry. Slovakia is added first so Czechia wins on the shared border, as in Satellite. */
object LidarSources {
    val ALL: List<LidarProvider> = listOf(LidarProvider.SK, LidarProvider.CZ)
    val attributions: List<Attribution> get() = ALL.map { it.attribution }

    /** Null means that the camera has not reported a viewport yet; all providers may then load. */
    fun forBounds(bounds: GeoBounds?): List<LidarProvider> =
        if (bounds == null || !bounds.isValid) ALL else ALL.filter { it.covers(bounds) }
}

enum class LidarLayerStatus { OFF, LOADING, READY, ERROR, UNAVAILABLE }

enum class LidarLayerReason { OUTSIDE_COVERAGE, NO_DATA, NETWORK, HTTP, INVALID_RESPONSE }

/** UI state for the optional LIDAR overlay; raw provider details are kept separate from labels. */
data class LidarLayerState(
    val enabled: Boolean = false,
    val status: LidarLayerStatus = LidarLayerStatus.OFF,
    val reason: LidarLayerReason? = null,
    val detail: String? = null,
)

/**
 * Small, thread-safe state holder shared by the map proxy, its plugin and the layers sheet.
 * A successful style load marks the layer ready; a failed tile changes it to an honest error or
 * unavailable state. A later successful tile can recover the ready state without a restart.
 */
class LidarLayerController {
    private val _state = MutableStateFlow(LidarLayerState())
    val state: StateFlow<LidarLayerState> = _state.asStateFlow()

    @Volatile
    private var viewport: MapViewport? = null

    @Synchronized
    fun setEnabled(enabled: Boolean) {
        if (!enabled) {
            _state.value = LidarLayerState()
            return
        }
        val outside = !hasCoverage()
        _state.value = LidarLayerState(
            enabled = true,
            status = if (outside) LidarLayerStatus.UNAVAILABLE else LidarLayerStatus.LOADING,
            reason = if (outside) LidarLayerReason.OUTSIDE_COVERAGE else null,
        )
    }

    @Synchronized
    fun onViewport(value: MapViewport) {
        val previous = viewport
        viewport = value
        if (!state.value.enabled || previous == value) return
        val sources = LidarSources.forBounds(value.bounds)
        if (sources.isEmpty()) {
            publish(LidarLayerStatus.UNAVAILABLE, LidarLayerReason.OUTSIDE_COVERAGE)
        } else {
            publish(LidarLayerStatus.LOADING)
        }
    }

    @Synchronized
    fun onStyleReady() {
        if (!state.value.enabled) return
        if (!hasCoverage()) {
            publish(LidarLayerStatus.UNAVAILABLE, LidarLayerReason.OUTSIDE_COVERAGE)
        } else if (state.value.status == LidarLayerStatus.LOADING) {
            publish(LidarLayerStatus.READY)
        }
    }

    @Synchronized
    fun onTileResponse(provider: LidarProvider, code: Int, contentType: String?) {
        if (!state.value.enabled || !accepts(provider)) return
        when {
            code in 200..299 && contentType?.startsWith("image/") == true -> publish(LidarLayerStatus.READY)
            code == 404 -> publish(LidarLayerStatus.UNAVAILABLE, LidarLayerReason.NO_DATA, "HTTP 404")
            code in 200..299 -> publish(LidarLayerStatus.ERROR, LidarLayerReason.INVALID_RESPONSE, "HTTP $code")
            else -> publish(LidarLayerStatus.ERROR, LidarLayerReason.HTTP, "HTTP $code")
        }
    }

    @Synchronized
    fun onTileError(provider: LidarProvider, error: String) {
        if (!state.value.enabled || !accepts(provider)) return
        publish(LidarLayerStatus.ERROR, LidarLayerReason.NETWORK, error.ifBlank { "Unknown network error" })
    }

    @Synchronized
    fun reset() {
        viewport = null
        _state.value = LidarLayerState()
    }

    private fun hasCoverage(): Boolean = viewport?.let { LidarSources.forBounds(it.bounds).isNotEmpty() } ?: true

    private fun accepts(provider: LidarProvider): Boolean =
        viewport?.let { provider.covers(it.bounds) } ?: true

    private fun publish(status: LidarLayerStatus, reason: LidarLayerReason? = null, detail: String? = null) {
        _state.value = state.value.copy(status = status, reason = reason, detail = detail)
    }
}

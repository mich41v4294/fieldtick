package app.fieldtick.map

import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * National terrain and airborne-laser-scanning products exposed as WMS or direct XYZ hillshade tiles.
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
    val wmsEndpoint: String? = null,
    val wmsLayers: String = "",
    /** CRS advertised by the service; CRS:84 uses longitude/latitude bbox order. */
    val wmsCrs: String = "EPSG:3857",
    /** Direct XYZ template used when the national WMS is unavailable; null means WMS-only. */
    val upstreamTileTemplate: String? = null,
    val attribution: Attribution,
    /** False when the provider's terms disallow automatic offline harvesting. */
    val offlineAllowed: Boolean = true,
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
    PL(
        id = "pl",
        // Geoportal's Raster layer EX_GeographicBoundingBox, checked 2026-12-25. This is a
        // bounding box, not a claim that every border pixel contains a terrain tile.
        coverage = GeoBounds(48.880529, 13.753705, 54.950005, 24.774761),
        minZoom = 5,
        maxZoom = 18,
        tileProvider = TileProvider.GUGIK_PL,
        wmsEndpoint = "https://mapy.geoportal.gov.pl/wss/service/PZGIK/NMT/GRID1/WMS/ShadedRelief",
        wmsLayers = "Raster",
        // This service does not advertise EPSG:3857. CRS:84 is longitude/latitude order in WMS 1.3.0.
        wmsCrs = "CRS:84",
        attribution = Attribution(
            "LIDAR terrain © GUGiK / Geoportal.gov.pl",
            "https://www.geoportal.gov.pl/en/data/digital-elevation-model-dem/",
        ),
        // The service AccessConstraints exclude automatic image harvesting.
        offlineAllowed = false,
    ),
    DE(
        id = "de",
        // BKG basemap.de capabilities EX_GeographicBoundingBox, checked 2026-12-25.
        // The rectangle includes border spillover; it is not a populated-coverage claim.
        coverage = GeoBounds(45.2375427360256, 0.10594674240568917, 56.84787345153813, 20.448891294525627),
        minZoom = 5,
        maxZoom = 18,
        tileProvider = TileProvider.BKG_DE,
        wmsEndpoint = "https://sgx.geodatenzentrum.de/wms_basemapde_schummerung",
        wmsLayers = "de_basemapde_web_raster_hillshade",
        attribution = Attribution(
            "LIDAR terrain © GeoBasis-DE / BKG, 2021 (CC BY 4.0)",
            "https://creativecommons.org/licenses/by/4.0/",
        ),
    ),
    AT(
        id = "at",
        // basemap.at WMTS bmapgelaende WGS84BoundingBox, checked 2026-12-25.
        coverage = GeoBounds(46.358770, 8.782379, 49.037872, 17.5),
        minZoom = 5,
        maxZoom = 17,
        tileProvider = TileProvider.BASEMAP_AT,
        // WMTS ResourceURL is {z}/{TileRow}/{TileCol}; MapLibre supplies x=TileCol, y=TileRow.
        upstreamTileTemplate = "https://mapsneu.wien.gv.at/basemap/bmapgelaende/grau/google3857/{z}/{y}/{x}.jpeg",
        attribution = Attribution(
            "Data source: basemap.at (CC BY 4.0)",
            "https://basemap.at/",
        ),
    ),
    HU(
        id = "hu",
        // Lechner DDM25 INSPIRE capabilities EX_GeographicBoundingBox, checked 2026-12-25.
        coverage = GeoBounds(45.67055052968132, 16.012113988914162, 48.60925345186255, 22.94866944371534),
        minZoom = 5,
        // The source is a 25 m grid; avoid pretending that higher zooms add detail.
        maxZoom = 14,
        tileProvider = TileProvider.LECHNER_HU,
        wmsEndpoint = "https://inspire.lechnerkozpont.hu/geoservices/ddm25/service",
        wmsLayers = "EL.DEM25",
        attribution = Attribution(
            "Terrain © Lechner Knowledge Center (CC BY 4.0)",
            "https://creativecommons.org/licenses/by/4.0/",
        ),
    ),
    SI(
        id = "si",
        // e-prostor WMS service-root EX_GeographicBoundingBox, checked 2026-12-25. The LIDAR layer's
        // own bbox in the capabilities is a broken single-tile box (~250 × 290 m), so the service
        // extent is used; live probes show partial coverage with stable gaps (docs/LIDAR_SOURCES.md).
        coverage = GeoBounds(45.38489900207312, 13.156452347013044, 47.0122049982773, 16.70686132830782),
        minZoom = 5,
        // The service publishes no scale denominators; z18 over Ljubljana returns real PNGs (2026-12-25).
        maxZoom = 18,
        tileProvider = TileProvider.GURS_SI,
        wmsEndpoint = "https://ipi.eprostor.gov.si/wms-si-gurs-dts/ows",
        // "Podoba analitičnega senčenja" — the GURS LiDAR analytical hillshade (PAS) product.
        wmsLayers = "SI.GURS.ZPDZ:LIDAR",
        // The LIDAR layer advertises EPSG:3794 and CRS:84; CRS:84 is longitude/latitude order in WMS 1.3.0.
        wmsCrs = "CRS:84",
        // The GURS credit must name the source, the data type and a time reference; the date is the
        // dataset status date (verified 2026-12-25), as GURS publishes no per-sheet acquisition date.
        attribution = Attribution(
            "LIDAR terrain © Geodetska uprava Republike Slovenije, 2026-12-25 (CC BY 4.0)",
            "https://www.e-prostor.gov.si/dostopi/javni-dostop/",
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
        offlineAllowed = offlineAllowed,
    )

    fun covers(bounds: GeoBounds): Boolean = coverage.intersects(bounds)

    /** Upstream URL for one XYZ tile, using a direct raster source when one is available. */
    fun tileUrl(z: Int, x: Int, y: Int): String = upstreamTileTemplate
        ?.replace("{z}", z.toString())
        ?.replace("{x}", x.toString())
        ?.replace("{y}", y.toString())
        ?: wmsUrl(z, x, y)

    /** WMS 1.3.0 GetMap for one XYZ tile, using the CRS and axis order advertised by the provider. */
    fun wmsUrl(z: Int, x: Int, y: Int): String {
        val endpoint = requireNotNull(wmsEndpoint) { "LIDAR provider $id uses direct XYZ tiles" }
        require(wmsLayers.isNotBlank()) { "LIDAR provider $id has no WMS layer" }
        val b = GeoMath.tileBounds(z, x, y)
        val bbox: List<Double> = if (wmsCrs == "CRS:84") {
            // WMS 1.3.0 CRS:84 is longitude,latitude (unlike EPSG:4326's latitude,longitude).
            listOf(b.west, b.south, b.east, b.north)
        } else {
            val (minX, minY) = GeoMath.toWebMercator(b.south, b.west)
            val (maxX, maxY) = GeoMath.toWebMercator(b.north, b.east)
            listOf(minX, minY, maxX, maxY)
        }
        fun f(v: Double) = String.format(Locale.ROOT, if (wmsCrs == "CRS:84") "%.6f" else "%.3f", v)
        val bboxText = bbox.joinToString(",") { f(it) }
        return "$endpoint?SERVICE=WMS&VERSION=1.3.0&REQUEST=GetMap&LAYERS=$wmsLayers&STYLES=&CRS=$wmsCrs" +
            "&BBOX=$bboxText&WIDTH=256&HEIGHT=256&FORMAT=image/png&TRANSPARENT=true"
    }
}

/**
 * Source registry, bottom to top. Slovakia is added first so Czechia wins on the shared border,
 * as in Satellite; later regional providers win only where their advertised boxes overlap.
 * Slovenia is last: its box reaches into the Austrian and Hungarian boxes, but its tiles outside
 * Slovenia are transparent, so the neighbour below shows through, while real Slovenian tiles
 * (e.g. Prekmurje, where the Hungarian service returns an empty tile) win over the neighbour.
 */
object LidarSources {
    val ALL: List<LidarProvider> = listOf(
        LidarProvider.SK, LidarProvider.CZ, LidarProvider.PL, LidarProvider.DE, LidarProvider.AT, LidarProvider.HU,
        LidarProvider.SI,
    )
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

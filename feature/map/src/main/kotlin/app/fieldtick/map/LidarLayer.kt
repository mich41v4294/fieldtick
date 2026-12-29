package app.fieldtick.map

import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Lowest zoom at which national LiDAR tiles are requested. Below it every tile straddles borders and
 * the product is not meaningful; the seamless ~30 m terrain hillshade ([StyleComposer]) covers those
 * zoom levels instead.
 */
const val LIDAR_MIN_ZOOM = 8

/** Light hillshade grey (0xRRGGBB) that partly transparent pixels of the Slovak WMS are flattened onto. */
const val SK_FLAT_GREY = 0xE6E6E6


/**
 * National terrain and airborne-laser-scanning products exposed as WMS or direct XYZ hillshade tiles.
 *
 * The bounding boxes only prune requests. They are not country polygons: they spill over
 * neighbouring countries, where some providers answer with opaque no-data pixels (basemap.at grey
 * JPEGs, dark WMS gaps). [MapProxy] therefore masks every proxied tile against the provider's
 * border polygon ([CountryBorders]) pixel by pixel ([TileMasker]), and keys [noData] colours to
 * transparent. Tiles wholly outside the polygon are never fetched.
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
    /** Opaque no-data colours this provider paints outside its data (made transparent); null when none are known. */
    val noData: NoData? = null,
    /**
     * Opaque 0xRRGGBB the provider's tiles are flattened onto (alpha dropped) before border masking, for hillshades whose
     * service returns partly transparent pixels inside the country (they would show the base map through as holes).
     */
    val flattenOnto: Int? = null,
    /** Value of the WMS TRANSPARENT parameter; false asks the service for an opaque image. */
    val wmsTransparent: Boolean = true,
    /** Second source used only while the primary is down (see [LidarFailover]); null when there is none. */
    val fallback: LidarFallback? = null,
) {
    CZ(
        id = "cz",
        // ČÚZK DMR 5G WMS GetCapabilities EX_GeographicBoundingBox, checked 2026-12-24.
        coverage = GeoBounds(48.231993, 11.935918, 51.355160, 18.957139),
        minZoom = LIDAR_MIN_ZOOM,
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
        minZoom = LIDAR_MIN_ZOOM,
        maxZoom = 18,
        tileProvider = TileProvider.GKU_DMR_SK,
        // Primary: the national ZBGIS DMR 5.0 WMS (CC BY 4.0, author GKÚ Bratislava). Capabilities were not
        // readable during the December 2026 outage (HTTP 503); layer "0" is the shaded relief per the archived
        // capabilities. CRS EPSG:3857 is assumed (the advertised list was not re-read), see docs/LIDAR_SOURCES.md.
        wmsEndpoint = "https://zbgisws.skgeodesy.sk/zbgis_dmr_wms/service.svc/get",
        wmsLayers = "0",
        // The service's PNGs carry real transparency in places (owner screenshot: irregular holes over forest and
        // shaded terrain showing the base map). Ask for an opaque image and flatten any remaining alpha onto the
        // light hillshade grey so the relief is continuous; the border mask still clears pixels outside Slovakia.
        wmsTransparent = false,
        flattenOnto = SK_FLAT_GREY,
        attribution = Attribution(
            "LIDAR terrain © GKÚ Bratislava, ÚGKK SR (CC BY 4.0)",
            "https://www.gku.sk/gku/produkty-sluzby/zbgis/wms.html",
        ),
        // Fallback: Freemap's grey DMR 5.0 XYZ hillshade, used only while the national portal fails.
        // The XYZ y coordinate is used directly (a TMS-flipped y returns 404 for the verified Slovak tile).
        fallback = LidarFallback(
            tileTemplate = "https://dmr5-shading.tiles.freemap.sk/{z}/{x}/{y}.jpg",
            tileProvider = TileProvider.FREEMAP_SK,
            attribution = Attribution(
                "LIDAR terrain © ÚGKK SR, 2017-2023 / Freemap Slovakia (CC BY 4.0), national portal unavailable",
                "https://wiki.openstreetmap.org/wiki/WikiProject_Slovakia/Sources#ÚGKK_SR_DMR_5.0",
            ),
        ),
    ),
    PL(
        id = "pl",
        // Geoportal's Raster layer EX_GeographicBoundingBox, checked 2026-12-25. This is a
        // bounding box, not a claim that every border pixel contains a terrain tile.
        coverage = GeoBounds(48.880529, 13.753705, 54.950005, 24.774761),
        minZoom = LIDAR_MIN_ZOOM,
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
        minZoom = LIDAR_MIN_ZOOM,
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
        minZoom = LIDAR_MIN_ZOOM,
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
        minZoom = LIDAR_MIN_ZOOM,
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
        minZoom = LIDAR_MIN_ZOOM,
        // The service publishes no scale denominators; z18 over Ljubljana returns real PNGs (2026-12-25).
        maxZoom = 18,
        tileProvider = TileProvider.GURS_SI,
        wmsEndpoint = "https://ipi.eprostor.gov.si/wms-si-gurs-dts/ows",
        // "Podoba analitičnega senčenja" — the GURS LiDAR analytical hillshade (PAS) product.
        wmsLayers = "SI.GURS.ZPDZ:LIDAR",
        // The LIDAR layer advertises EPSG:3794 and CRS:84; CRS:84 is longitude/latitude order in WMS 1.3.0.
        wmsCrs = "CRS:84",
        // The WMS paints gaps and the area outside Slovenia opaque dark.
        noData = NoData(intArrayOf(0x000000)),
        // The GURS credit must name the source, the data type and a time reference; the date is the
        // dataset status date (verified 2026-12-25), as GURS publishes no per-sheet acquisition date.
        attribution = Attribution(
            "LIDAR terrain © Geodetska uprava Republike Slovenije, 2026-12-25 (CC BY 4.0)",
            "https://www.e-prostor.gov.si/dostopi/javni-dostop/",
        ),
    ),
    CH(
        id = "ch",
        // Switzerland and Liechtenstein extent; the WMTS answers blank (transparent) tiles outside it.
        // The layer's own WGS84BoundingBox was not read, so this is a conservative country box.
        coverage = GeoBounds(45.80, 5.90, 47.90, 10.60),
        minZoom = LIDAR_MIN_ZOOM,
        maxZoom = 18,
        tileProvider = TileProvider.SWISSTOPO_CH,
        // swisstopo WMTS REST template: /{layer}/default/{time}/3857/{z}/{x}/{y}.png (x=TileCol, y=TileRow).
        upstreamTileTemplate = "https://wmts.geo.admin.ch/1.0.0/ch.swisstopo.swissalti3d-reliefschattierung/" +
            "default/current/3857/{z}/{x}/{y}.png",
        attribution = Attribution(
            "Terrain © swisstopo, swissALTI3D (OGD)",
            "https://www.swisstopo.admin.ch/en/terms-of-use-free-geodata-and-geoservices",
        ),
    ),
    FR(
        id = "fr",
        // Metropolitan France incl. Corsica. LiDAR HD coverage is still being completed, so parts of
        // the box return blank tiles; the layer's own bounding box was not read.
        coverage = GeoBounds(41.30, -5.20, 51.15, 9.65),
        minZoom = LIDAR_MIN_ZOOM,
        // z18 returns real tiles, z19 returns 404 (2026-12-26).
        maxZoom = 18,
        tileProvider = TileProvider.IGN_FR,
        upstreamTileTemplate = "https://data.geopf.fr/wmts?SERVICE=WMTS&REQUEST=GetTile&VERSION=1.0.0" +
            "&LAYER=IGNF_LIDAR-HD_MNT_ELEVATION.ELEVATIONGRIDCOVERAGE.SHADOW&STYLE=normal" +
            "&FORMAT=image/png&TILEMATRIXSET=PM&TILEMATRIX={z}&TILEROW={y}&TILECOL={x}",
        attribution = Attribution(
            "LIDAR terrain © IGN, LiDAR HD (Licence Ouverte 2.0)",
            "https://geoservices.ign.fr/lidarhd",
        ),
    ),
    ES(
        id = "es",
        // IDEE MDT WMTS WGS84BoundingBox (Spain incl. the Canary Islands); outside Spain the service
        // returns blank tiles (verified over Toulouse and Lisbon, 2026-12-26).
        coverage = GeoBounds(27.634, -18.211, 43.944, 4.779),
        minZoom = LIDAR_MIN_ZOOM,
        // The service pre-generates tiles to level 17.
        maxZoom = 17,
        tileProvider = TileProvider.IGN_ES,
        upstreamTileTemplate = "https://wmts-mapa-lidar.idee.es/lidar?service=WMTS&request=GetTile&version=1.0.0" +
            "&layer=EL.GridCoverageDSM&style=default&format=image/png&TileMatrixSet=GoogleMapsCompatible" +
            "&TileMatrix={z}&TileRow={y}&TileCol={x}",
        attribution = Attribution(
            "LIDAR surface © IGN-CNIG, PNOA-LiDAR (CC BY 4.0 scne.es)",
            "https://datos.gob.es/es/catalogo/e00125901-spaign-mapa-lidar",
        ),
    ),
    BE_FL(
        id = "be-fl",
        // DHMV WMS service EX_GeographicBoundingBox (Flanders), checked 2026-12-26.
        coverage = GeoBounds(50.64, 2.52, 51.51, 5.94),
        minZoom = LIDAR_MIN_ZOOM,
        maxZoom = 18,
        tileProvider = TileProvider.DIGITAAL_VLAANDEREN_BE,
        wmsEndpoint = "https://geo.api.vlaanderen.be/DHMV/wms",
        // DHMV II multidirectional hillshade, 25 cm; the service returns blank tiles outside Flanders.
        wmsLayers = "DHMV_II_HILL_25cm",
        attribution = Attribution(
            "LIDAR terrain © Digitaal Vlaanderen, DHMV II",
            "https://www.vlaanderen.be/digitaal-vlaanderen/onze-oplossingen/geografische-webdiensten/gebruiksrecht-en-privacyverklaring-geografische-webdiensten",
        ),
    ),
    BE_WA(
        id = "be-wa",
        // SPW hillshade WMS EX_GeographicBoundingBox (Wallonia), checked 2026-12-26.
        coverage = GeoBounds(49.483643, 2.838303, 50.822438, 6.433182),
        minZoom = LIDAR_MIN_ZOOM,
        maxZoom = 18,
        tileProvider = TileProvider.SPW_WALLONIE_BE,
        wmsEndpoint = "https://geoservices.wallonie.be/arcgis/services/RELIEF/WALLONIE_MNT_2021_2022_HILLSHADE/MapServer/WMSServer",
        // Hillshade of the 0.5 m LiDAR 2021-2022 MNT; layer name is "0".
        wmsLayers = "0",
        attribution = Attribution(
            "LIDAR terrain © SPW (Service public de Wallonie), 2021-2022",
            "https://geoportail.wallonie.be/files/documents/ConditionsSPW/LicServicesSPW.pdf",
        ),
    ),
    GB(
        id = "gb",
        // Lidar_Composite_Hillshade_DTM_1m EX_GeographicBoundingBox (England), checked 2026-12-26.
        coverage = GeoBounds(49.8506, -7.1048, 55.8771, 2.0843),
        minZoom = LIDAR_MIN_ZOOM,
        maxZoom = 18,
        tileProvider = TileProvider.ENVIRONMENT_AGENCY_GB,
        wmsEndpoint = "https://environment.data.gov.uk/spatialdata/lidar-composite-digital-terrain-model-dtm-1m-2022/wms",
        wmsLayers = "Lidar_Composite_Hillshade_DTM_1m",
        // The layer advertises EPSG:27700 and CRS:84 only; CRS:84 is longitude/latitude order.
        wmsCrs = "CRS:84",
        attribution = Attribution(
            "Contains Environment Agency information © Environment Agency (OGL v3.0)",
            "https://www.nationalarchives.gov.uk/doc/open-government-licence/version/3/",
        ),
    ),
    NL(
        id = "nl",
        // AHN4 DTM 50 cm ImageServer extent (RD New 10000-280000 / 306250-618750), converted to WGS 84;
        // the server answers a small blank tile outside the Netherlands (verified over Antwerp).
        coverage = GeoBounds(50.70, 3.30, 53.60, 7.25),
        minZoom = LIDAR_MIN_ZOOM,
        maxZoom = 18,
        tileProvider = TileProvider.AHN_NL,
        // ArcGIS ImageServer exportImage in Web Mercator; "{bbox}" is the tile's EPSG:3857 extent.
        // The raster function is the static (fixed sun, no per-view stretch) grey hillshade.
        upstreamTileTemplate = "https://ahn.arcgisonline.nl/arcgis/rest/services/Hoogtebestand/" +
            "AHN4_DTM_50cm/ImageServer/exportImage?bbox={bbox}&bboxSR=3857&imageSR=3857&size=256,256" +
            "&format=png&f=image&renderingRule=%7B%22rasterFunction%22%3A%22AHN%20-%20Hillshade%20(statisch)%22%7D",
        attribution = Attribution(
            "LIDAR terrain © AHN (CC0) / Esri Nederland",
            "https://www.ahn.nl/",
        ),
    ),
    IT_BZ(
        id = "it-bz",
        // South Tyrol hillshade WMS EX_GeographicBoundingBox, checked 2026-12-26; blank (transparent)
        // outside the province.
        coverage = GeoBounds(46.179204, 10.348579, 47.170276, 12.586108),
        minZoom = LIDAR_MIN_ZOOM,
        maxZoom = 18,
        tileProvider = TileProvider.SOUTH_TYROL_IT,
        wmsEndpoint = "https://geoservices.buergernetz.bz.it/mapproxy/wms",
        // Hillshade of the 0.5 m LiDAR digital terrain model (DGM / DTM).
        wmsLayers = "p_bz-Elevation:DigitalTerrainModel-0.5m-Hillshade",
        attribution = Attribution(
            "LIDAR terrain © Autonome Provinz Bozen – Südtirol",
            "https://geokatalog.buergernetz.bz.it/",
        ),
    ),
    ;

    val sourceId: String get() = "fieldtick-lidar-$id"
    val layerId: String get() = "$sourceId-layer"
    val attributionHtml: String get() = "<a href=\"${attribution.url}\">${attribution.text}</a>"

    fun tileTemplate(base: String): String = "$base/$tileSpace/$id/{z}/{x}/{y}.png"

    /** URL space of this provider's tiles; a new name is a fresh cache key (Slovakia: "lidar4", flattened alpha). */
    val tileSpace: String get() = if (flattenOnto != null) "lidar4" else "lidar3"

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

    /**
     * True when [bounds] survives this provider's border mask: a tile is fetched only when it
     * intersects the polygon every provider has in [CountryBorders].
     */
    fun insideBorders(bounds: GeoBounds): Boolean {
        val rings = CountryBorders.rings(id) ?: return true
        return CountryBorders.intersects(rings, bounds)
    }

    /** Upstream URL for one XYZ tile, using a direct raster source when one is available. */
    fun tileUrl(z: Int, x: Int, y: Int): String = upstreamTileTemplate
        ?.replace("{z}", z.toString())
        ?.replace("{x}", x.toString())
        ?.replace("{y}", y.toString())
        ?.replace("{bbox}", webMercatorBbox(z, x, y))
        ?: wmsUrl(z, x, y)

    /** Upstream URL of the fallback source for one tile; null when the provider has none. */
    fun fallbackTileUrl(z: Int, x: Int, y: Int): String? = fallback?.tileTemplate
        ?.replace("{z}", z.toString())
        ?.replace("{x}", x.toString())
        ?.replace("{y}", y.toString())

    /** Tile extent as "minX,minY,maxX,maxY" in EPSG:3857 metres, for ArcGIS-style export endpoints. */
    private fun webMercatorBbox(z: Int, x: Int, y: Int): String {
        val b = GeoMath.tileBounds(z, x, y)
        val (minX, minY) = GeoMath.toWebMercator(b.south, b.west)
        val (maxX, maxY) = GeoMath.toWebMercator(b.north, b.east)
        return listOf(minX, minY, maxX, maxY).joinToString(",") { String.format(Locale.ROOT, "%.3f", it) }
    }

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
            "&BBOX=$bboxText&WIDTH=256&HEIGHT=256&FORMAT=image/png&TRANSPARENT=$wmsTransparent"
    }
}

/**
 * Source registry, bottom to top. Slovakia is added first so Czechia wins on the shared border,
 * as in Satellite; later regional providers win only where their advertised boxes overlap.
 * Slovenia is last: its box reaches into the Austrian and Hungarian boxes, but [CountryBorders]
 * masking keeps each source's tiles inside its own country, so only genuine border tiles stack —
 * and there real Slovenian tiles (e.g. Prekmurje, where the Hungarian service returns an empty
 * tile) still win over the neighbour.
 */
object LidarSources {
    val ALL: List<LidarProvider> = listOf(
        LidarProvider.SK, LidarProvider.CZ, LidarProvider.PL, LidarProvider.DE, LidarProvider.AT, LidarProvider.HU,
        LidarProvider.GB, LidarProvider.NL, LidarProvider.BE_FL, LidarProvider.BE_WA, LidarProvider.FR, LidarProvider.CH,
        LidarProvider.ES, LidarProvider.IT_BZ,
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

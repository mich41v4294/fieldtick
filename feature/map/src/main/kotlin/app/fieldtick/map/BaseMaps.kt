package app.fieldtick.map

import androidx.annotation.StringRes
import app.fieldtick.model.MapStyle

/**
 * Tile providers and the terms that govern them. Every network URL the map loads is listed here,
 * so a policy review only has to read this file.
 *
 * Research summary (2026-12-23):
 * - OpenFreeMap (https://openfreemap.org/, https://openfreemap.org/quick_start/): free, no key, no
 *   registration, commercial use OK. **Offline downloads allowed up to 3,000 tiles and 50 MB per
 *   user-started download**, ≤ 4 parallel requests (or MapLibre Native's default), unique
 *   User-Agent, attribution required.
 * - AWS Terrain Tiles / Mapzen terrarium (https://registry.opendata.aws/terrain-tiles/): open data on
 *   S3, no key, no stated limits; attribution per
 *   https://github.com/tilezen/joerd/blob/master/docs/attribution.md (EU-DEM/Copernicus, SRTM…).
 * - ČÚZK ortofoto (CZ): open data under CC BY 4.0 (ČÚZK spatial-data terms); network services free
 *   for commercial and non-commercial use "if the scope of use does not harm the provider"
 *   (Podmínky poskytování síťových služeb ČÚZK v1.0, 2016). Attribution "ČÚZK – on-line" / "© ČÚZK".
 * - GKÚ Bratislava / ÚGKK SR ortofotomozaika (SK): WMS AccessConstraints = CC BY 4.0, Fees = none.
 * - LIDAR/terrain: ČÚZK DMR 5G, ÚGKK SR DMR 5.0, GUGiK Poland, BKG Germany, basemap.at,
 *   Lechner Hungary, GURS Slovenia, swisstopo, IGN France, IGN-CNIG Spain, Digitaal Vlaanderen,
 *   SPW Wallonie and the Environment Agency (England). Licences, coverage, formats and the Slovak WMS outage
 *   are documented in docs/LIDAR_SOURCES.md.
 * - NOT used: tile.openstreetmap.org (OSMF tile policy forbids offline/prefetch: "Offline use is not
 *   permitted"), OpenTopoMap (bulk downloads only tolerated "if the server is not overloaded";
 *   no offline permission), Mapy.com (API key, own terms; could be an optional online layer later).
 */
enum class TileProvider(
    val displayName: String,
    /** Hard cap on tiles from this provider per user-started offline download (null = none). */
    val maxTilesPerDownload: Int?,
    /** Hard cap on bytes from this provider per download (null = none). */
    val maxBytesPerDownload: Long?,
    /** Rough average tile size for estimates. */
    val avgTileBytes: Long,
) {
    /** Policy: ≤ 3,000 tiles and ≤ 50 MB per download. */
    OPENFREEMAP("OpenFreeMap", 3_000, 50L * 1024 * 1024, 22_000),

    /** No stated limit; capped by region size anyway. */
    AWS_TERRAIN("AWS Terrain Tiles", null, null, 95_000),

    /** No stated limit; self-imposed courtesy cap so we never "harm the provider". */
    CUZK("ČÚZK", 3_000, null, 28_000),

    /** No stated limit; self-imposed courtesy cap. */
    GKU_SK("GKÚ Bratislava", 3_000, null, 20_000),

    /** National ZBGIS DMR 5.0 hillshade WMS (GKÚ Bratislava, CC BY 4.0, no fees); courtesy offline cap. */
    GKU_DMR_SK("GKÚ Bratislava / ZBGIS DMR 5.0", 3_000, null, 20_000),

    /** Freemap Slovakia's DMR 5.0 hillshade, used only while the national portal is down; never for offline packs (terms unpublished). */
    FREEMAP_SK("Freemap Slovakia / ÚGKK SR", 3_000, null, 20_000),

    /** Polish GUGiK shaded relief; offline harvesting is disabled by the service terms. */
    GUGIK_PL("GUGiK / Geoportal Poland", 3_000, null, 28_000),

    /** National BKG DGM5 hillshade; CC BY 4.0, with a courtesy offline cap. */
    BKG_DE("GeoBasis-DE / BKG", 3_000, null, 45_000),

    /** Austrian open-government basemap; CC BY 4.0 requires the basemap.at credit. */
    BASEMAP_AT("basemap.at / Geoland", 3_000, null, 25_000),

    /** Hungarian national DEM25; CC BY 4.0, with a courtesy offline cap. */
    LECHNER_HU("Lechner Knowledge Centre", 3_000, null, 25_000),

    /** Slovenian GURS LiDAR analytical hillshade via the e-prostor WMS; CC BY 4.0, courtesy cap. */
    GURS_SI("GURS / e-prostor Slovenia", 3_000, null, 45_000),

    /** swisstopo swissALTI3D hillshade (WMTS); free OGD, source credit required, courtesy cap. */
    SWISSTOPO_CH("swisstopo / swissALTI3D", 3_000, null, 40_000),

    /** IGN Géoplateforme LiDAR HD terrain-model hillshade (WMTS); Licence Ouverte 2.0, courtesy cap. */
    IGN_FR("IGN Géoplateforme / LiDAR HD", 3_000, null, 55_000),

    /** IGN-CNIG PNOA-LiDAR shaded surface model (WMTS); CC BY 4.0, courtesy cap. */
    IGN_ES("IGN-CNIG / PNOA-LiDAR", 3_000, null, 80_000),

    /** Digitaal Vlaanderen DHMV II multidirectional hillshade (WMS); free web-service use, courtesy cap. */
    DIGITAAL_VLAANDEREN_BE("Digitaal Vlaanderen / DHMV II", 3_000, null, 40_000),

    /** SPW Wallonie LiDAR 2021-2022 terrain hillshade (WMS); catalogue open data, courtesy cap. */
    SPW_WALLONIE_BE("SPW Wallonie / MNT LiDAR", 3_000, null, 45_000),

    /** Environment Agency LIDAR composite DTM hillshade (WMS); OGL v3.0, courtesy cap. */
    ENVIRONMENT_AGENCY_GB("Environment Agency / LIDAR composite", 3_000, null, 45_000),

    /** AHN4 DTM 0.5 m hillshade via the Esri Nederland ImageServer; AHN data is CC0, courtesy cap. */
    AHN_NL("AHN / Esri Nederland", 3_000, null, 45_000),

    /** Autonomous Province of Bolzano - South Tyrol DTM 0.5 m hillshade (WMS); service states no fees or constraints, courtesy cap. */
    SOUTH_TYROL_IT("Autonome Provinz Bozen – Südtirol", 3_000, null, 45_000),

    /** CC BY 4.0 2016 mosaic; no numeric limit is published, so use a courtesy cap. */
    EOX_SENTINEL2("EOX Sentinel-2 cloudless", 3_000, null, 45_000),

    /** CENIA MapCache (III. vojenske mapovani, EPSG:5514 WMTS, warped on the device); licence being confirmed, so no offline packs. */
    CENIA("CENIA", 3_000, null, 90_000),

    /** Public tile service: interactive use and ambient cache, not offline-region prefetching. */
    OPEN_TOPO_MAP("OpenTopoMap", null, null, 35_000),
}

enum class TileSourceType { VECTOR, RASTER, RASTER_DEM }

/** A tiled source inside a style, as far as offline sizing is concerned. */
data class TileSourceSpec(
    val id: String,
    val provider: TileProvider,
    val type: TileSourceType,
    /** Tile size declared in the style (MapLibre's offline cover depends on it). */
    val tileSize: Int,
    val minZoom: Int,
    val maxZoom: Int,
    /** Data coverage; tiles outside are never requested (the proxy answers 404 locally). */
    val coverage: GeoBounds? = null,
    /** False for public services whose terms prohibit offline-region prefetching. */
    val offlineAllowed: Boolean = true,
)

data class Attribution(val text: String, val url: String)

/**
 * A concrete base map. [MapStyle] (user setting) maps onto these via [BaseMap.forStyle].
 * [styleUrl] is a stable virtual URL served by [MapProxy] (see that class for why).
 */
enum class BaseMap(
    val mapStyle: MapStyle,
    val styleId: String,
    @StringRes val title: Int,
    @StringRes val description: Int,
    val offlineAllowed: Boolean,
    /** Shown in the offline screen; explains limits or why offline is unavailable. */
    @StringRes val offlineNote: Int,
    val sources: List<TileSourceSpec>,
    val attributions: List<Attribution>,
    /** Highest zoom worth downloading (beyond it MapLibre over-zooms the last level). */
    val maxUsefulZoom: Int,
) {
    TOPO(
        mapStyle = MapStyle.TOPO,
        styleId = "topo",
        title = R.string.map_base_topo,
        description = R.string.map_base_topo_desc,
        offlineAllowed = true,
        offlineNote = R.string.map_base_topo_offline,
        sources = listOf(
            TileSourceSpec("openmaptiles", TileProvider.OPENFREEMAP, TileSourceType.VECTOR, 512, 0, 14),
            TileSourceSpec("ne2_shaded", TileProvider.OPENFREEMAP, TileSourceType.RASTER, 256, 0, 6),
            TileSourceSpec(StyleComposer.DEM_SOURCE_ID, TileProvider.AWS_TERRAIN, TileSourceType.RASTER_DEM, 256, 0, StyleComposer.DEM_MAX_ZOOM),
        ),
        attributions = listOf(OFM, OMT, OSM, TERRAIN),
        maxUsefulZoom = 16,
    ),
    STANDARD(
        mapStyle = MapStyle.OSM_STANDARD,
        styleId = "standard",
        title = R.string.map_base_standard,
        description = R.string.map_base_standard_desc,
        offlineAllowed = true,
        offlineNote = R.string.map_base_standard_offline,
        sources = listOf(
            TileSourceSpec("openmaptiles", TileProvider.OPENFREEMAP, TileSourceType.VECTOR, 512, 0, 14),
            TileSourceSpec("ne2_shaded", TileProvider.OPENFREEMAP, TileSourceType.RASTER, 256, 0, 6),
        ),
        attributions = listOf(OFM, OMT, OSM),
        maxUsefulZoom = 16,
    ),
    SATELLITE(
        mapStyle = MapStyle.SATELLITE,
        styleId = "satellite",
        title = R.string.map_base_aerial,
        description = R.string.map_base_aerial_desc,
        offlineAllowed = true,
        offlineNote = R.string.map_base_aerial_offline,
        sources = listOf(
            TileSourceSpec(StyleComposer.CZ_SOURCE_ID, TileProvider.CUZK, TileSourceType.RASTER, 256, 7, 20, StyleComposer.CZ_COVERAGE),
            TileSourceSpec(StyleComposer.SK_SOURCE_ID, TileProvider.GKU_SK, TileSourceType.RASTER, 256, 7, 19, StyleComposer.SK_COVERAGE),
        ),
        attributions = listOf(CUZK_ATTR, GKU_ATTR),
        maxUsefulZoom = 18,
    ),
    ;

    val styleUrl: String get() = MapProxy.styleUrl(styleId)

    /** Style variant with the optional national LIDAR overlay included for offline downloads. */
    fun styleUrl(lidar: Boolean): String = MapProxy.styleUrl(styleId, lidar)

    /** Style variant with the selected optional layers; offline styles omit online-only providers. */
    fun styleUrl(layers: MapLayerSelection, offline: Boolean = false): String =
        MapProxy.styleUrl(styleId, layers, offline)

    companion object {
        fun forStyle(style: MapStyle): BaseMap = entries.first { it.mapStyle == style }
        fun byStyleId(id: String): BaseMap? = entries.firstOrNull { it.styleId == id }
    }
}

private val OFM = Attribution("OpenFreeMap", "https://openfreemap.org")
private val OMT = Attribution("© OpenMapTiles", "https://www.openmaptiles.org/")
private val OSM = Attribution("© OpenStreetMap contributors", "https://www.openstreetmap.org/copyright")
private val TERRAIN = Attribution(
    "Relief: Mapzen Terrain Tiles (EU-DEM © Copernicus, SRTM © USGS)",
    "https://github.com/tilezen/joerd/blob/master/docs/attribution.md",
)
private val CUZK_ATTR = Attribution("Ortofoto © ČÚZK – on-line (CC BY 4.0)", "https://www.cuzk.gov.cz/Predpisy/Podminky-poskytovani-prostor-dat-a-sitovych-sluzeb.aspx")
private val GKU_ATTR = Attribution("Ortofotomozaika © GKÚ Bratislava, ÚGKK SR (CC BY 4.0)", "https://www.skgeodesy.sk/geoportal-en/zbgis/orthophotomosaic")

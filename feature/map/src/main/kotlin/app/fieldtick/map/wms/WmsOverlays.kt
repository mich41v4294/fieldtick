package app.fieldtick.map.wms

import app.fieldtick.geo.WebMercator
import java.util.Locale

/** Where a [WmsOverlayGroup]'s raster layers go in the style's layer stack. */
enum class WmsPlacement {
    /** Below the terrain hillshade and LiDAR layers (so relief still shades the colours) and below FieldTick's own content. */
    BELOW_RELIEF,

    /** Above the base map, the historic imagery and the relief rasters, below FieldTick's own content (thin lines stay readable over photos). */
    ABOVE_BASE,
}

/**
 * One switch of the Layers sheet that turns on one or more Czech WMS overlays (CZ only, online only, never part of offline packs).
 * [prefKey] is the persisted switch (it keeps the name the protected-areas switch was stored under).
 */
enum class WmsOverlayGroup(
    val id: String,
    val placement: WmsPlacement,
    /** MapLibre attribution HTML (the layer's credit inside the map's own attribution control). */
    val attributionHtml: String,
    val attributionUrl: String,
) {
    /** AOPK ČR protected areas and Natura 2000, CC BY 4.0. */
    PROTECTED_AREAS(
        id = "protected",
        placement = WmsPlacement.BELOW_RELIEF,
        attributionHtml = "<a href=\"https://data.nature.cz/\">© AOPK ČR</a> (CC BY 4.0)",
        attributionUrl = "https://data.nature.cz/",
    ),

    /** ČÚZK cadastral map (parcel boundaries and numbers), ČÚZK open data. */
    CADASTRE(
        id = "cadastre",
        placement = WmsPlacement.ABOVE_BASE,
        attributionHtml = "<a href=\"https://www.cuzk.gov.cz/\">© ČÚZK</a>",
        attributionUrl = "https://www.cuzk.gov.cz/",
    ),

    /** ČÚZK ZABAGED contour lines, ČÚZK open data. */
    CONTOURS(
        id = "contours",
        placement = WmsPlacement.ABOVE_BASE,
        attributionHtml = "<a href=\"https://www.cuzk.gov.cz/\">© ČÚZK</a>",
        attributionUrl = "https://www.cuzk.gov.cz/",
    ),
    ;

    val sources: List<WmsOverlaySource> get() = WmsOverlaySource.entries.filter { it.group == this }

    /** Zoom window shared by the group's sources (the tiles are requested only inside it). */
    val minZoom: Int get() = sources.minOf { it.minZoom }
    val maxZoom: Int get() = sources.maxOf { it.maxZoom }
}

/**
 * The Czech WMS overlays, data-driven: one entry per WMS service/layer set, one proxy route (`wms/<id>/{z}/{x}/{y}.png`).
 * All are WMS 1.3.0 services that answer EPSG:3857 GetMap as transparent PNG. Tiles are requested only while the group's
 * layer is on, and only inside the Czech box ([app.fieldtick.map.StyleComposer.CZ_COVERAGE]).
 *
 * - AOPK ČR (gis.nature.cz), CC BY 4.0, credit "© AOPK ČR" (checked 2027-01-01; the capabilities list only EPSG:4326/5514 but
 *   Web Mercator is served too).
 * - ČÚZK (services.cuzk.cz cadastre, ags.cuzk.gov.cz ZABAGED contours): ČÚZK open data since 1. 7. 2023 ("Zásady užívání dat
 *   a služeb ZÚ" §1.2, §7.3), network services free of charge, credit "© ČÚZK".
 */
enum class WmsOverlaySource(
    val id: String,
    val group: WmsOverlayGroup,
    /** WMS endpoint without a query string. */
    val endpoint: String,
    /** WMS layer ids, comma-separated. */
    val layers: String,
    val opacity: Float,
    /** Request-pruning zoom window (MapLibre over-zooms the last level above [maxZoom]). */
    val minZoom: Int,
    val maxZoom: Int,
    /** WMS STYLES value: empty (server default per layer), or one style name per layer. */
    val styles: String = "",
    /**
     * The service draws nothing at scales smaller than 1:[maxScaleDenominator] (ArcGIS layer limit, standard 0.28 mm pixel).
     * Below that scale the tile is requested with more pixels (512 or 1024 instead of 256, for the same area) so the service
     * draws it at a scale it accepts; MapLibre shows it in the normal tile slot. Null = always 256 px.
     */
    val maxScaleDenominator: Double? = null,
) {
    /** Natura2000 (drawn first, so the specially protected areas sit above it): 1 = Sites of Community Importance (EVL), 2 = Special Protection Areas (bird areas, PO). */
    NATURA_2000(
        id = "natura",
        group = WmsOverlayGroup.PROTECTED_AREAS,
        endpoint = "https://gis.nature.cz/arcgis/services/UzemniOchrana/Natura2000/MapServer/WMSServer",
        layers = "1,2",
        opacity = 0.45f,
        minZoom = 7,
        maxZoom = 17,
    ),

    /** ChranUzemi: 1 = large-scale protected areas (national parks, CHKO), 7 = small-scale protected areas (polygons). */
    SPECIALLY_PROTECTED(
        id = "zchu",
        group = WmsOverlayGroup.PROTECTED_AREAS,
        endpoint = "https://gis.nature.cz/arcgis/services/UzemniOchrana/ChranUzemi/MapServer/WMSServer",
        layers = "1,7",
        opacity = 0.65f,
        minZoom = 7,
        maxZoom = 17,
    ),

    /** Cadastral map (KN): parcel boundaries and parcel numbers. The service draws nothing below about 1:5000. */
    CADASTRAL_PARCELS(
        id = "kn",
        group = WmsOverlayGroup.CADASTRE,
        endpoint = "https://services.cuzk.cz/wms/local-km-wms.asp",
        layers = "hranice_parcel,parcelni_cisla",
        opacity = 1f,
        minZoom = 16,
        maxZoom = 20,
    ),

    /** ZABAGED contour lines (layer 0, "Vrstevnice"). */
    CONTOUR_LINES(
        id = "vrstevnice",
        group = WmsOverlayGroup.CONTOURS,
        endpoint = "https://ags.cuzk.gov.cz/arcgis/services/ZABAGED_VRSTEVNICE/MapServer/WMSServer",
        layers = "0",
        opacity = 1f,
        minZoom = 14,
        maxZoom = 18,
        styles = "default",
        maxScaleDenominator = 9449.0,
    ),
    ;

    val sourceId: String get() = "fieldtick-wms-$id"
    val layerId: String get() = "$sourceId-layer"
    val virtualPath: String get() = "wms/$id"

    /** Pixels per side of the GetMap image for zoom [z]: 256, or more where [maxScaleDenominator] needs it (at most [MAX_TILE_PX]). */
    fun requestPx(z: Int): Int {
        val limit = maxScaleDenominator ?: return TILE_PX
        val tileMeters = WebMercator.CIRCUMFERENCE_M / (1L shl z)
        var px = TILE_PX
        while (px < MAX_TILE_PX && tileMeters / px / STANDARD_PIXEL_M > limit) px *= 2
        return px
    }

    /** WMS 1.3.0 GetMap for slippy tile z/x/y in EPSG:3857 (transparent PNG; axis order x,y for a projected CRS). */
    fun tileUrl(z: Int, x: Int, y: Int): String {
        val b = WebMercator.tileBounds(z, x, y)
        val (minX, minY) = WebMercator.toMeters(b.south, b.west)
        val (maxX, maxY) = WebMercator.toMeters(b.north, b.east)
        val bbox = listOf(minX, minY, maxX, maxY).joinToString(",") { String.format(Locale.ROOT, "%.3f", it) }
        return "$endpoint?SERVICE=WMS&VERSION=1.3.0&REQUEST=GetMap&LAYERS=$layers&STYLES=$styles&CRS=EPSG:3857" +
            "&BBOX=$bbox&WIDTH=${requestPx(z)}&HEIGHT=${requestPx(z)}&FORMAT=image/png&TRANSPARENT=TRUE"
    }

    fun inZoomRange(z: Int): Boolean = z in minZoom..maxZoom

    companion object {
        const val TILE_PX = 256
        const val MAX_TILE_PX = 1024

        /** OGC standard rendering pixel (0.28 mm), the basis of a WMS scale denominator. */
        private const val STANDARD_PIXEL_M = 0.00028

        fun byId(id: String?): WmsOverlaySource? = entries.firstOrNull { it.id == id }
    }
}

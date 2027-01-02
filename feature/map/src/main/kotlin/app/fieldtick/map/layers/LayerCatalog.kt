package app.fieldtick.map.layers

import app.fieldtick.geo.GeoBounds
import app.fieldtick.map.CountryBorders
import app.fieldtick.map.HistoricImagery
import app.fieldtick.map.LIDAR_MIN_ZOOM
import app.fieldtick.map.LidarSources
import app.fieldtick.map.wms.WmsOverlayGroup

/** The purpose groups of the layers sheet ("Advanced: all layers"), in sheet order. */
enum class LayerPurpose(val id: String) {
    BACKGROUND("background"),
    TERRAIN("terrain"),
    GEOLOGY_RADIATION("geology"),
    NATURE_LAND("nature"),
    COMMUNITY("community"),
    MY_DATA("mydata"),
    ;

    companion object {
        /** The overlay groups (everything except the exclusive background). */
        val overlayGroups: List<LayerPurpose> = entries.filter { it != BACKGROUND }
    }
}

/** Exclusive background, a raster that draws over the background, or a vector/data layer. */
enum class LayerKind { BACKGROUND, RASTER_OVERLAY, DATA_LAYER }

/** Draw-order band, bottom to top. Overlays always sit above the background, including the historic one. */
enum class DrawBand { BACKGROUND, HISTORIC, UNDER_RELIEF, RELIEF, LIDAR, ABOVE_RELIEF, COMMUNITY, DATA }

/** Where a layer has something to show. */
sealed interface LayerCoverage {
    data object World : LayerCoverage

    /** Only inside the border polygons of these countries (ids of [CountryBorders]: `cz`, `sk`, `de`). */
    data class Countries(val ids: List<String>) : LayerCoverage

    /** The LiDAR providers: covered wherever at least one national provider has data. */
    data object Lidar : LayerCoverage
}

/**
 * The first zoom level a layer has data for; zooming out below [min] shows nothing (zooming in over-zooms the last level, which is
 * fine). The MapLibre zoom is fractional, so a raster tile layer already draws from [min] minus [tolerance] (see [admits]).
 * Data layers that gate their own loading on `zoom < MIN_ZOOM` (Safecast, BfS) use [strict], with no tolerance.
 */
data class ZoomWindow(val min: Int, val tolerance: Double = HistoricImagery.ZOOM_TOLERANCE) {
    /** Whether the layer draws at the (fractional) camera [zoom]. */
    fun admits(zoom: Double): Boolean = zoom >= min - tolerance

    companion object {
        val ANY = ZoomWindow(0)

        /** A window for a layer whose repository loads nothing below [min], not even at a fractional zoom just under it. */
        fun strict(min: Int) = ZoomWindow(min, tolerance = 0.0)
    }
}

/** Every layer the map sheet knows. [id] is the stable id (it is also the quick-chip pin id and is stored in styles). */
enum class LayerId(val id: String) {
    BG_TOPO("bg_topo"),
    BG_STANDARD("bg_standard"),
    BG_SATELLITE("bg_satellite"),
    BG_TOURIST("bg_tourist"),
    BG_HISTORIC("bg_historic"),

    RELIEF("relief"),
    LIDAR("lidar"),
    TERRAIN_3D("terrain3d"),

    GEOLOGY("geology"),

    PROTECTED("protected"),
    CADASTRE("cadastre"),
    CONTOURS("contours"),

    ZHAVA("zhava"),
    SAFECAST("safecast"),
    BFS("bfs"),

    TRACK("track"),
    FINDS("finds"),
    SURVEY_HEAT("survey_heat"),
    HISTORY_HEAT("history_heat"),
    COVERAGE("coverage"),
    GROUP("group"),
    IMPORTED("imported"),
    ;

    companion object {
        fun fromId(id: String): LayerId? = entries.firstOrNull { it.id == id }

        /** The layer of a community source id (`zhava`, `safecast`, `bfs`), or null for a source the catalogue does not know. */
        fun ofCommunitySource(sourceId: String): LayerId? = fromId(sourceId)?.takeIf { it in LayerCatalog.communityLayers }
    }
}

/** One registry entry. Icons and strings are resolved by `:app` from [id] (this module has no UI resources). */
data class LayerDef(
    val id: LayerId,
    val purpose: LayerPurpose,
    val kind: LayerKind,
    val coverage: LayerCoverage,
    val zoom: ZoomWindow,
    val band: DrawBand,
    /** Layers that only exist for part of the world are not listed (and not counted) while the view is outside that coverage. */
    val hideOutsideCoverage: Boolean = false,
    /** Has its own opacity control. */
    val hasOpacity: Boolean = false,
    /** A style (preset) switches this layer; own-data switches that belong to an outing or to imports are left alone. */
    val styled: Boolean = true,
    /** Can be pinned as a quick chip on the map. */
    val pinnable: Boolean = false,
)

/** The single registry of map layers. */
object LayerCatalog {
    private val CZ = LayerCoverage.Countries(listOf("cz"))
    private val CZ_SK = LayerCoverage.Countries(listOf("cz", "sk"))
    private val DE = LayerCoverage.Countries(listOf("de"))

    /**
     * First zoom of the two viewport-loaded community sources. `:feature:map` cannot see the source modules, so these mirror
     * `SafecastRepository.MIN_ZOOM` and `BfsRepository.MIN_ZOOM`; `LayerCatalogZoomSyncTest` (in `:app`) fails when they drift.
     */
    const val SAFECAST_MIN_ZOOM = 11
    const val BFS_MIN_ZOOM = 7

    /** Zoom from which the historic epochs have tiles (lowest of the catalogue). */
    private val historicMinZoom: Int get() = HistoricImagery.EPOCHS.minOfOrNull { it.source.minZoom } ?: 8

    val all: List<LayerDef> = listOf(
        bg(LayerId.BG_TOPO),
        bg(LayerId.BG_STANDARD),
        bg(LayerId.BG_SATELLITE),
        bg(LayerId.BG_TOURIST, ZoomWindow(0)),
        LayerDef(LayerId.BG_HISTORIC, LayerPurpose.BACKGROUND, LayerKind.BACKGROUND, CZ, ZoomWindow(historicMinZoom), DrawBand.HISTORIC, hideOutsideCoverage = true, hasOpacity = true),

        LayerDef(LayerId.RELIEF, LayerPurpose.TERRAIN, LayerKind.RASTER_OVERLAY, LayerCoverage.World, ZoomWindow(0), DrawBand.RELIEF),
        LayerDef(LayerId.LIDAR, LayerPurpose.TERRAIN, LayerKind.RASTER_OVERLAY, LayerCoverage.Lidar, ZoomWindow(LIDAR_MIN_ZOOM), DrawBand.LIDAR, hasOpacity = true),
        LayerDef(LayerId.TERRAIN_3D, LayerPurpose.TERRAIN, LayerKind.DATA_LAYER, LayerCoverage.World, ZoomWindow.ANY, DrawBand.RELIEF),

        LayerDef(LayerId.GEOLOGY, LayerPurpose.GEOLOGY_RADIATION, LayerKind.RASTER_OVERLAY, LayerCoverage.World, ZoomWindow(0), DrawBand.UNDER_RELIEF, hasOpacity = true),

        wms(LayerId.PROTECTED, WmsOverlayGroup.PROTECTED_AREAS, DrawBand.UNDER_RELIEF),
        wms(LayerId.CADASTRE, WmsOverlayGroup.CADASTRE, DrawBand.ABOVE_RELIEF),
        wms(LayerId.CONTOURS, WmsOverlayGroup.CONTOURS, DrawBand.ABOVE_RELIEF),

        LayerDef(LayerId.ZHAVA, LayerPurpose.COMMUNITY, LayerKind.DATA_LAYER, CZ_SK, ZoomWindow.ANY, DrawBand.COMMUNITY, hideOutsideCoverage = true),
        LayerDef(LayerId.SAFECAST, LayerPurpose.COMMUNITY, LayerKind.DATA_LAYER, LayerCoverage.World, ZoomWindow.strict(SAFECAST_MIN_ZOOM), DrawBand.COMMUNITY),
        // Germany only, but not hidden abroad: it is the one source a user may want to know about ("not in view").
        LayerDef(LayerId.BFS, LayerPurpose.COMMUNITY, LayerKind.DATA_LAYER, DE, ZoomWindow.strict(BFS_MIN_ZOOM), DrawBand.COMMUNITY),

        data(LayerId.TRACK, pinnable = true),
        data(LayerId.FINDS, pinnable = true),
        data(LayerId.SURVEY_HEAT, pinnable = true),
        data(LayerId.HISTORY_HEAT, pinnable = true),
        data(LayerId.COVERAGE, pinnable = true, styled = false),
        data(LayerId.GROUP, pinnable = true, styled = false),
        data(LayerId.IMPORTED, pinnable = true, styled = false),
    )

    private val byId: Map<LayerId, LayerDef> = all.associateBy { it.id }

    operator fun get(id: LayerId): LayerDef = byId.getValue(id)

    val backgrounds: List<LayerDef> = all.filter { it.kind == LayerKind.BACKGROUND }
    val overlays: List<LayerDef> = all.filter { it.kind != LayerKind.BACKGROUND }
    val communityLayers: Set<LayerId> = setOf(LayerId.ZHAVA, LayerId.SAFECAST, LayerId.BFS)

    /** The layers a style sets on or off. */
    val styled: List<LayerDef> = overlays.filter { it.styled }

    private fun bg(id: LayerId, zoom: ZoomWindow = ZoomWindow(0)) =
        LayerDef(id, LayerPurpose.BACKGROUND, LayerKind.BACKGROUND, LayerCoverage.World, zoom, DrawBand.BACKGROUND)

    private fun wms(id: LayerId, group: WmsOverlayGroup, band: DrawBand) =
        LayerDef(id, LayerPurpose.NATURE_LAND, LayerKind.RASTER_OVERLAY, CZ, ZoomWindow(group.minZoom), band, hideOutsideCoverage = true)

    private fun data(id: LayerId, pinnable: Boolean = false, styled: Boolean = true) =
        LayerDef(id, LayerPurpose.MY_DATA, LayerKind.DATA_LAYER, LayerCoverage.World, ZoomWindow.ANY, DrawBand.DATA, pinnable = pinnable, styled = styled)

    /** Whether [def] has something to show in [bounds]; a null or invalid view (before the first camera report) counts as covered. */
    fun covers(def: LayerDef, bounds: GeoBounds?): Boolean {
        if (bounds == null || !bounds.isValid) return true
        return when (val c = def.coverage) {
            LayerCoverage.World -> true
            LayerCoverage.Lidar -> LidarSources.forBounds(bounds).isNotEmpty()
            is LayerCoverage.Countries -> c.ids.any { country -> CountryBorders.rings(country)?.let { CountryBorders.intersects(it, bounds) } ?: true }
        }
    }
}

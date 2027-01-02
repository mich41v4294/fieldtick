package app.fieldtick.ui.map.layers

import app.fieldtick.map.GeoBounds
import app.fieldtick.map.LidarProvider
import app.fieldtick.map.LidarSources
import app.fieldtick.map.layers.LayerCatalog
import app.fieldtick.map.layers.LayerId
import app.fieldtick.map.layers.LayerKind
import app.fieldtick.map.layers.LayerReport
import app.fieldtick.map.layers.LayerSelection
import app.fieldtick.map.layers.StylePlan
import app.fieldtick.model.MapStyle
import app.fieldtick.prefs.UiPrefs
import app.fieldtick.ui.map.MapLayers

/**
 * Pure rules of the Map tab's layer controls (one layers sheet with a Styles screen and an Advanced screen, quick chips, the
 * on-map legend). Nothing here touches Compose, so every rule is covered by plain JVM tests. What each layer is, where it has data and
 * whether it shows in the current view lives in `app.fieldtick.map.layers` (`LayerCatalog`, `LayerStatusEngine`); this file binds it
 * to the stored switches. Design: docs/design/MAP_LAYERS_UX.md.
 */

/** The two screens of the layers sheet: the map styles (home) and all layers by purpose. */
enum class LayersScreen { STYLES, ADVANCED }

/** Open/closed sheet and its screen. Tapping the layers button while the sheet is open closes it. */
data class LayersSheetState(val open: Boolean = false, val screen: LayersScreen = LayersScreen.STYLES) {
    fun press(): LayersSheetState = if (open) copy(open = false) else LayersSheetState(open = true, screen = LayersScreen.STYLES)

    fun show(screen: LayersScreen) = LayersSheetState(open = true, screen = screen)
    fun close() = copy(open = false)
}

/** Quick chips: which layers are pinned (at most [MAX_PINNED]) and which of them show right now. Ids are the catalogue ids. */
object QuickChips {
    const val MAX_PINNED = 4
    val DEFAULT: List<LayerId> = listOf(LayerId.FINDS, LayerId.TRACK, LayerId.SURVEY_HEAT, LayerId.COVERAGE)

    /** A stored list (comma-separated ids). Unknown ids and repeats are dropped; more than [MAX_PINNED] keeps the newest. */
    fun parse(stored: String?): List<LayerId> {
        if (stored == null) return DEFAULT
        return stored.split(',').mapNotNull { LayerId.fromId(it.trim()) }.filter { LayerCatalog[it].pinnable }.distinct().takeLast(MAX_PINNED)
    }

    fun serialize(pinned: List<LayerId>): String = pinned.joinToString(",") { it.id }

    /** What a pin did: the new list and, when a fifth pin pushed the oldest out, which layer that was. */
    data class Pinned(val list: List<LayerId>, val replaced: LayerId? = null)

    fun pin(pinned: List<LayerId>, layer: LayerId): Pinned {
        if (layer in pinned) return Pinned(pinned)
        val replaced = if (pinned.size >= MAX_PINNED) pinned.first() else null
        val next = (if (replaced != null) pinned.drop(1) else pinned) + layer
        return Pinned(next, replaced)
    }

    fun unpin(pinned: List<LayerId>, layer: LayerId): List<LayerId> = pinned - layer

    /**
     * The chips to draw, in pin order: only layers that have something to show (a fresh install with nothing recorded gets no
     * row at all instead of four switches that change nothing). A chip never shows when the row is switched off.
     */
    fun visible(pinned: List<LayerId>, hasContent: Set<LayerId>, enabled: Boolean = true): List<LayerId> =
        if (!enabled) emptyList() else pinned.filter { it in hasContent }
}

/** What the layers say right now: the evaluated [report] (status engine) and which own-data layers have content. */
data class LayerSnapshot(
    val report: LayerReport,
    val hasContent: Set<LayerId> = emptySet(),
) {
    /** The layers that are on (and not hidden by coverage); the badge, the sheet header, the chips and the legend all read this. */
    val on: Set<LayerId> get() = report.onLayers.map { it.def.id }.toSet()

    /** The number in the layers button's badge. */
    val activeCount: Int get() = report.onCount
}

/** What the on-map legend can explain. */
enum class LegendKind { FINDS, HEAT, COVERAGE, COMMUNITY }

object LegendRules {
    /**
     * Blocks of the legend, in sheet order. A block appears only while its layer is on and has something to explain: finds need
     * finds on the map, the heat ramp needs history heat or a survey heat grid of an existing track.
     */
    fun kinds(s: LayerSnapshot): List<LegendKind> = buildList {
        val on = s.on
        if (LayerId.FINDS in on && LayerId.FINDS in s.hasContent) add(LegendKind.FINDS)
        val liveHeat = LayerId.SURVEY_HEAT in on && LayerId.SURVEY_HEAT in s.hasContent
        if (LayerId.HISTORY_HEAT in on || liveHeat) add(LegendKind.HEAT)
        if (LayerId.COVERAGE in on) add(LegendKind.COVERAGE)
        if (on.any { it in LayerCatalog.communityLayers }) add(LegendKind.COMMUNITY)
    }

    /** The pill shows when there is something to explain and no card, callout or sheet is using the bottom of the screen. */
    fun pillVisible(kinds: List<LegendKind>, bottomBusy: Boolean): Boolean = kinds.isNotEmpty() && !bottomBusy
}

/** The base map tiles. Satellite is ONE tile: the national orthophoto where there is one, Sentinel-2 elsewhere. Historic stacks over the style. */
enum class BaseMapTile(val style: MapStyle?, val layer: LayerId) {
    TOPO(MapStyle.TOPO, LayerId.BG_TOPO),
    STANDARD(MapStyle.OSM_STANDARD, LayerId.BG_STANDARD),
    SATELLITE(MapStyle.SATELLITE, LayerId.BG_SATELLITE),
    TOURIST(null, LayerId.BG_TOURIST),
    HISTORIC(null, LayerId.BG_HISTORIC),
    ;

    companion object {
        fun forStyle(style: MapStyle): BaseMapTile = when (style) {
            MapStyle.TOPO -> TOPO
            MapStyle.OSM_STANDARD -> STANDARD
            MapStyle.SATELLITE -> SATELLITE
        }

        fun forLayer(layer: LayerId): BaseMapTile = entries.first { it.layer == layer }
    }
}

/**
 * The background choice: `MapStyle` (the Settings value) plus the tourist raster and the historic imagery. The tiles and the Settings
 * row write the same pref. Tourist and historic are exclusive with each other and with the plain styles.
 */
data class BaseMapChoice(val style: MapStyle, val tourist: Boolean, val historic: Boolean = false) {
    val tile: BaseMapTile get() = when {
        historic -> BaseMapTile.HISTORIC
        tourist -> BaseMapTile.TOURIST
        else -> BaseMapTile.forStyle(style)
    }

    val layer: LayerId get() = tile.layer

    /** The satellite raster stack (Sentinel-2 under the national orthophotos) belongs to the Satellite style, never to the tourist or historic background. */
    val satelliteOverlay: Boolean get() = style == MapStyle.SATELLITE && !tourist && !historic

    /** Tapping a tile. Tourist and historic keep the style underneath so leaving them restores what the user had. */
    fun pick(tile: BaseMapTile): BaseMapChoice = when (tile) {
        BaseMapTile.TOURIST -> copy(tourist = true, historic = false)
        BaseMapTile.HISTORIC -> copy(tourist = false, historic = true)
        else -> BaseMapChoice(tile.style!!, tourist = false, historic = false)
    }

    fun pick(layer: LayerId): BaseMapChoice = pick(BaseMapTile.forLayer(layer))

    companion object {
        /**
         * Old saved state: the satellite overlay used to be a separate switch over any style. The one tile now means "satellite", so a
         * restored "overlay on over Topo" becomes the Satellite style (once; Settings keeps the user's own value afterwards).
         */
        fun migrate(style: MapStyle, legacy: MapLayers?): BaseMapChoice {
            val tourist = legacy?.tourist == true
            val satellite = legacy?.satellite == true && !tourist
            return BaseMapChoice(if (satellite) MapStyle.SATELLITE else style, tourist)
        }
    }
}

/** The current state of every layer, gathered from the stores that hold it (prefs, settings, controllers). */
internal class LayerInputs(
    val choice: BaseMapChoice,
    val layers: MapLayers,
    val prefs: MapLayerPrefs,
    val terrain3d: Boolean,
    val historyHeat: Boolean,
    val coverage: Boolean,
    val group: Boolean,
    val imported: Boolean,
    val communityOn: Set<LayerId>,
) {
    val on: Set<LayerId> = buildSet {
        if (layers.terrain) add(LayerId.RELIEF)
        if (layers.lidar) add(LayerId.LIDAR)
        if (terrain3d) add(LayerId.TERRAIN_3D)
        if (prefs.geology) add(LayerId.GEOLOGY)
        if (prefs.protectedAreas) add(LayerId.PROTECTED)
        if (prefs.cadastre) add(LayerId.CADASTRE)
        if (prefs.contours) add(LayerId.CONTOURS)
        addAll(communityOn)
        if (layers.track) add(LayerId.TRACK)
        if (layers.finds) add(LayerId.FINDS)
        if (layers.heat) add(LayerId.SURVEY_HEAT)
        if (historyHeat) add(LayerId.HISTORY_HEAT)
        if (coverage) add(LayerId.COVERAGE)
        if (group) add(LayerId.GROUP)
        if (imported) add(LayerId.IMPORTED)
    }

    val selection = LayerSelection(choice.layer, on)

    fun opacity(id: LayerId): Float = when (id) {
        LayerId.LIDAR -> prefs.lidarOpacity
        LayerId.GEOLOGY -> prefs.geologyOpacity
        LayerId.BG_HISTORIC -> prefs.historicOpacity
        else -> 1f
    }
}

/** A style applied to the prefs-backed layers in one `UiPrefs` update; the rest of the plan is carried out by the caller (see MapRoute). */
internal fun MapLayerPrefs.applyStyle(plan: StylePlan, styleId: String): MapLayerPrefs {
    fun on(id: LayerId) = plan.layers[id] ?: false
    return copy(
        historic = plan.background == LayerId.BG_HISTORIC,
        tourist = plan.background == LayerId.BG_TOURIST,
        track = on(LayerId.TRACK), finds = on(LayerId.FINDS), heat = on(LayerId.SURVEY_HEAT),
        terrain = on(LayerId.RELIEF), lidar = on(LayerId.LIDAR), geology = on(LayerId.GEOLOGY),
        protectedAreas = on(LayerId.PROTECTED), cadastre = on(LayerId.CADASTRE), contours = on(LayerId.CONTOURS),
        activeStyle = styleId,
    )
}

/** Everything the layers sheet persists, as the pure model (read from / written to [UiPrefs]). */
data class MapLayerPrefs(
    val track: Boolean = true,
    val heat: Boolean = true,
    val finds: Boolean = true,
    val custom: Boolean = true,
    val lidar: Boolean = false,
    val terrain: Boolean = false,
    val tourist: Boolean = false,
    val lidarOpacity: Float = LIDAR_DEFAULT,
    val geology: Boolean = false,
    val geologyOpacity: Float = GEOLOGY_DEFAULT,
    val protectedAreas: Boolean = false,
    val cadastre: Boolean = false,
    val contours: Boolean = false,
    val quickChips: Boolean = true,
    val pinned: List<LayerId> = QuickChips.DEFAULT,
    /** The style (preset) applied last, "" = none; and the user's own styles (encoded, see `LayerStyles`). */
    val activeStyle: String = "",
    val userStyles: String = "",
    val sections: Map<String, Boolean> = emptyMap(),
    val legendOpen: Boolean = false,
    val historic: Boolean = false,
    val historicEpoch: String = "",
    val historicOpacity: Float = HISTORIC_DEFAULT,
    val historicRoads: Boolean = true,
) {
    /**
     * One exclusive background: an old save could hold both the historic and the tourist flag; the historic one wins (it is the one
     * the sheet showed as chosen) and tourist is cleared.
     */
    fun migrateBackground(): MapLayerPrefs = if (historic && tourist) copy(tourist = false) else this

    /** Merge into the sheet's [MapLayers] (the satellite switch is derived from the base map, not stored). */
    fun toLayers(satellite: Boolean) = MapLayers(
        track = track, heat = heat, finds = finds, lidar = lidar, satellite = satellite, terrain = terrain, tourist = tourist, custom = custom,
    )

    fun withLayers(l: MapLayers) = copy(track = l.track, heat = l.heat, finds = l.finds, custom = l.custom, lidar = l.lidar, terrain = l.terrain, tourist = l.tourist)

    /** Whether [section] is open: the user's choice if there is one, else open while something in it is on. */
    fun sectionOpen(section: String, defaultOpen: Boolean): Boolean = sections[section] ?: defaultOpen

    companion object {
        const val LIDAR_DEFAULT = 0.65f
        const val LIDAR_MIN = 0.2f
        const val GEOLOGY_DEFAULT = 0.6f
        const val HISTORIC_DEFAULT = 0.85f

        fun parseSections(stored: String): Map<String, Boolean> = stored.split(',').mapNotNull {
            val (id, v) = it.split(':').takeIf { p -> p.size == 2 } ?: return@mapNotNull null
            id to (v == "1")
        }.toMap()

        fun serializeSections(m: Map<String, Boolean>): String = m.entries.joinToString(",") { "${it.key}:${if (it.value) 1 else 0}" }
    }
}

fun UiPrefs.mapLayerPrefs() = MapLayerPrefs(
    track = mapShowTrack, heat = mapShowHeat, finds = mapShowFinds, custom = mapShowCustom,
    lidar = mapShowLidar, terrain = mapShowTerrain, tourist = mapShowTourist,
    lidarOpacity = mapLidarOpacity.coerceIn(MapLayerPrefs.LIDAR_MIN, 1f),
    geology = mapShowGeology, geologyOpacity = mapGeologyOpacity.coerceIn(MapLayerPrefs.LIDAR_MIN, 1f),
    protectedAreas = mapShowProtectedAreas, cadastre = mapShowCadastre, contours = mapShowContours,
    quickChips = mapQuickChips, pinned = QuickChips.parse(mapPinnedLayers), activeStyle = mapActiveStyle, userStyles = mapUserStyles,
    sections = MapLayerPrefs.parseSections(mapSections), legendOpen = mapLegendOpen,
    historic = mapShowHistoric, historicEpoch = mapHistoricEpoch,
    historicOpacity = mapHistoricOpacity.coerceIn(MapLayerPrefs.LIDAR_MIN, 1f), historicRoads = mapHistoricRoads,
)

fun UiPrefs.withMapLayerPrefs(p: MapLayerPrefs) = copy(
    mapShowTrack = p.track, mapShowHeat = p.heat, mapShowFinds = p.finds, mapShowCustom = p.custom,
    mapShowLidar = p.lidar, mapShowTerrain = p.terrain, mapShowTourist = p.tourist,
    mapLidarOpacity = p.lidarOpacity.coerceIn(MapLayerPrefs.LIDAR_MIN, 1f),
    mapShowGeology = p.geology, mapGeologyOpacity = p.geologyOpacity.coerceIn(MapLayerPrefs.LIDAR_MIN, 1f),
    mapShowProtectedAreas = p.protectedAreas, mapShowCadastre = p.cadastre, mapShowContours = p.contours,
    mapQuickChips = p.quickChips, mapPinnedLayers = QuickChips.serialize(p.pinned), mapActiveStyle = p.activeStyle, mapUserStyles = p.userStyles,
    mapSections = MapLayerPrefs.serializeSections(p.sections), mapLegendOpen = p.legendOpen,
    mapShowHistoric = p.historic, mapHistoricEpoch = p.historicEpoch,
    mapHistoricOpacity = p.historicOpacity.coerceIn(MapLayerPrefs.LIDAR_MIN, 1f), mapHistoricRoads = p.historicRoads,
)

/**
 * The LiDAR source the map shows for the visible area: the first provider whose coverage and national border contain the view
 * (the same order the layer itself draws in), or null outside every provider. Used for the "Using ČÚZK DMR 5G" line.
 */
fun lidarProviderFor(bounds: GeoBounds?): LidarProvider? {
    val candidates = LidarSources.forBounds(bounds)
    if (bounds == null || !bounds.isValid) return candidates.firstOrNull()
    return candidates.firstOrNull { it.insideBorders(bounds) } ?: candidates.firstOrNull()
}

/** Proper names of the LiDAR products (not translated). */
fun LidarProvider.productName(): String = when (this) {
    LidarProvider.CZ -> "ČÚZK DMR 5G"
    LidarProvider.SK -> "ÚGKK SR DMR 5.0"
    LidarProvider.PL -> "GUGiK NMT"
    LidarProvider.DE -> "BKG basemap.de"
    LidarProvider.AT -> "basemap.at"
    LidarProvider.HU -> "Lechner DDM25"
    LidarProvider.SI -> "GURS LiDAR"
    LidarProvider.CH -> "swisstopo swissALTI3D"
    LidarProvider.FR -> "IGN LiDAR HD"
    LidarProvider.ES -> "IGN-CNIG PNOA-LiDAR"
    LidarProvider.BE_FL -> "Digitaal Vlaanderen DHMV II"
    LidarProvider.BE_WA -> "SPW LiDAR"
    LidarProvider.GB -> "Environment Agency LIDAR"
    LidarProvider.NL -> "AHN"
    LidarProvider.IT_BZ -> "Südtirol LiDAR"
}

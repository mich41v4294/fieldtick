package app.fieldtick.ui.map.layers

import app.fieldtick.map.GeoBounds
import app.fieldtick.map.LidarProvider
import app.fieldtick.map.LidarSources
import app.fieldtick.model.MapStyle
import app.fieldtick.prefs.UiPrefs
import app.fieldtick.ui.map.MapLayers

/**
 * Pure rules of the Map tab's layer controls (two buttons: "Base map" and "Prospecting layers", quick chips, the on-map
 * legend). Nothing here touches Compose, so every rule is covered by plain JVM tests. Design: docs/design/MAP_LAYERS_UX.md.
 */

/** The two pages of the layers sheet. */
enum class LayersPage { BASE_MAP, PROSPECTING }

/** Open/closed sheet and its page. Tapping a button while its own page is open closes the sheet; the other button hops pages. */
data class LayersSheetState(val open: Boolean = false, val page: LayersPage = LayersPage.PROSPECTING) {
    fun press(button: LayersPage): LayersSheetState =
        if (open && page == button) copy(open = false) else LayersSheetState(open = true, page = button)

    fun show(page: LayersPage) = LayersSheetState(open = true, page = page)
    fun close() = copy(open = false)
}

/** The layers a prospector switches while walking; one definition shared by the sheet rows, the quick chips and the legend. */
enum class ProspectingLayer(val id: String) {
    FINDS("finds"),
    TRACK("track"),
    SURVEY_HEAT("survey_heat"),
    HISTORY_HEAT("history_heat"),
    COVERAGE("coverage"),
    GROUP("group"),
    IMPORTED("imported"),
    ;

    companion object {
        fun fromId(id: String): ProspectingLayer? = entries.firstOrNull { it.id == id }
    }
}

/** Quick chips: which layers are pinned (at most [MAX_PINNED]) and which of them show right now. */
object QuickChips {
    const val MAX_PINNED = 4
    val DEFAULT: List<ProspectingLayer> = listOf(ProspectingLayer.FINDS, ProspectingLayer.TRACK, ProspectingLayer.SURVEY_HEAT, ProspectingLayer.COVERAGE)

    /** A stored list (comma-separated ids). Unknown ids and repeats are dropped; more than [MAX_PINNED] keeps the newest. */
    fun parse(stored: String?): List<ProspectingLayer> {
        if (stored == null) return DEFAULT
        return stored.split(',').mapNotNull { ProspectingLayer.fromId(it.trim()) }.distinct().takeLast(MAX_PINNED)
    }

    fun serialize(pinned: List<ProspectingLayer>): String = pinned.joinToString(",") { it.id }

    /** What a pin did: the new list and, when a fifth pin pushed the oldest out, which layer that was. */
    data class Pinned(val list: List<ProspectingLayer>, val replaced: ProspectingLayer? = null)

    fun pin(pinned: List<ProspectingLayer>, layer: ProspectingLayer): Pinned {
        if (layer in pinned) return Pinned(pinned)
        val replaced = if (pinned.size >= MAX_PINNED) pinned.first() else null
        val next = (if (replaced != null) pinned.drop(1) else pinned) + layer
        return Pinned(next, replaced)
    }

    fun unpin(pinned: List<ProspectingLayer>, layer: ProspectingLayer): List<ProspectingLayer> = pinned - layer

    /**
     * The chips to draw, in pin order: only layers that have something to show (a fresh install with nothing recorded gets no
     * row at all instead of four switches that change nothing). A chip never shows when the row is switched off.
     */
    fun visible(pinned: List<ProspectingLayer>, hasContent: Set<ProspectingLayer>, enabled: Boolean = true): List<ProspectingLayer> =
        if (!enabled) emptyList() else pinned.filter { it in hasContent }
}

/** Which of the pinnable layers are switched on / have content right now (the sheet, the chips, the badge and the legend read this). */
data class LayerSnapshot(
    val on: Set<ProspectingLayer> = emptySet(),
    val hasContent: Set<ProspectingLayer> = emptySet(),
    /** Community layers (Žhavá místa, Safecast) that are switched on. */
    val communityOn: Int = 0,
) {
    /** The number in the Prospecting button's badge. */
    val activeCount: Int get() = on.size + communityOn
}

/** What the on-map legend can explain. */
enum class LegendKind { FINDS, HEAT, COVERAGE, COMMUNITY }

object LegendRules {
    /**
     * Blocks of the legend, in sheet order. A block appears only while its layer is on and has something to explain: finds need
     * finds on the map, the heat ramp needs history heat or a survey heat grid of an existing track.
     */
    fun kinds(s: LayerSnapshot): List<LegendKind> = buildList {
        if (ProspectingLayer.FINDS in s.on && ProspectingLayer.FINDS in s.hasContent) add(LegendKind.FINDS)
        val liveHeat = ProspectingLayer.SURVEY_HEAT in s.on && ProspectingLayer.SURVEY_HEAT in s.hasContent
        if (ProspectingLayer.HISTORY_HEAT in s.on || liveHeat) add(LegendKind.HEAT)
        if (ProspectingLayer.COVERAGE in s.on) add(LegendKind.COVERAGE)
        if (s.communityOn > 0) add(LegendKind.COMMUNITY)
    }

    /** The pill shows when there is something to explain and no card, callout or sheet is using the bottom of the screen. */
    fun pillVisible(kinds: List<LegendKind>, bottomBusy: Boolean): Boolean = kinds.isNotEmpty() && !bottomBusy
}

/** The base map tiles. Satellite is ONE tile: the national orthophoto where there is one, Sentinel-2 elsewhere. */
enum class BaseMapTile(val style: MapStyle?) {
    TOPO(MapStyle.TOPO),
    STANDARD(MapStyle.OSM_STANDARD),
    SATELLITE(MapStyle.SATELLITE),
    TOURIST(null),
    ;

    companion object {
        fun forStyle(style: MapStyle): BaseMapTile = when (style) {
            MapStyle.TOPO -> TOPO
            MapStyle.OSM_STANDARD -> STANDARD
            MapStyle.SATELLITE -> SATELLITE
        }
    }
}

/** The base map choice: `MapStyle` (the Settings value) plus the tourist raster. The tiles and the Settings row write the same pref. */
data class BaseMapChoice(val style: MapStyle, val tourist: Boolean) {
    val tile: BaseMapTile get() = if (tourist) BaseMapTile.TOURIST else BaseMapTile.forStyle(style)

    /** The satellite raster stack (Sentinel-2 under the national orthophotos) belongs to the Satellite style, never to the tourist map. */
    val satelliteOverlay: Boolean get() = style == MapStyle.SATELLITE && !tourist

    /** Tapping a tile. Tourist keeps the style underneath so leaving it restores what the user had. */
    fun pick(tile: BaseMapTile): BaseMapChoice = when (tile) {
        BaseMapTile.TOURIST -> copy(tourist = true)
        else -> BaseMapChoice(tile.style!!, tourist = false)
    }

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
    val pinned: List<ProspectingLayer> = QuickChips.DEFAULT,
    val sections: Map<String, Boolean> = emptyMap(),
    val legendOpen: Boolean = false,
    val historic: Boolean = false,
    val historicEpoch: String = "",
    val historicOpacity: Float = HISTORIC_DEFAULT,
    val historicRoads: Boolean = true,
) {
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
    quickChips = mapQuickChips, pinned = QuickChips.parse(mapPinnedLayers),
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
    mapQuickChips = p.quickChips, mapPinnedLayers = QuickChips.serialize(p.pinned),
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

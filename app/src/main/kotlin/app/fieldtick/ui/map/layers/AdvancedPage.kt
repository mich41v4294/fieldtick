package app.fieldtick.ui.map.layers

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.fieldtick.R
import app.fieldtick.community.ui.CommunityActions
import app.fieldtick.community.ui.CommunityLayerSection
import app.fieldtick.community.ui.CommunityUiState
import app.fieldtick.community.ui.Panel
import app.fieldtick.designsystem.FtSecondaryButton
import app.fieldtick.designsystem.FtSectionHeader
import app.fieldtick.designsystem.FtSpacing
import app.fieldtick.designsystem.FtStatusChip
import app.fieldtick.designsystem.FtTag
import app.fieldtick.designsystem.FtThumbTile
import app.fieldtick.designsystem.FtThumbTileGrid
import app.fieldtick.designsystem.FtTone
import app.fieldtick.designsystem.LocalGloveMode
import app.fieldtick.map.GroupMapState
import app.fieldtick.map.HeatDetectorChoice
import app.fieldtick.map.HeatHistoryPrefs
import app.fieldtick.map.HeatSessionChoice
import app.fieldtick.map.LidarProvider
import app.fieldtick.map.MapLayerKind
import app.fieldtick.map.MapLayerState
import app.fieldtick.map.MapLayerStatus
import app.fieldtick.map.layers.LayerEntry
import app.fieldtick.map.layers.LayerId
import app.fieldtick.map.layers.LayerKind
import app.fieldtick.map.layers.LayerPurpose
import app.fieldtick.map.layers.LayerReport
import app.fieldtick.map.layers.LayerStatus
import app.fieldtick.ui.map.CoverageOptions
import app.fieldtick.ui.map.CoverageSweepController
import app.fieldtick.ui.map.CustomAreasInfo
import app.fieldtick.ui.map.GeologyOpacity
import app.fieldtick.ui.map.GroupLayerSection
import app.fieldtick.ui.map.HeatHistoryOptions
import app.fieldtick.ui.map.ImportedLayerList
import app.fieldtick.ui.map.LayerSwitch
import app.fieldtick.ui.map.MapLayers
import app.fieldtick.ui.map.SweepAreasRows
import app.fieldtick.ui.map.mapLayerStatusText
import app.fieldtick.ui.map.savedAreaCount
import app.fieldtick.map.LidarLayerState

/** Ids of the collapsible groups inside My data (stored with the user's open/closed choice next to the purpose ids). */
private object AdvancedSections {
    const val SWEEP = "sweep"
    const val IMPORTED = "imported"
    const val GROUP = "group"
}

/**
 * "Advanced: all layers" (layers by purpose): one exclusive Background choice with thumbnails, then collapsible purpose groups
 * of overlays, each with "n of m on" and a warning when something in it is on but draws nothing here. Layers that only exist for
 * part of the world (Czechia) are not listed while the view is outside that coverage; they stay on and reappear when back.
 */
@Composable
internal fun AdvancedPage(
    report: LayerReport,
    communityNames: Map<LayerId, String>,
    choice: BaseMapChoice,
    onPickBackground: (BaseMapTile) -> Unit,
    layers: MapLayers,
    onLayers: (MapLayers) -> Unit,
    prefs: MapLayerPrefs,
    onPrefs: ((MapLayerPrefs) -> MapLayerPrefs) -> Unit,
    controls: LayerControls,
    lidarState: LidarLayerState,
    satelliteState: MapLayerState,
    terrainState: MapLayerState,
    touristState: MapLayerState,
    lidarProvider: LidarProvider?,
    lidarOpacity: Float,
    onLidarOpacityLive: (Float) -> Unit,
    onLidarOpacityCommit: (Float) -> Unit,
    onOpenOffline: () -> Unit,
    terrain3dControls: @Composable () -> Unit,
    historic: HistoricControls?,
    community: CommunityUiState,
    communityActions: CommunityActions,
    onClose: () -> Unit,
    heat: HeatHistoryPrefs,
    onHeat: (HeatHistoryPrefs) -> Unit,
    heatSessions: List<HeatSessionChoice>,
    heatDetectors: List<HeatDetectorChoice>,
    onHeatOpacity: (Float) -> Unit,
    customAreas: CustomAreasInfo,
    hasImported: Boolean,
    coverage: CoverageSweepController?,
    onDrawArea: () -> Unit,
    onPickImported: () -> Unit,
    group: GroupMapState,
    inOuting: Boolean,
    onImportGpx: () -> Unit,
    geology: GeologyControls?,
    protectedAreas: OverlaySwitchControls?,
    cadastre: OverlaySwitchControls?,
    contours: OverlaySwitchControls?,
) {
    Column(Modifier.padding(bottom = FtSpacing.m)) {
        BackgroundBlock(report, choice, onPickBackground, layers, satelliteState, touristState, historic)
        OfflineRow(onOpenOffline)
        HorizontalDivider(Modifier.padding(horizontal = 20.dp, vertical = 4.dp))

        FtSectionHeader(
            stringResource(R.string.ft_map_overlays_row),
            trailing = { FtTag(stringResource(R.string.ft_map_overlays_on, report.onCount)) },
        )
        // Czech-only layers are hidden abroad but keep their switch: say so once, while any of them is on.
        if (report.all.any { it.def.kind != LayerKind.BACKGROUND && it.on && !it.listed }) {
            Text(
                stringResource(R.string.ft_map_hidden_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = FtSpacing.l, vertical = FtSpacing.xs),
            )
        }
        for (purpose in LayerPurpose.overlayGroups) {
            // Rows that exist only sometimes (coverage needs its controller, the group needs an outing) count only when present.
            val listed = report.listed(purpose).filter { e ->
                when (e.def.id) {
                    LayerId.COVERAGE -> coverage != null
                    LayerId.GROUP -> inOuting
                    else -> true
                }
            }
            // A group with nothing to list here (all Czech-only layers while abroad) is not shown at all.
            if (listed.isEmpty() && purpose != LayerPurpose.MY_DATA) continue
            val on = listed.count { it.on }
            val notShowing = listed.count { it.notShowing }
            var open by remember(purpose) { mutableStateOf<Boolean?>(null) }
            val expanded = open ?: prefs.sectionOpen(purpose.id, on > 0)
            HorizontalDivider(Modifier.padding(horizontal = 20.dp))
            LayerSection(
                stringResource(purpose.titleRes()),
                if (notShowing > 0) stringResource(R.string.ft_map_section_summary_warn, on, listed.size, notShowing) else stringResource(R.string.ft_map_section_summary, on, listed.size),
                expanded,
                { v -> open = v; onPrefs { it.copy(sections = it.sections + (purpose.id to v)) } },
            ) {
                when (purpose) {
                    LayerPurpose.TERRAIN -> {
                        val relief = report[LayerId.RELIEF]
                        val reliefSubtitle = if (layers.terrain) mapLayerStatusText(MapLayerKind.TERRAIN, terrainState) else null
                        LayerSwitch(LayerId.RELIEF.icon(), stringResource(R.string.ft_map_terrain_layer), reliefSubtitle, layers.terrain) { onLayers(layers.copy(terrain = it)) }
                        StatusNote(relief, communityNames)
                        LidarRow(layers, onLayers, lidarState, lidarProvider)
                        val lidar = report[LayerId.LIDAR]
                        StatusNote(lidar, communityNames)
                        if (layers.lidar) {
                            LidarOpacity(lidarOpacity, onLidarOpacityLive, onLidarOpacityCommit)
                            val covered = report.all.filter { it.coveredBy == LayerId.LIDAR }.map { layerName(it.def.id, communityNames) }
                            if (covered.isNotEmpty()) Note(stringResource(R.string.ft_map_note_lidar_covers, covered.joinToString(", ")))
                        }
                        terrain3dControls()
                    }
                    LayerPurpose.GEOLOGY_RADIATION -> if (geology != null) {
                        LayerSwitch(LayerId.GEOLOGY.icon(), stringResource(R.string.ft_geo_layer_title), stringResource(R.string.ft_geo_layer_description), geology.enabled) { geology.onEnabled(it) }
                        StatusNote(report[LayerId.GEOLOGY], communityNames)
                        if (geology.enabled) {
                            GeologyOpacity(geology.opacity, geology.onOpacityLive, geology.onOpacityCommit)
                            FtSecondaryButton(
                                onClick = geology.onOpenSource,
                                modifier = Modifier.padding(start = 74.dp, end = 20.dp, bottom = 8.dp).heightIn(min = if (LocalGloveMode.current) 56.dp else 48.dp),
                            ) { Text(stringResource(R.string.ft_geo_legend_link)) }
                        }
                    }
                    LayerPurpose.NATURE_LAND -> {
                        OverlayRow(report, LayerId.PROTECTED, protectedAreas, R.string.ft_protected_layer_title, R.string.ft_protected_layer_description, communityNames)
                        OverlayRow(report, LayerId.CADASTRE, cadastre, R.string.ft_cadastre_layer_title, R.string.ft_cadastre_layer_description, communityNames)
                        OverlayRow(report, LayerId.CONTOURS, contours, R.string.ft_contours_layer_title, R.string.ft_contours_layer_description, communityNames)
                    }
                    LayerPurpose.COMMUNITY -> Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        for (l in community.layers.asReversed()) {
                            val id = LayerId.ofCommunitySource(l.id)
                            // A source the catalogue knows only shows where it is listed; an unknown one always shows.
                            if (id != null && !report[id].listed) continue
                            CommunityLayerSection(l, communityActions, onLegend = { onClose(); communityActions.onPanel(Panel.LEGEND) })
                            if (id != null) StatusNote(report[id], communityNames)
                        }
                    }
                    LayerPurpose.MY_DATA -> MyData(
                        report, communityNames, layers, onLayers, prefs, onPrefs, controls, heat, onHeat, heatSessions, heatDetectors, onHeatOpacity,
                        customAreas, hasImported, coverage, onDrawArea, onPickImported, group, inOuting, onImportGpx,
                    )
                    LayerPurpose.BACKGROUND -> Unit
                }
            }
        }
    }
}

/** The exclusive background: thumbnails, the satellite hint or a tile error, and the historic timeline while Historic is chosen. */
@Composable
private fun BackgroundBlock(
    report: LayerReport,
    choice: BaseMapChoice,
    onPick: (BaseMapTile) -> Unit,
    layers: MapLayers,
    satelliteState: MapLayerState,
    touristState: MapLayerState,
    historic: HistoricControls?,
) {
    FtSectionHeader(stringResource(R.string.ft_map_section_background))
    // Historic only exists for Czechia: hidden abroad unless it is the chosen background (then it must stay visible to be changed).
    val tiles = BaseMapTile.entries.filter { it != BaseMapTile.HISTORIC || report[it.layer].listed || choice.tile == BaseMapTile.HISTORIC }
    val selectedText = stringResource(R.string.ft_map_tile_selected)
    FtThumbTileGrid(tiles.size, Modifier.padding(horizontal = FtSpacing.l)) { i, m, wide ->
        val tile = tiles[i]
        FtThumbTile(tile.title(), tile == choice.tile, selectedText, { onPick(tile) }, m, wide) { pm -> TilePreview(tile, pm) }
    }
    // Errors belong to the tile that is showing: the reason in words, in the error colour.
    val tileError = when {
        choice.tile == BaseMapTile.SATELLITE && layers.satellite && satelliteState.status == MapLayerStatus.ERROR -> mapLayerStatusText(MapLayerKind.SATELLITE, satelliteState)
        choice.tile == BaseMapTile.TOURIST && touristState.status == MapLayerStatus.ERROR -> mapLayerStatusText(MapLayerKind.TOURIST, touristState)
        else -> null
    }
    if (choice.tile == BaseMapTile.SATELLITE) {
        Text(
            tileError ?: stringResource(R.string.ft_map_tile_satellite_hint),
            style = MaterialTheme.typography.bodySmall,
            color = if (tileError != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp).semantics { if (tileError != null) liveRegion = LiveRegionMode.Polite },
        )
    } else if (tileError != null) {
        Text(tileError, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
    }
    if (choice.tile == BaseMapTile.HISTORIC && historic != null) HistoricBackgroundBlock(historic)
}

/** One switch row of a Czech WMS overlay; nothing when the view is outside its coverage (or the caller has no controls). */
@Composable
private fun OverlayRow(report: LayerReport, id: LayerId, controls: OverlaySwitchControls?, titleRes: Int, descRes: Int, names: Map<LayerId, String>) {
    if (controls == null || !report[id].listed) return
    LayerSwitch(id.icon(), stringResource(titleRes), stringResource(descRes), controls.enabled) { controls.onEnabled(it) }
    StatusNote(report[id], names)
}

/** The amber line under a row that is on but draws nothing here: "Zoom in (from zoom 16)", "Not in view: Germany only", "Hidden under LiDAR". */
@Composable
private fun StatusNote(entry: LayerEntry, names: Map<LayerId, String>) {
    if (!entry.notShowing) return
    val text = entry.reasonText(names) ?: return
    FtStatusChip(text, FtTone.Warn, Modifier.padding(start = 74.dp, end = 20.dp, bottom = FtSpacing.s))
}

@Composable
private fun Note(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 74.dp, end = 20.dp, bottom = 8.dp))
}

/** My data: own layers with pins, sweep areas, the outing's group, imported maps.  */
@Composable
private fun MyData(
    report: LayerReport,
    names: Map<LayerId, String>,
    layers: MapLayers,
    onLayers: (MapLayers) -> Unit,
    prefs: MapLayerPrefs,
    onPrefs: ((MapLayerPrefs) -> MapLayerPrefs) -> Unit,
    controls: LayerControls,
    heat: HeatHistoryPrefs,
    onHeat: (HeatHistoryPrefs) -> Unit,
    heatSessions: List<HeatSessionChoice>,
    heatDetectors: List<HeatDetectorChoice>,
    onHeatOpacity: (Float) -> Unit,
    customAreas: CustomAreasInfo,
    hasImported: Boolean,
    coverage: CoverageSweepController?,
    onDrawArea: () -> Unit,
    onPickImported: () -> Unit,
    group: GroupMapState,
    inOuting: Boolean,
    onImportGpx: () -> Unit,
) {
    fun open(section: String, default: Boolean) = prefs.sectionOpen(section, default)
    fun setOpen(section: String, v: Boolean) = onPrefs { it.copy(sections = it.sections + (section to v)) }
    fun pinned(l: LayerId) = l in controls.pinned
    LayerSwitch(
        Icons.Rounded.PushPin,
        stringResource(R.string.ft_map_quick_chips),
        stringResource(R.string.ft_map_quick_chips_hint),
        prefs.quickChips,
    ) { v -> onPrefs { it.copy(quickChips = v) } }
    PinnableLayerRow(LayerId.TRACK, LayerId.TRACK.icon(), null, layers.track, { onLayers(layers.copy(track = it)) }, pinned(LayerId.TRACK), { controls.onPin(LayerId.TRACK, it) })
    PinnableLayerRow(LayerId.FINDS, LayerId.FINDS.icon(), null, layers.finds, { onLayers(layers.copy(finds = it)) }, pinned(LayerId.FINDS), { controls.onPin(LayerId.FINDS, it) }, title = stringResource(R.string.ft_map_layer_finds))
    PinnableLayerRow(LayerId.SURVEY_HEAT, LayerId.SURVEY_HEAT.icon(), null, layers.heat, { onLayers(layers.copy(heat = it)) }, pinned(LayerId.SURVEY_HEAT), { controls.onPin(LayerId.SURVEY_HEAT, it) })
    PinnableLayerRow(
        LayerId.HISTORY_HEAT, LayerId.HISTORY_HEAT.icon(), stringResource(R.string.ft_map_history_description), heat.enabled,
        { onHeat(heat.copy(enabled = it)) }, pinned(LayerId.HISTORY_HEAT), { controls.onPin(LayerId.HISTORY_HEAT, it) },
        title = stringResource(R.string.ft_map_layer_history),
        adjust = { HeatHistoryOptions(heat, onHeat, heatSessions, heatDetectors, onHeatOpacity) },
    )
    if (coverage != null) {
        val adjusting = androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
        LayerSwitch(
            LayerId.COVERAGE.icon(), stringResource(R.string.ft_cov_layer_title), stringResource(R.string.ft_cov_layer_summary), coverage.ui.enabled,
            trailing = { PinButton(LayerId.COVERAGE.label(), pinned(LayerId.COVERAGE)) { controls.onPin(LayerId.COVERAGE, it) } },
        ) { coverage.setEnabled(it) }
        if (coverage.ui.enabled) {
            AdjustLink(LayerId.COVERAGE.label(), adjusting.value, { adjusting.value = !adjusting.value })
            androidx.compose.animation.AnimatedVisibility(adjusting.value) { CoverageOptions(coverage) }
        }
    }
    if (coverage != null) {
        HorizontalDivider(Modifier.padding(horizontal = 20.dp))
        LayerSection(
            stringResource(R.string.ft_map_section_sweep),
            when {
                coverage.ui.sweep != null -> stringResource(R.string.ft_map_section_sweep_running)
                coverage.ui.areas.isNotEmpty() -> savedAreaCount(coverage.ui.areas).let { n -> pluralStringResource(R.plurals.ft_map_section_sweep_areas, n, n) }
                else -> stringResource(R.string.ft_map_section_sweep_none)
            },
            open(AdvancedSections.SWEEP, coverage.ui.areas.isNotEmpty() || coverage.ui.sweep != null),
            { setOpen(AdvancedSections.SWEEP, it) },
        ) { SweepAreasRows(coverage, onDrawArea, onPickImported, showTitle = false) }
    }
    if (inOuting) {
        HorizontalDivider(Modifier.padding(horizontal = 20.dp))
        LayerSection(stringResource(R.string.ft_map_layer_group), null, open(AdvancedSections.GROUP, true), { setOpen(AdvancedSections.GROUP, it) }) {
            GroupLayerSection(group, trailing = { PinButton(LayerId.GROUP.label(), pinned(LayerId.GROUP)) { controls.onPin(LayerId.GROUP, it) } })
        }
    }
    HorizontalDivider(Modifier.padding(horizontal = 20.dp))
    LayerSection(
        stringResource(R.string.ft_map_section_imported),
        stringResource(if (layers.custom) R.string.ft_map_layer_on else R.string.ft_map_layer_off),
        open(AdvancedSections.IMPORTED, hasImported),
        { setOpen(AdvancedSections.IMPORTED, it) },
    ) {
        LayerSwitch(
            LayerId.IMPORTED.icon(), stringResource(R.string.ft_map_layer_custom), null, layers.custom,
            trailing = { PinButton(LayerId.IMPORTED.label(), pinned(LayerId.IMPORTED)) { controls.onPin(LayerId.IMPORTED, it) } },
        ) { onLayers(layers.copy(custom = it)) }
        ImportedLayerList(customAreas)
        FtSecondaryButton(
            onClick = onImportGpx,
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 8.dp).heightIn(min = if (LocalGloveMode.current) 56.dp else 48.dp),
        ) { Text(stringResource(R.string.ft_map_import_gpx)) }
    }
}

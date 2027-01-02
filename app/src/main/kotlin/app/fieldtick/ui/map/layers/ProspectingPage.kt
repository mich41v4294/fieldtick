package app.fieldtick.ui.map.layers

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GridOn
import androidx.compose.material.icons.rounded.Landscape
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.Park
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.SquareFoot
import androidx.compose.material.icons.rounded.Terrain
import androidx.compose.material.icons.rounded.Texture
import androidx.compose.material.icons.rounded.Whatshot
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.fieldtick.R
import app.fieldtick.community.ui.CommunityActions
import app.fieldtick.community.ui.CommunityLayerSection
import app.fieldtick.community.ui.CommunityUiState
import app.fieldtick.community.ui.Panel
import app.fieldtick.designsystem.LocalGloveMode
import app.fieldtick.designsystem.FtSecondaryButton
import app.fieldtick.map.GroupMapState
import app.fieldtick.map.HeatDetectorChoice
import app.fieldtick.map.HeatHistoryPrefs
import app.fieldtick.map.HeatSessionChoice
import app.fieldtick.ui.map.CoverageOptions
import app.fieldtick.ui.map.CoverageSweepController
import app.fieldtick.ui.map.CustomAreasInfo
import app.fieldtick.ui.map.savedAreaCount
import app.fieldtick.ui.map.GeologyOpacity
import app.fieldtick.ui.map.GroupLayerSection
import app.fieldtick.ui.map.HeatHistoryOptions
import app.fieldtick.ui.map.ImportedLayerList
import app.fieldtick.ui.map.LayerSwitch
import app.fieldtick.ui.map.MapLayers
import app.fieldtick.ui.map.SweepAreasRows

/** Ids of the collapsible sections (stored with the user's open/closed choice). */
internal object ProspectingSections {
    const val MY_DATA = "mydata"
    const val SWEEP = "sweep"
    const val GROUP = "group"
    const val IMPORTED = "imported"
    const val COMMUNITY = "community"
    const val GEOLOGY = "geology"
    const val PROTECTED = "protected"
    const val CADASTRE = "cadastre"
    const val CONTOURS = "contours"
}

/** The geology overlay row: switch, opacity and the link to the source map. Null in previews that do not need it. */
internal class GeologyControls(
    val enabled: Boolean,
    val opacity: Float,
    val onEnabled: (Boolean) -> Unit,
    val onOpacityLive: (Float) -> Unit,
    val onOpacityCommit: (Float) -> Unit,
    val onOpenSource: () -> Unit,
)

/** A Czech WMS overlay row (protected areas, cadastral parcels, contour lines): only a switch. Null in previews that do not need it. */
internal class OverlaySwitchControls(val enabled: Boolean, val onEnabled: (Boolean) -> Unit)

/** What the page needs to flip and pin layers; shared with the quick chips so a chip and its row never disagree. */
internal class LayerControls(
    val snapshot: LayerSnapshot,
    val pinned: List<ProspectingLayer>,
    val onToggle: (ProspectingLayer, Boolean) -> Unit,
    val onPin: (ProspectingLayer, Boolean) -> Unit,
)

/**
 * The Prospecting layers page: what I measured, what I plan, what others share. Sections by intent (My data, Sweep areas, Group
 * during an outing, Imported, Community); tuning sits behind an "Adjust" link on the row it belongs to.
 */
@Composable
internal fun ProspectingPage(
    layers: MapLayers,
    onLayers: (MapLayers) -> Unit,
    prefs: MapLayerPrefs,
    onPrefs: ((MapLayerPrefs) -> MapLayerPrefs) -> Unit,
    controls: LayerControls,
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
    geology: GeologyControls? = null,
    protectedAreas: OverlaySwitchControls? = null,
    cadastre: OverlaySwitchControls? = null,
    contours: OverlaySwitchControls? = null,
) {
    fun open(section: String, default: Boolean) = prefs.sectionOpen(section, default)
    fun setOpen(section: String, v: Boolean) = onPrefs { it.copy(sections = it.sections + (section to v)) }
    val on = controls.snapshot.on

    Column(Modifier.padding(bottom = 12.dp)) {
        LayerSwitch(
            Icons.Rounded.PushPin,
            stringResource(R.string.ft_map_quick_chips),
            stringResource(R.string.ft_map_quick_chips_hint),
            prefs.quickChips,
        ) { v -> onPrefs { it.copy(quickChips = v) } }

        // ---- My data
        val myData = listOf(ProspectingLayer.TRACK, ProspectingLayer.FINDS, ProspectingLayer.SURVEY_HEAT, ProspectingLayer.HISTORY_HEAT, ProspectingLayer.COVERAGE)
            .filter { it != ProspectingLayer.COVERAGE || coverage != null }
        LayerSection(
            stringResource(R.string.ft_map_section_mydata),
            stringResource(R.string.ft_map_section_summary, myData.count { it in on }, myData.size),
            open(ProspectingSections.MY_DATA, true),
            { setOpen(ProspectingSections.MY_DATA, it) },
        ) {
            fun pinned(l: ProspectingLayer) = l in controls.pinned
            PinnableLayerRow(ProspectingLayer.TRACK, Icons.Rounded.Route, null, layers.track, { onLayers(layers.copy(track = it)) }, pinned(ProspectingLayer.TRACK), { controls.onPin(ProspectingLayer.TRACK, it) })
            PinnableLayerRow(ProspectingLayer.FINDS, Icons.Rounded.Place, null, layers.finds, { onLayers(layers.copy(finds = it)) }, pinned(ProspectingLayer.FINDS), { controls.onPin(ProspectingLayer.FINDS, it) }, title = stringResource(R.string.ft_map_layer_finds))
            PinnableLayerRow(ProspectingLayer.SURVEY_HEAT, Icons.Rounded.GridOn, null, layers.heat, { onLayers(layers.copy(heat = it)) }, pinned(ProspectingLayer.SURVEY_HEAT), { controls.onPin(ProspectingLayer.SURVEY_HEAT, it) })
            PinnableLayerRow(
                ProspectingLayer.HISTORY_HEAT, Icons.Rounded.Whatshot, stringResource(R.string.ft_map_history_description), heat.enabled,
                { onHeat(heat.copy(enabled = it)) }, pinned(ProspectingLayer.HISTORY_HEAT), { controls.onPin(ProspectingLayer.HISTORY_HEAT, it) },
                title = stringResource(R.string.ft_map_layer_history),
                adjust = { HeatHistoryOptions(heat, onHeat, heatSessions, heatDetectors, onHeatOpacity) },
            )
            if (coverage != null) {
                val adjusting = androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
                LayerSwitch(
                    Icons.Rounded.Texture, stringResource(R.string.ft_cov_layer_title), stringResource(R.string.ft_cov_layer_summary), coverage.ui.enabled,
                    trailing = { PinButton(ProspectingLayer.COVERAGE.label(), pinned(ProspectingLayer.COVERAGE)) { controls.onPin(ProspectingLayer.COVERAGE, it) } },
                ) { coverage.setEnabled(it) }
                if (coverage.ui.enabled) {
                    AdjustLink(ProspectingLayer.COVERAGE.label(), adjusting.value, { adjusting.value = !adjusting.value })
                    androidx.compose.animation.AnimatedVisibility(adjusting.value) { CoverageOptions(coverage) }
                }
            }
        }

        // ---- Sweep areas
        if (coverage != null) {
            HorizontalDivider(Modifier.padding(horizontal = 20.dp))
            LayerSection(
                stringResource(R.string.ft_map_section_sweep),
                // A collapsed header says what is inside, so areas are easy to find.
                when {
                    coverage.ui.sweep != null -> stringResource(R.string.ft_map_section_sweep_running)
                    coverage.ui.areas.isNotEmpty() -> savedAreaCount(coverage.ui.areas).let { n -> pluralStringResource(R.plurals.ft_map_section_sweep_areas, n, n) }
                    else -> stringResource(R.string.ft_map_section_sweep_none)
                },
                open(ProspectingSections.SWEEP, coverage.ui.areas.isNotEmpty() || coverage.ui.sweep != null),
                { setOpen(ProspectingSections.SWEEP, it) },
            ) { SweepAreasRows(coverage, onDrawArea, onPickImported, showTitle = false) }
        }

        // ---- Group (only while an outing runs)
        if (inOuting) {
            HorizontalDivider(Modifier.padding(horizontal = 20.dp))
            LayerSection(
                stringResource(R.string.ft_map_layer_group),
                null,
                open(ProspectingSections.GROUP, true),
                { setOpen(ProspectingSections.GROUP, it) },
            ) {
                GroupLayerSection(group, trailing = { PinButton(ProspectingLayer.GROUP.label(), ProspectingLayer.GROUP in controls.pinned) { controls.onPin(ProspectingLayer.GROUP, it) } })
            }
        }

        // ---- Imported + shared trips
        HorizontalDivider(Modifier.padding(horizontal = 20.dp))
        LayerSection(
            stringResource(R.string.ft_map_section_imported),
            stringResource(if (layers.custom) R.string.ft_map_layer_on else R.string.ft_map_layer_off),
            open(ProspectingSections.IMPORTED, hasImported),
            { setOpen(ProspectingSections.IMPORTED, it) },
        ) {
            LayerSwitch(
                Icons.Rounded.Map, stringResource(R.string.ft_map_layer_custom), null, layers.custom,
                trailing = { PinButton(ProspectingLayer.IMPORTED.label(), ProspectingLayer.IMPORTED in controls.pinned) { controls.onPin(ProspectingLayer.IMPORTED, it) } },
            ) { onLayers(layers.copy(custom = it)) }
            ImportedLayerList(customAreas)
            FtSecondaryButton(
                onClick = onImportGpx,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 8.dp).heightIn(min = if (LocalGloveMode.current) 56.dp else 48.dp),
            ) { Text(stringResource(R.string.ft_map_import_gpx)) }
        }

        // ---- Geology (Macrostrat bedrock map; tap the map to identify the unit)
        if (geology != null) {
            HorizontalDivider(Modifier.padding(horizontal = 20.dp))
            LayerSection(
                stringResource(R.string.ft_geo_layer_title),
                stringResource(if (geology.enabled) R.string.ft_map_layer_on else R.string.ft_map_layer_off),
                open(ProspectingSections.GEOLOGY, geology.enabled),
                { setOpen(ProspectingSections.GEOLOGY, it) },
            ) {
                LayerSwitch(
                    Icons.Rounded.Landscape, stringResource(R.string.ft_geo_layer_title), stringResource(R.string.ft_geo_layer_description), geology.enabled,
                ) { geology.onEnabled(it) }
                if (geology.enabled) {
                    GeologyOpacity(geology.opacity, geology.onOpacityLive, geology.onOpacityCommit)
                    FtSecondaryButton(
                        onClick = geology.onOpenSource,
                        modifier = Modifier.padding(start = 74.dp, end = 20.dp, bottom = 8.dp).heightIn(min = if (LocalGloveMode.current) 56.dp else 48.dp),
                    ) { Text(stringResource(R.string.ft_geo_legend_link)) }
                }
            }
        }

        // ---- Czech WMS overlays (AOPK protected areas and Natura 2000; ČÚZK cadastral parcels and contour lines)
        OverlaySwitchSection(
            protectedAreas, ProspectingSections.PROTECTED, Icons.Rounded.Park, R.string.ft_protected_layer_title, R.string.ft_protected_layer_description,
            ::open, ::setOpen,
        )
        OverlaySwitchSection(
            cadastre, ProspectingSections.CADASTRE, Icons.Rounded.SquareFoot, R.string.ft_cadastre_layer_title, R.string.ft_cadastre_layer_description,
            ::open, ::setOpen,
        )
        OverlaySwitchSection(
            contours, ProspectingSections.CONTOURS, Icons.Rounded.Terrain, R.string.ft_contours_layer_title, R.string.ft_contours_layer_description,
            ::open, ::setOpen,
        )

        // ---- Community
        if (community.layers.isNotEmpty()) {
            HorizontalDivider(Modifier.padding(horizontal = 20.dp))
            LayerSection(
                stringResource(R.string.ft_map_section_community),
                stringResource(R.string.ft_map_section_summary, community.layers.count { it.enabled }, community.layers.size),
                open(ProspectingSections.COMMUNITY, community.layers.any { it.enabled }),
                { setOpen(ProspectingSections.COMMUNITY, it) },
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    for (l in community.layers.asReversed()) {
                        CommunityLayerSection(l, communityActions, onLegend = { onClose(); communityActions.onPanel(Panel.LEGEND) })
                    }
                }
            }
        }
    }
}

/** One section holding one overlay switch (nothing when [controls] is null): the shape every Czech WMS overlay shares. */
@Composable
private fun OverlaySwitchSection(
    controls: OverlaySwitchControls?,
    section: String,
    icon: ImageVector,
    @StringRes title: Int,
    @StringRes description: Int,
    isOpen: (String, Boolean) -> Boolean,
    setOpen: (String, Boolean) -> Unit,
) {
    if (controls == null) return
    HorizontalDivider(Modifier.padding(horizontal = 20.dp))
    LayerSection(
        stringResource(title),
        stringResource(if (controls.enabled) R.string.ft_map_layer_on else R.string.ft_map_layer_off),
        isOpen(section, controls.enabled),
        { setOpen(section, it) },
    ) {
        LayerSwitch(icon, stringResource(title), stringResource(description), controls.enabled) { controls.onEnabled(it) }
    }
}

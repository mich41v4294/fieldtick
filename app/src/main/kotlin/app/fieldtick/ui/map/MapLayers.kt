package app.fieldtick.ui.map

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.GridOn
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material.icons.rounded.Whatshot
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import app.fieldtick.R
import app.fieldtick.app
import app.fieldtick.designsystem.LocalGloveMode
import app.fieldtick.map.LidarLayerReason
import app.fieldtick.map.LidarLayerState
import app.fieldtick.map.LidarLayerStatus
import app.fieldtick.map.MapLayerKind
import app.fieldtick.map.MapLayerReason
import app.fieldtick.map.MapLayerSelection
import app.fieldtick.map.MapLayerState
import app.fieldtick.map.MapLayerStatus
import app.fieldtick.community.CommunityGraph
import app.fieldtick.community.ui.CommunityActions
import app.fieldtick.community.ui.CommunityLayerSection
import app.fieldtick.community.ui.CommunitySearchField
import app.fieldtick.community.ui.CommunityUiState
import app.fieldtick.community.ui.CommunityViewModel
import app.fieldtick.community.ui.Panel
import app.fieldtick.community.ui.PullDownSheet
import app.fieldtick.community.ui.canSearchOnline
import app.fieldtick.community.R as CR
import app.fieldtick.designsystem.FtDialogConfirmButton
import app.fieldtick.designsystem.FtDialogDismissButton
import app.fieldtick.designsystem.FtTonalButton
import app.fieldtick.designsystem.FtAlertDialog

/** Which overlays the Map tab draws (community layer switches live in their own persisted prefs). */
@Immutable
data class MapLayers(
    val track: Boolean = true,
    val heat: Boolean = true,
    val finds: Boolean = true,
    val lidar: Boolean = false,
    val satellite: Boolean = false,
    val terrain: Boolean = false,
    val tourist: Boolean = false,
    val custom: Boolean = true,
) {
    fun toLayerSelection() = MapLayerSelection(
        lidar = lidar,
        satellite = satellite,
        terrain = terrain,
        tourist = tourist,
    )
}

internal val MapLayersSaver = androidx.compose.runtime.saveable.listSaver<MapLayers, Boolean>(
    save = { listOf(it.track, it.heat, it.finds, it.lidar, it.satellite, it.terrain, it.tourist, it.custom) },
    restore = {
        // Older saves used either [track, heat, finds, lidar, custom] or the
        // satellite/terrain/tourist layout. Keep both readable during upgrades.
        val legacyCustomLayout = it.size == 5
        MapLayers(
            track = it[0],
            heat = it[1],
            finds = it[2],
            lidar = it.getOrNull(3) ?: false,
            satellite = if (legacyCustomLayout) false else it.getOrNull(4) ?: false,
            terrain = if (legacyCustomLayout) false else it.getOrNull(5) ?: false,
            tourist = if (legacyCustomLayout) false else it.getOrNull(6) ?: false,
            custom = if (legacyCustomLayout) it.getOrNull(4) ?: true else it.getOrNull(7) ?: true,
        )
    },
)

/** Activity-scoped community layers state (survives tab switches like the map itself). */
@Composable
internal fun communityViewModel(): CommunityViewModel {
    val context = LocalContext.current.applicationContext
    val owner = LocalActivity.current as? ComponentActivity
    val factory = object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = CommunityGraph.viewModel(context, CommunitySources.all(context)) as T
    }
    return if (owner != null) viewModel(viewModelStoreOwner = owner, factory = factory) else viewModel(factory = factory)
}

/** "Group": the master switch of the outing overlay and one switch per member (their marker, track, finds and alarms). */
@Composable
internal fun GroupLayerSection(group: app.fieldtick.map.GroupMapState, trailing: (@Composable () -> Unit)? = null) {
    val context = LocalContext.current
    val shown by GroupMapVisibility.shown(context).collectAsState()
    val hidden by GroupMapVisibility.hidden(context).collectAsState()
    LayerSwitch(Icons.Rounded.Groups, stringResource(R.string.ft_map_layer_group), stringResource(R.string.ft_map_layer_group_description), shown, trailing = trailing) { GroupMapVisibility.setShown(context, it) }
    if (!shown) return
    val choices = group.memberChoices()
    if (choices.isEmpty()) {
        Text(
            stringResource(R.string.ft_map_group_members_empty),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 74.dp, end = 20.dp, bottom = 8.dp),
        )
        return
    }
    for (m in choices) {
        val visible = m.id !in hidden
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 74.dp, end = 20.dp)
                .heightIn(min = 48.dp)
                .toggleable(value = visible, role = Role.Switch) { v -> GroupMapVisibility.setMemberVisible(context, m.id, v) },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Colour is never the only cue: the name is always next to it.
            Box(Modifier.size(14.dp).background(androidx.compose.ui.graphics.Color(m.colourArgb), CircleShape))
            Spacer(Modifier.size(12.dp))
            Text(m.name.ifBlank { stringResource(R.string.ft_map_group_member_unnamed) }, style = MaterialTheme.typography.bodyLarge, maxLines = 2, modifier = Modifier.weight(1f).padding(end = 12.dp))
            Switch(checked = visible, onCheckedChange = null)
        }
    }
}

@Composable
internal fun lidarStatusText(state: LidarLayerState): String = when {
    state.status == LidarLayerStatus.READY -> stringResource(R.string.ft_map_lidar_ready)
    state.status == LidarLayerStatus.LOADING -> stringResource(R.string.ft_map_lidar_loading)
    state.reason == LidarLayerReason.OUTSIDE_COVERAGE -> stringResource(R.string.ft_map_lidar_outside)
    state.reason == LidarLayerReason.NO_DATA -> stringResource(R.string.ft_map_lidar_unavailable)
    state.reason == LidarLayerReason.NETWORK -> stringResource(R.string.ft_map_lidar_network_error, state.detail.orEmpty())
    state.reason == LidarLayerReason.HTTP -> stringResource(R.string.ft_map_lidar_http_error, state.detail.orEmpty())
    state.reason == LidarLayerReason.INVALID_RESPONSE -> stringResource(R.string.ft_map_lidar_invalid_response)
    state.status == LidarLayerStatus.ERROR -> stringResource(R.string.ft_map_lidar_error)
    else -> stringResource(R.string.ft_map_lidar_unavailable)
}

@Composable
internal fun mapLayerStatusText(kind: MapLayerKind, state: MapLayerState): String {
    val name = stringResource(
        when (kind) {
            MapLayerKind.SATELLITE -> R.string.ft_map_satellite_layer
            MapLayerKind.TERRAIN -> R.string.ft_map_terrain_layer
            MapLayerKind.TOURIST -> R.string.ft_map_tourist_layer
        },
    )
    return when {
        state.status == MapLayerStatus.READY -> stringResource(R.string.ft_map_layer_ready, name)
        state.status == MapLayerStatus.LOADING -> stringResource(R.string.ft_map_layer_loading, name)
        state.reason == MapLayerReason.OUTSIDE_COVERAGE -> stringResource(R.string.ft_map_layer_outside, name)
        state.reason == MapLayerReason.NO_DATA -> stringResource(R.string.ft_map_layer_unavailable, name)
        state.reason == MapLayerReason.NETWORK -> stringResource(R.string.ft_map_layer_network_error, name, state.detail.orEmpty())
        state.reason == MapLayerReason.HTTP -> stringResource(R.string.ft_map_layer_http_error, name, state.detail.orEmpty())
        state.reason == MapLayerReason.INVALID_RESPONSE -> stringResource(R.string.ft_map_layer_invalid_response, name)
        state.status == MapLayerStatus.ERROR -> stringResource(R.string.ft_map_layer_error, name)
        else -> stringResource(R.string.ft_map_layer_unavailable, name)
    }
}

@Composable
internal fun LayerSwitch(
    icon: ImageVector,
    title: String,
    subtitle: String?,
    checked: Boolean,
    /** Extra control after the switch row (the pin); a separate target, never part of the row's switch semantics. */
    trailing: (@Composable () -> Unit)? = null,
    /**
     * Extra control just before the switch (an info button), so the switch stays aligned with the switches of other rows.
     * It is its own clickable target; clickable children keep their own semantics node inside the merged row.
     */
    beforeSwitch: (@Composable () -> Unit)? = null,
    onChange: (Boolean) -> Unit,
) {
    val glove = LocalGloveMode.current
    val localizedState = stringResource(if (checked) R.string.ft_map_layer_on else R.string.ft_map_layer_off)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier
                .weight(1f)
                .heightIn(min = if (glove) 72.dp else 56.dp)
                .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
                .padding(start = 20.dp, end = if (trailing == null) 20.dp else 4.dp, top = 6.dp, bottom = 6.dp)
                .semantics(mergeDescendants = true) {
                    stateDescription = localizedState
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(shape = CircleShape, color = if (checked) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.size(40.dp)) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(icon, null, Modifier.size(22.dp), tint = if (checked) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Spacer(Modifier.size(14.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            beforeSwitch?.invoke()
            // The row owns the single toggleable semantics node; the Switch is only its visual affordance.
            Switch(checked = checked, onCheckedChange = null)
        }
        if (trailing != null) {
            trailing()
            Spacer(Modifier.size(8.dp))
        }
    }
}

/** Top-bar search of the Map tab while a community layer is on. */
@Composable
internal fun MapSearchBar(community: CommunityUiState, actions: CommunityActions, modifier: Modifier = Modifier) {
    val glove = LocalGloveMode.current
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shadowElevation = 6.dp,
        modifier = modifier.fillMaxWidth().heightIn(min = if (glove) 64.dp else 56.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 4.dp)) {
            IconButton(onClick = actions.onSearchClose, modifier = Modifier.size(if (glove) 56.dp else 48.dp)) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(CR.string.cm_search_close))
            }
            CommunitySearchField(community, actions, Modifier.weight(1f))
            if (community.canSearchOnline) {
                IconButton(
                    onClick = actions.onSearchSubmit,
                    enabled = community.search.query.trim().length >= 2,
                    modifier = Modifier.size(if (glove) 56.dp else 48.dp),
                ) { Icon(Icons.Rounded.Search, stringResource(CR.string.cm_search_online, community.enabledLayers.filter { it.info.has(app.fieldtick.community.data.Capability.SEARCH) }.joinToString(", ") { it.info.domain })) }
            }
        }
    }
}

/** The imported GPX layers, each with its own switch and a remove action (the "Custom map layers" switch above hides them all). */
@Composable
internal fun ImportedLayerList(areas: CustomAreasInfo) {
    val graph = LocalContext.current.app.graph
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val items by androidx.compose.runtime.produceState(emptyList<app.fieldtick.data.db.CustomMapLayerInfo>()) {
        graph.dataAsync().mapLayers.observeAll().collect { value = it }
    }
    val options by androidx.compose.runtime.produceState(emptyMap<Long, app.fieldtick.data.db.LayerOptions>()) {
        graph.dataAsync().mapLayers.observeOptions().collect { value = it }
    }
    // Layers the user asked "Import areas" for in this sheet session (the row then reports progress / outcome).
    val requested = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateListOf<Long>() }
    val writeFailed = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateListOf<Long>() }
    var removing by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<app.fieldtick.data.db.CustomMapLayerInfo?>(null) }
    // Trips imported "view only" (Share trip → Only show on the map) form their own group with a switch per trip.
    val context = LocalContext.current
    val mergedTrips by androidx.compose.runtime.produceState(emptyList<app.fieldtick.data.db.OriginTrip>()) {
        graph.dataAsync().finds.observeOriginTrips().collect { value = it }
    }
    val hiddenTrips by SharedTripVisibility.hidden(context).collectAsState()
    val groupShown by SharedTripVisibility.groupShown(context).collectAsState()
    val (tripLayers, otherLayers) = items.partition { app.fieldtick.data.SharedTrips.isTripLayer(it.sourceLabel) }
    for ((groupIndex, group) in listOf(otherLayers, tripLayers).withIndex()) {
        if (groupIndex == 1 && (group.isNotEmpty() || mergedTrips.isNotEmpty())) {
            // Master switch of the whole group (tracks, finds and view-only layers of shared trips).
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 74.dp, end = 20.dp, top = 8.dp)
                    .heightIn(min = 48.dp)
                    .toggleable(value = groupShown, role = Role.Switch) { v -> SharedTripVisibility.setGroupShown(context, v) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.ft_map_shared_trips),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f).padding(end = 12.dp),
                )
                Switch(checked = groupShown, onCheckedChange = null)
            }
        }
        for (item in group) {
            Row(
                Modifier.fillMaxWidth().padding(start = 74.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .toggleable(value = item.visible, role = Role.Switch) { v ->
                            scope.launch { graph.dataAsync().mapLayers.setVisible(item.id, v) }
                        },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        item.name.ifBlank { item.sourceLabel },
                        style = MaterialTheme.typography.bodyLarge,
                        maxLines = 2,
                        modifier = Modifier.weight(1f).padding(end = 12.dp),
                    )
                    Switch(checked = item.visible, onCheckedChange = null)
                }
                IconButton(onClick = { removing = item }) {
                    Icon(Icons.Rounded.Delete, stringResource(R.string.ft_map_custom_layer_remove, item.name.ifBlank { item.sourceLabel }))
                }
            }
            val opts = options[item.id]
            if (item.visible && opts != null) {
                val label = item.name.ifBlank { item.sourceLabel }
                val row = areasRow(
                    importAreas = opts.importAreas,
                    showAreas = opts.showAreas,
                    loaded = areas.loaded[item.id],
                    progress = areas.progress[item.id],
                    failed = item.id in writeFailed || label in areas.failedNames,
                    importRequested = item.id in requested,
                )
                AreasRowContent(
                    row = row,
                    onShow = { v -> scope.launch { graph.dataAsync().mapLayers.setShowAreas(item.id, v) } },
                    onImport = {
                        writeFailed.remove(item.id)
                        if (item.id !in requested) requested.add(item.id)
                        scope.launch { if (!graph.dataAsync().mapLayers.setImportAreas(item.id, true)) writeFailed.add(item.id) }
                    },
                )
            }
        }
        if (groupIndex == 1) {
            for (trip in mergedTrips) {
                val shown = trip.uuid !in hiddenTrips
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 74.dp, end = 20.dp)
                        .heightIn(min = 48.dp)
                        .toggleable(value = shown, role = Role.Switch) { v -> SharedTripVisibility.setVisible(context, trip.uuid, v) },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(trip.label.ifBlank { stringResource(R.string.ft_map_shared_trip_unnamed) }, style = MaterialTheme.typography.bodyLarge, maxLines = 2)
                        Text(stringResource(R.string.ft_map_shared_trip_finds), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(checked = shown, onCheckedChange = null)
                }
            }
        }
    }
    removing?.let { item ->
        val name = item.name.ifBlank { item.sourceLabel }
        FtAlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(stringResource(R.string.ft_map_custom_layer_remove_title, name)) },
            text = { Text(stringResource(R.string.ft_map_custom_layer_remove_body)) },
            confirmButton = {
                FtDialogConfirmButton(onClick = {
                    removing = null
                    scope.launch { graph.dataAsync().mapLayers.delete(item.id) }
                }, destructive = true) { Text(stringResource(R.string.ft_map_custom_layer_remove_confirm)) }
            },
            dismissButton = {
                FtDialogDismissButton(onClick = { removing = null }) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }
}

/** What the sheet needs to know about the areas of the loaded custom layers (all keyed by stored layer id). */
@Immutable
data class CustomAreasInfo(
    val loaded: Map<Long, LoadedAreas> = emptyMap(),
    val progress: Map<Long, Float> = emptyMap(),
    val failedNames: List<String> = emptyList(),
)

/** One line under an imported layer: show/hide its areas, or add them to a layer imported without. */
@Composable
private fun AreasRowContent(row: AreasRow, onShow: (Boolean) -> Unit, onImport: () -> Unit) {
    if (row is AreasRow.None) return
    val glove = LocalGloveMode.current
    val minHeight = if (glove) 56.dp else 48.dp
    val rowModifier = Modifier.fillMaxWidth().heightIn(min = minHeight).padding(start = 74.dp, end = 20.dp)
    when (row) {
        AreasRow.None -> Unit
        is AreasRow.Switch -> {
            val count = java.text.NumberFormat.getIntegerInstance().format(row.count)
            val state = stringResource(if (row.shown) R.string.ft_map_layer_on else R.string.ft_map_layer_off)
            Row(
                rowModifier
                    .toggleable(value = row.shown, role = Role.Switch, onValueChange = onShow)
                    .semantics(mergeDescendants = true) { stateDescription = state },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.ft_map_layer_areas_switch, count),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f).padding(end = 12.dp),
                )
                Switch(checked = row.shown, onCheckedChange = null)
            }
        }
        AreasRow.OfferImport -> Row(rowModifier, verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.ft_map_layer_areas_not_imported),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            FtTonalButton(onClick = onImport) { Text(stringResource(R.string.ft_map_layer_areas_import)) }
        }
        is AreasRow.Importing -> Column(rowModifier.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val progress = row.progress
            Text(
                if (progress != null) stringResource(R.string.ft_map_layer_areas_importing, (progress * 100).toInt().coerceIn(0, 100))
                else stringResource(R.string.ft_map_layer_areas_importing_indeterminate),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (progress != null) androidx.compose.material3.LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            else androidx.compose.material3.LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        AreasRow.Failed -> Row(rowModifier, verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.ft_map_layer_areas_failed),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.weight(1f),
            )
            FtTonalButton(onClick = onImport) { Text(stringResource(R.string.ft_map_layer_areas_retry)) }
        }
        AreasRow.NoAreas -> Row(rowModifier, verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.ft_map_layer_areas_none),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

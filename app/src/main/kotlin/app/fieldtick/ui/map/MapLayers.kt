package app.fieldtick.ui.map

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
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
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GridOn
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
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
import app.fieldtick.community.ui.canSearchOnline
import app.fieldtick.community.R as CR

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

/**
 * "Map layers" sheet: the user's own overlays, then every community source (top-most first), each
 * with its switch and, while on, its legend link, licence and own filters.
 */
@Composable
internal fun MapLayersSheet(
    layers: MapLayers,
    onLayers: (MapLayers) -> Unit,
    community: CommunityUiState,
    communityActions: CommunityActions,
    onClose: () -> Unit,
    maxHeight: Dp,
    lidarState: LidarLayerState = LidarLayerState(),
    satelliteState: MapLayerState = MapLayerState(),
    terrainState: MapLayerState = MapLayerState(),
    touristState: MapLayerState = MapLayerState(),
) {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp).heightIn(max = maxHeight),
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 2.dp,
        shadowElevation = 8.dp,
    ) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 12.dp)) {
            Row(Modifier.padding(start = 20.dp, end = 6.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.ft_map_layers), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                IconButton(onClick = onClose) { Icon(Icons.Rounded.Close, stringResource(CR.string.cm_close)) }
            }
            LayerSwitch(Icons.Rounded.Route, stringResource(R.string.ft_map_layer_track), null, layers.track) { onLayers(layers.copy(track = it)) }
            LayerSwitch(Icons.Rounded.GridOn, stringResource(R.string.ft_map_layer_heat), null, layers.heat) { onLayers(layers.copy(heat = it)) }
            LayerSwitch(Icons.Rounded.Place, stringResource(R.string.ft_map_layer_finds), null, layers.finds) { onLayers(layers.copy(finds = it)) }
            LayerSwitch(Icons.Rounded.Map, stringResource(R.string.ft_map_layer_custom), null, layers.custom) { onLayers(layers.copy(custom = it)) }
            val lidarSubtitle = buildString {
                append(stringResource(R.string.ft_map_lidar_description))
                if (layers.lidar) {
                    append('\n')
                    append(lidarStatusText(lidarState))
                }
            }
            LayerSwitch(Icons.Rounded.Layers, stringResource(R.string.ft_map_lidar_layer), lidarSubtitle, layers.lidar) { onLayers(layers.copy(lidar = it)) }
            val satelliteSubtitle = buildString {
                append(stringResource(R.string.ft_map_satellite_description))
                if (layers.satellite) {
                    append('\n')
                    append(mapLayerStatusText(MapLayerKind.SATELLITE, satelliteState))
                }
            }
            LayerSwitch(Icons.Rounded.Layers, stringResource(R.string.ft_map_satellite_layer), satelliteSubtitle, layers.satellite) { onLayers(layers.copy(satellite = it)) }
            val terrainSubtitle = buildString {
                append(stringResource(R.string.ft_map_terrain_description))
                if (layers.terrain) {
                    append('\n')
                    append(mapLayerStatusText(MapLayerKind.TERRAIN, terrainState))
                }
            }
            LayerSwitch(Icons.Rounded.GridOn, stringResource(R.string.ft_map_terrain_layer), terrainSubtitle, layers.terrain) { onLayers(layers.copy(terrain = it)) }
            val touristSubtitle = buildString {
                append(stringResource(R.string.ft_map_tourist_description))
                if (layers.tourist) {
                    append('\n')
                    append(mapLayerStatusText(MapLayerKind.TOURIST, touristState))
                }
            }
            LayerSwitch(Icons.Rounded.TravelExplore, stringResource(R.string.ft_map_tourist_layer), touristSubtitle, layers.tourist) { onLayers(layers.copy(tourist = it)) }
            for (l in community.layers.asReversed()) {
                HorizontalDivider(Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
                CommunityLayerSection(l, communityActions, onLegend = { onClose(); communityActions.onPanel(Panel.LEGEND) })
            }
        }
    }
}

@Composable
private fun lidarStatusText(state: LidarLayerState): String = when {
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
private fun mapLayerStatusText(kind: MapLayerKind, state: MapLayerState): String {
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
internal fun LayerSwitch(icon: ImageVector, title: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    val glove = LocalGloveMode.current
    val localizedState = stringResource(if (checked) R.string.ft_map_layer_on else R.string.ft_map_layer_off)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = if (glove) 72.dp else 56.dp)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = 20.dp, vertical = 6.dp)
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
        // The row owns the single toggleable semantics node; the Switch is only its visual affordance.
        Switch(checked = checked, onCheckedChange = null)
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

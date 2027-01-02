package app.fieldtick.ui.map.layers

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Architecture
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Flare
import androidx.compose.material.icons.rounded.Forest
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.GridOn
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Landscape
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Park
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.Satellite
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.SquareFoot
import androidx.compose.material.icons.rounded.Terrain
import androidx.compose.material.icons.rounded.Texture
import androidx.compose.material.icons.rounded.ViewInAr
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Whatshot
import androidx.compose.material.icons.rounded.Hiking
import androidx.compose.material.icons.rounded.Public
import androidx.compose.ui.graphics.vector.ImageVector
import app.fieldtick.R
import app.fieldtick.map.layers.LayerEntry
import app.fieldtick.map.layers.LayerId
import app.fieldtick.map.layers.LayerPurpose
import app.fieldtick.map.layers.LayerStatus
import app.fieldtick.map.layers.LayerStyles

/** `:app` half of the layer catalogue: icons and string resources per layer id (the registry itself is in `:feature:map`). */
internal fun LayerId.icon(): ImageVector = when (this) {
    LayerId.BG_TOPO -> Icons.Rounded.Terrain
    LayerId.BG_STANDARD -> Icons.Rounded.Map
    LayerId.BG_SATELLITE -> Icons.Rounded.Satellite
    LayerId.BG_TOURIST -> Icons.Rounded.Hiking
    LayerId.BG_HISTORIC -> Icons.Rounded.History
    LayerId.RELIEF -> Icons.Rounded.GridOn
    LayerId.LIDAR -> Icons.Rounded.Layers
    LayerId.TERRAIN_3D -> Icons.Rounded.ViewInAr
    LayerId.GEOLOGY -> Icons.Rounded.Landscape
    LayerId.PROTECTED -> Icons.Rounded.Park
    LayerId.CADASTRE -> Icons.Rounded.SquareFoot
    LayerId.CONTOURS -> Icons.Rounded.Architecture
    LayerId.ZHAVA -> Icons.Rounded.Whatshot
    LayerId.SAFECAST -> Icons.Rounded.Public
    LayerId.BFS -> Icons.Rounded.Radar
    LayerId.TRACK -> Icons.Rounded.Route
    LayerId.FINDS -> Icons.Rounded.Place
    LayerId.SURVEY_HEAT -> Icons.Rounded.GridOn
    LayerId.HISTORY_HEAT -> Icons.Rounded.Whatshot
    LayerId.COVERAGE -> Icons.Rounded.Texture
    LayerId.GROUP -> Icons.Rounded.Groups
    LayerId.IMPORTED -> Icons.Rounded.Map
}

@StringRes
internal fun LayerId.titleRes(): Int = when (this) {
    LayerId.BG_TOPO -> R.string.ft_map_tile_topo
    LayerId.BG_STANDARD -> R.string.ft_map_tile_standard
    LayerId.BG_SATELLITE -> R.string.ft_map_tile_satellite
    LayerId.BG_TOURIST -> R.string.ft_map_tile_tourist
    LayerId.BG_HISTORIC -> R.string.ft_map_tile_historic
    LayerId.RELIEF -> R.string.ft_map_terrain_layer
    LayerId.LIDAR -> R.string.ft_map_lidar_row
    LayerId.TERRAIN_3D -> R.string.ft_map_layer_3d
    LayerId.GEOLOGY -> R.string.ft_geo_layer_title
    LayerId.PROTECTED -> R.string.ft_protected_layer_title
    LayerId.CADASTRE -> R.string.ft_cadastre_layer_title
    LayerId.CONTOURS -> R.string.ft_contours_layer_title
    // Community sources are proper names (not translated); the sheet takes them from the source info, these are the fallbacks.
    LayerId.ZHAVA -> R.string.ft_map_layer_zhava
    LayerId.SAFECAST -> R.string.ft_map_layer_safecast
    LayerId.BFS -> R.string.ft_map_layer_bfs
    LayerId.TRACK -> R.string.ft_map_chip_track
    LayerId.FINDS -> R.string.ft_map_chip_finds
    LayerId.SURVEY_HEAT -> R.string.ft_map_layer_heat
    LayerId.HISTORY_HEAT -> R.string.ft_map_chip_history
    LayerId.COVERAGE -> R.string.ft_map_chip_coverage
    LayerId.GROUP -> R.string.ft_map_layer_group
    LayerId.IMPORTED -> R.string.ft_map_section_imported
}

@StringRes
internal fun LayerPurpose.titleRes(): Int = when (this) {
    LayerPurpose.BACKGROUND -> R.string.ft_map_section_background
    LayerPurpose.TERRAIN -> R.string.ft_map_section_terrain
    LayerPurpose.GEOLOGY_RADIATION -> R.string.ft_map_group_geology
    LayerPurpose.NATURE_LAND -> R.string.ft_map_group_nature
    LayerPurpose.COMMUNITY -> R.string.ft_map_section_community
    LayerPurpose.MY_DATA -> R.string.ft_map_section_mydata
}

internal fun LayerPurpose.icon(): ImageVector = when (this) {
    LayerPurpose.BACKGROUND -> Icons.Rounded.Layers
    LayerPurpose.TERRAIN -> Icons.Rounded.Terrain
    LayerPurpose.GEOLOGY_RADIATION -> Icons.Rounded.Science
    LayerPurpose.NATURE_LAND -> Icons.Rounded.Forest
    LayerPurpose.COMMUNITY -> Icons.Rounded.Language
    LayerPurpose.MY_DATA -> Icons.Rounded.Place
}

@StringRes
internal fun styleNameRes(id: String): Int? = when (id) {
    LayerStyles.FIELD -> R.string.ft_map_style_field
    LayerStyles.PROSPECTING -> R.string.ft_map_style_prospecting
    LayerStyles.HISTORY -> R.string.ft_map_style_history
    LayerStyles.TERRAIN -> R.string.ft_map_style_terrain
    LayerStyles.RADIATION -> R.string.ft_map_style_radiation
    else -> null
}

internal fun styleIcon(id: String): ImageVector = when (id) {
    LayerStyles.FIELD -> Icons.Rounded.Explore
    LayerStyles.PROSPECTING -> Icons.Rounded.Radar
    LayerStyles.HISTORY -> Icons.Rounded.History
    LayerStyles.TERRAIN -> Icons.Rounded.Terrain
    LayerStyles.RADIATION -> Icons.Rounded.Flare
    else -> Icons.Rounded.Tune
}

/** The display name of a layer: community sources carry their own (proper) name, everything else is a string resource. */
@Composable
internal fun layerName(id: LayerId, communityNames: Map<LayerId, String>): String =
    communityNames[id] ?: stringResource(id.titleRes())

/** Why an entry that is on draws nothing here, in a few words; null when it shows. */
@Composable
internal fun LayerEntry.reasonText(communityNames: Map<LayerId, String>): String? {
    return when (status) {
        LayerStatus.ON_OUT_OF_ZOOM -> stringResource(R.string.ft_map_status_zoom_in, def.zoom.min)
        LayerStatus.ON_OUT_OF_COVERAGE ->
            stringResource(if (def.id == LayerId.BFS) R.string.ft_map_status_de_only else R.string.ft_map_status_no_coverage)
        LayerStatus.ON_COVERED ->
            stringResource(R.string.ft_map_status_covered, coveredBy?.let { layerName(it, communityNames) }.orEmpty())
        else -> null
    }
}

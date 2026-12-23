package app.fieldtick.ui.map

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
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
import app.fieldtick.zhava.ZhavaGraph
import app.fieldtick.zhava.ui.Panel
import app.fieldtick.zhava.ui.ZhavaActions
import app.fieldtick.zhava.ui.ZhavaFilterContent
import app.fieldtick.zhava.ui.ZhavaSearchField
import app.fieldtick.zhava.ui.ZhavaUiState
import app.fieldtick.zhava.ui.ZhavaViewModel
import app.fieldtick.zhava.R as ZR

/** Which overlays the Map tab draws (the Žhavá místa switch lives in its own persisted prefs). */
@Immutable
data class MapLayers(val track: Boolean = true, val heat: Boolean = true, val finds: Boolean = true)

internal val MapLayersSaver = androidx.compose.runtime.saveable.listSaver<MapLayers, Boolean>(
    save = { listOf(it.track, it.heat, it.finds) },
    restore = { MapLayers(it[0], it[1], it[2]) },
)

/** Activity-scoped Žhavá místa layer state (survives tab switches like the map itself). */
@Composable
internal fun zhavaViewModel(): ZhavaViewModel {
    val context = LocalContext.current.applicationContext
    val owner = LocalActivity.current as? ComponentActivity
    val factory = object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = ZhavaGraph.viewModel(context) as T
    }
    return if (owner != null) viewModel(viewModelStoreOwner = owner, factory = factory) else viewModel(factory = factory)
}

/**
 * "Map layers" sheet: the user's own overlays and the Žhavá místa community layer, with the
 * community filters right under its switch.
 */
@Composable
internal fun MapLayersSheet(
    layers: MapLayers,
    onLayers: (MapLayers) -> Unit,
    zhava: ZhavaUiState,
    zhavaActions: ZhavaActions,
    onZhavaEnabled: (Boolean) -> Unit,
    onClose: () -> Unit,
    maxHeight: Dp,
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
                IconButton(onClick = onClose) { Icon(Icons.Rounded.Close, stringResource(ZR.string.zm_close)) }
            }
            LayerSwitch(Icons.Rounded.Route, stringResource(R.string.ft_map_layer_track), null, layers.track) { onLayers(layers.copy(track = it)) }
            LayerSwitch(Icons.Rounded.GridOn, stringResource(R.string.ft_map_layer_heat), null, layers.heat) { onLayers(layers.copy(heat = it)) }
            LayerSwitch(Icons.Rounded.Place, stringResource(R.string.ft_map_layer_finds), null, layers.finds) { onLayers(layers.copy(finds = it)) }
            HorizontalDivider(Modifier.padding(horizontal = 20.dp, vertical = 6.dp))
            LayerSwitch(Icons.Rounded.Radar, stringResource(ZR.string.zm_title), stringResource(ZR.string.zm_layer_desc), zhava.enabled, onZhavaEnabled)
            if (zhava.enabled) {
                Row(Modifier.padding(horizontal = 12.dp)) {
                    TextButton(onClick = { onClose(); zhavaActions.onPanel(Panel.LEGEND) }) {
                        Icon(Icons.Rounded.Info, null, Modifier.size(18.dp)); Spacer(Modifier.size(6.dp))
                        Text(stringResource(ZR.string.zm_legend))
                    }
                }
                ZhavaFilterContent(zhava, zhavaActions, showTitle = false, scrollable = false)
            }
        }
    }
}

@Composable
private fun LayerSwitch(icon: ImageVector, title: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    val glove = LocalGloveMode.current
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = if (glove) 72.dp else 56.dp)
            .clickable { onChange(!checked) }
            .padding(horizontal = 20.dp, vertical = 6.dp)
            .semantics { stateDescription = if (checked) "on" else "off" },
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
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

/** Top-bar search of the Map tab while the Žhavá místa layer is on. */
@Composable
internal fun MapSearchBar(zhava: ZhavaUiState, actions: ZhavaActions, modifier: Modifier = Modifier) {
    val glove = LocalGloveMode.current
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shadowElevation = 6.dp,
        modifier = modifier.fillMaxWidth().heightIn(min = if (glove) 64.dp else 56.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 4.dp)) {
            IconButton(onClick = actions.onSearchClose, modifier = Modifier.size(if (glove) 56.dp else 48.dp)) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(ZR.string.zm_search_close))
            }
            ZhavaSearchField(zhava, actions, Modifier.weight(1f))
            IconButton(
                onClick = actions.onSearchSubmit,
                enabled = zhava.search.query.trim().length >= 2,
                modifier = Modifier.size(if (glove) 56.dp else 48.dp),
            ) { Icon(Icons.Rounded.Search, stringResource(ZR.string.zm_search_online)) }
        }
    }
}

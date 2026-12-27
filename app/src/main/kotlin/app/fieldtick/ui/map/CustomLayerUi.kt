package app.fieldtick.ui.map

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.fieldtick.R
import app.fieldtick.map.CustomPointInfo
import app.fieldtick.map.IndexingLayer
import java.util.Locale
import app.fieldtick.designsystem.FtTonalButton

/** Callout of a tapped custom-layer waypoint: its name, description, layer and coordinates. */
@Composable
internal fun CustomPointCallout(info: CustomPointInfo, onClose: () -> Unit, modifier: Modifier = Modifier, onNavigate: (() -> Unit)? = null, onShare: (() -> Unit)? = null) {
    Card(
        modifier = modifier,
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Row(Modifier.padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 4.dp), verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    info.name.ifBlank { stringResource(R.string.ft_map_custom_point_unnamed) },
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (info.description.isNotBlank()) {
                    Text(info.description, style = MaterialTheme.typography.bodyMedium, maxLines = 6, overflow = TextOverflow.Ellipsis)
                }
                val where = String.format(Locale.ROOT, "%.5f, %.5f", info.lat, info.lon)
                Text(
                    if (info.layerName.isBlank()) where else info.layerName + " · " + where,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (onNavigate != null) FtTonalButton(onClick = onNavigate) { Text(stringResource(R.string.ft_nav_to)) }
            if (onShare != null) IconButton(onClick = onShare) { Icon(Icons.Rounded.Share, stringResource(R.string.geo_share_cd)) }
            IconButton(onClick = onClose) { Icon(Icons.Rounded.Close, stringResource(R.string.ft_map_find_callout_close)) }
        }
    }
}

/** Progress of the one-time index build of big custom layers (shown instead of a blank map while it runs). */
@Composable
internal fun CustomIndexingCard(layers: List<IndexingLayer>, modifier: Modifier = Modifier) {
    if (layers.isEmpty()) return
    Card(
        modifier = modifier.semantics { liveRegion = LiveRegionMode.Polite },
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (layer in layers) {
                val percent = (layer.progress * 100).toInt().coerceIn(0, 100)
                Text(
                    stringResource(R.string.ft_map_custom_indexing, layer.name, percent),
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                LinearProgressIndicator(progress = { layer.progress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

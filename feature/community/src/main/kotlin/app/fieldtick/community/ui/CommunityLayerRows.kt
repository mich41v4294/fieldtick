package app.fieldtick.community.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import app.fieldtick.community.R
import app.fieldtick.designsystem.LocalGloveMode
import app.fieldtick.designsystem.FtTonalButton
import app.fieldtick.designsystem.ftAgoText

/**
 * One source in the Map tab's "Layers" sheet: switch (with the source's marker shape as its glyph),
 * one-line description, and while on: legend link, licence and the source's own filters.
 */
@Composable
fun CommunityLayerSection(layer: LayerState, actions: CommunityActions, onLegend: () -> Unit, nowMs: Long = System.currentTimeMillis()) {
    val info = layer.info
    val glove = LocalGloveMode.current
    val checked = layer.enabled
    val localizedState = stringResource(if (checked) R.string.cm_layer_on else R.string.cm_layer_off)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = if (glove) 72.dp else 56.dp)
            .toggleable(value = checked, role = Role.Switch, onValueChange = { actions.onEnabled(info.id, it) })
            .padding(horizontal = 20.dp, vertical = 6.dp)
            .semantics(mergeDescendants = true) {
                stateDescription = localizedState
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(shape = CircleShape, color = if (checked) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.size(40.dp)) {
            Box(contentAlignment = Alignment.Center) {
                val tint = if (checked) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
                Box(Modifier.size(20.dp).background(tint, info.pointShape.shape()))
            }
        }
        Spacer(Modifier.size(14.dp))
        Column(Modifier.weight(1f)) {
            Text(info.displayName, style = MaterialTheme.typography.titleMedium)
            Text(stringResource(info.texts.description), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        // The row owns the single toggleable semantics node; the Switch is only its visual affordance.
        Switch(checked = checked, onCheckedChange = null)
    }
    if (checked) {
        CommunityRefreshRow(layer, actions, nowMs)
        Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            FtTonalButton(onClick = onLegend) {
                Icon(Icons.Rounded.Info, null, Modifier.size(18.dp)); Spacer(Modifier.size(6.dp))
                Text(stringResource(R.string.cm_legend))
            }
            Spacer(Modifier.weight(1f))
            FtTonalButton(onClick = { actions.onOpenUrl(info.licence.url) }) {
                Text(stringResource(R.string.cm_licence, info.licence.name), style = MaterialTheme.typography.labelMedium, maxLines = 1)
            }
        }
        CommunityFilterContent(layer, actions, showTitle = false, scrollable = false)
    }
}

/**
 * "Updated 3 h ago" with a Refresh button. Refresh skips the 24 h cache age but stays polite (conditional request,
 * at most once a minute); a faster second tap just says "Updated just now".
 */
@Composable
internal fun CommunityRefreshRow(layer: LayerState, actions: CommunityActions, nowMs: Long) {
    val fetched = listOfNotNull(layer.status.fetchedAtMs, layer.areasFetchedAtMs).maxOrNull()
    val text = when {
        layer.refreshedJustNow -> stringResource(R.string.cm_updated_just_now)
        layer.status.loading -> stringResource(R.string.cm_loading)
        fetched != null -> stringResource(R.string.cm_updated, ftAgoText(fetched, nowMs))
        else -> null
    }
    val glove = LocalGloveMode.current
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text.orEmpty(),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
        )
        IconButton(onClick = actions.onRefresh, enabled = !layer.status.loading, modifier = Modifier.size(if (glove) 56.dp else 48.dp)) {
            Icon(Icons.Rounded.Refresh, contentDescription = stringResource(R.string.cm_refresh))
        }
    }
}

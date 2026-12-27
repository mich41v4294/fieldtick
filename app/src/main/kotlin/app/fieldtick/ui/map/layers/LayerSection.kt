package app.fieldtick.ui.map.layers

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.vector.ImageVector
import app.fieldtick.R
import app.fieldtick.designsystem.LocalGloveMode
import app.fieldtick.ui.map.LayerSwitch

/** String resource of a pinnable layer's name (the row title, the chip label and the pin description all use it). */
internal fun ProspectingLayer.labelRes(): Int = when (this) {
    ProspectingLayer.FINDS -> R.string.ft_map_chip_finds
    ProspectingLayer.TRACK -> R.string.ft_map_chip_track
    ProspectingLayer.SURVEY_HEAT -> R.string.ft_map_layer_heat
    ProspectingLayer.HISTORY_HEAT -> R.string.ft_map_chip_history
    ProspectingLayer.COVERAGE -> R.string.ft_map_chip_coverage
    ProspectingLayer.GROUP -> R.string.ft_map_layer_group
    ProspectingLayer.IMPORTED -> R.string.ft_map_section_imported
}

@Composable
internal fun ProspectingLayer.label(): String = stringResource(labelRes())

/**
 * A collapsible group of the Prospecting page: `Title  "2 of 4 on"  [chevron]`. The header is one button with the expanded state
 * spoken ("Expanded"); the summary moves under the title when the font is large (the row wraps instead of clipping).
 */
@Composable
internal fun LayerSection(
    title: String,
    summary: String?,
    expanded: Boolean,
    onExpanded: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val glove = LocalGloveMode.current
    val state = stringResource(if (expanded) R.string.ft_map_section_expanded else R.string.ft_map_section_collapsed)
    Column(modifier.animateContentSize()) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = if (glove) 64.dp else 56.dp)
                .clickable(role = Role.Button, onClickLabel = title) { onExpanded(!expanded) }
                .padding(horizontal = 20.dp, vertical = 6.dp)
                .semantics(mergeDescendants = true) {
                    heading()
                    stateDescription = state
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                if (summary != null) Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(
                if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        AnimatedVisibility(expanded) { Column(Modifier.fillMaxWidth()) { content() } }
    }
}

/** The "Adjust" link under a layer that is on: opens that layer's tuning options. */
@Composable
internal fun AdjustLink(layerName: String, open: Boolean, onToggle: () -> Unit, modifier: Modifier = Modifier) {
    val glove = LocalGloveMode.current
    val state = stringResource(if (open) R.string.ft_map_section_expanded else R.string.ft_map_section_collapsed)
    val label = stringResource(R.string.ft_map_adjust_for, layerName)
    Row(modifier.fillMaxWidth().padding(start = 62.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        TextButton(
            onClick = onToggle,
            modifier = Modifier.heightIn(min = if (glove) 56.dp else 48.dp).semantics { contentDescription = label; stateDescription = state },
        ) {
            Text(stringResource(R.string.ft_map_adjust))
            Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, Modifier.padding(start = 4.dp).size(18.dp))
        }
    }
}

/**
 * One switch row of a pinnable layer: the row is the single switch target; the pin is a separate 48 dp button after it (56 dp with
 * gloves) so a pin tap never flips the layer. [adjust], when given, shows behind an "Adjust" link while the layer is on.
 */
@Composable
internal fun PinnableLayerRow(
    layer: ProspectingLayer,
    icon: ImageVector,
    subtitle: String?,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    pinned: Boolean,
    onPin: (Boolean) -> Unit,
    title: String = layer.label(),
    adjust: (@Composable () -> Unit)? = null,
) {
    val name = layer.label()
    var adjusting by rememberSaveable(layer.id) { mutableStateOf(false) }
    LayerSwitch(icon, title, subtitle, checked, trailing = { PinButton(name, pinned, onPin) }, onChange = onChange)
    if (checked && adjust != null) {
        AdjustLink(name, adjusting, { adjusting = !adjusting })
        AnimatedVisibility(adjusting) { Column { adjust() } }
    }
}

@Composable
internal fun PinButton(layerName: String, pinned: Boolean, onPin: (Boolean) -> Unit) {
    val glove = LocalGloveMode.current
    val label = stringResource(if (pinned) R.string.ft_map_unpin else R.string.ft_map_pin, layerName)
    IconButton(onClick = { onPin(!pinned) }, modifier = Modifier.size(if (glove) 56.dp else 48.dp)) {
        Icon(
            if (pinned) Icons.Rounded.PushPin else Icons.Outlined.PushPin,
            contentDescription = label,
            tint = if (pinned) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
        )
    }
}

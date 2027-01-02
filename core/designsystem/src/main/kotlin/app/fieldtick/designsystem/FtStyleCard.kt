package app.fieldtick.designsystem

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * A preset card: a [title] with its [icon], a one-line [summary] ("Topo · 3 layers"), a row of small [layerIcons] (decorative;
 * the summary says the count) and, when the map differs from the preset, a [badge] ("+3 changes"). The selected card is filled and
 * outlined. The whole card is one selectable target; [selectedDescription] is the spoken state.
 */
@Composable
fun FtStyleCard(
    title: String,
    summary: String,
    icon: ImageVector,
    layerIcons: List<ImageVector>,
    selected: Boolean,
    selectedDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    badge: String? = null,
) {
    val glove = LocalGloveMode.current
    Surface(
        shape = MaterialTheme.shapes.extraLarge,
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        border = if (selected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
        modifier = modifier
            .heightIn(min = if (glove) FtSize.touchGlove else FtSize.touch)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .semantics(mergeDescendants = true) {
                contentDescription = listOfNotNull(title, summary, badge).joinToString(", ")
                if (selected) stateDescription = selectedDescription
            },
    ) {
        Column(Modifier.padding(FtSpacing.m), verticalArrangement = Arrangement.spacedBy(FtSpacing.xs)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(FtSpacing.s)) {
                Icon(icon, null, Modifier.size(FtSize.icon))
                Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            }
            Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (layerIcons.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(FtSpacing.s), verticalArrangement = Arrangement.spacedBy(FtSpacing.xs)) {
                    layerIcons.forEach { Icon(it, null, Modifier.size(FtSize.iconSmall), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
            if (badge != null) FtTag(badge, tone = FtTone.Warn, icon = null)
        }
    }
}

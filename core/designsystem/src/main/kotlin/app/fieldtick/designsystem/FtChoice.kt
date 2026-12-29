@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.designsystem

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ListItemShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * Single choice among a few options, rendered as an expressive connected button group
 * (shape-morphing toggle buttons) inside a list row.
 */
@Composable
fun <T> FtChoiceRow(
    title: String,
    options: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    label: @Composable (T) -> String,
    modifier: Modifier = Modifier,
    shapes: ListItemShapes = ftStandaloneShapes(),
    summary: String? = null,
    leading: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
) {
    SegmentedListItem(
        shapes = shapes,
        modifier = modifier.gloveRow(shapes),
        enabled = enabled,
        leadingContent = leading,
        verticalAlignment = Alignment.Top,
        content = {
            Column(Modifier.fillMaxWidth()) {
                Text(title)
                if (summary != null) {
                    Text(summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.size(FtSpacing.s))
                FtConnectedChoice(options, selected, onSelect, label, enabled = enabled)
            }
        },
    )
}

/** Connected toggle-button group for a single-select enum. */
@Composable
fun <T> FtConnectedChoice(
    options: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    label: @Composable (T) -> String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val glove = LocalGloveMode.current
    val sunlight = LocalSunlightMode.current
    val selectedIndex = options.indexOf(selected)
    // At large font sizes equal-width segments cut their labels ("Alar..."): the options wrap onto several lines instead.
    if (LocalDensity.current.fontScale > 1.15f) {
        androidx.compose.foundation.layout.FlowRow(
            modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(FtSpacing.s),
            verticalArrangement = Arrangement.spacedBy(FtSpacing.s),
        ) {
            options.forEach { option ->
                ToggleButton(
                    checked = option == selected,
                    onCheckedChange = { onSelect(option) },
                    enabled = enabled,
                    modifier = Modifier.heightIn(min = if (glove) 56.dp else 48.dp).semantics { role = Role.RadioButton },
                    border = if (sunlight) BorderStroke(2.dp, MaterialTheme.colorScheme.outline) else null,
                ) { Text(label(option), style = MaterialTheme.typography.labelLarge) }
            }
        }
        return
    }
    Row(
        modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
    ) {
        options.forEachIndexed { i, option ->
            val checked = option == selected
            val text = label(option)
            ToggleButton(
                checked = checked,
                onCheckedChange = { onSelect(option) },
                enabled = enabled,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = if (glove) 56.dp else 40.dp)
                    .semantics { role = Role.RadioButton },
                shapes = connectedToggleButtonShapes(index = i, count = options.size, selectedIndex = selectedIndex),
                // Sunlight mode paints every container white: an outline keeps the unselected segments visible.
                border = if (sunlight) BorderStroke(2.dp, MaterialTheme.colorScheme.outline) else null,
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
            ) {
                Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

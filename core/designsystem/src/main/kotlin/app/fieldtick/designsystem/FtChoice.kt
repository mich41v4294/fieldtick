@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.designsystem

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SelectableChipColors
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.graphics.Shape

/** From this font scale on, [FtSegmented] wraps its options onto several lines instead of cutting their labels. */
private const val SEGMENTED_WRAP_FONT_SCALE = 1.15f

/**
 * Single choice among a few options, drawn as an expressive connected toggle-button group whose selected segment
 * and its neighbours share round corners. Every option is a radio button for TalkBack. At large fonts the segments
 * wrap onto several lines instead of cutting ("Alar..."); glove mode makes them 56 dp tall, sunlight mode outlines
 * them. [label] is composable so it can use `stringResource`.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun <T> FtSegmented(
    options: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    label: @Composable (T) -> String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val glove = LocalGloveMode.current
    val sunlight = LocalSunlightMode.current
    val haptics = rememberFtHaptics()
    val selectedIndex = options.indexOf(selected)
    val outline = if (sunlight) BorderStroke(2.dp, MaterialTheme.colorScheme.outline) else null
    if (LocalDensity.current.fontScale > SEGMENTED_WRAP_FONT_SCALE) {
        FlowRow(
            modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(FtSpacing.s),
            verticalArrangement = Arrangement.spacedBy(FtSpacing.s),
        ) {
            options.forEach { option ->
                ToggleButton(
                    checked = option == selected,
                    onCheckedChange = { haptics.toggle(true); onSelect(option) },
                    enabled = enabled,
                    modifier = Modifier.heightIn(min = ftMinTouchTargetOf(glove)).semantics { role = Role.RadioButton },
                    border = outline,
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
            ToggleButton(
                checked = option == selected,
                onCheckedChange = { haptics.toggle(true); onSelect(option) },
                enabled = enabled,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = if (glove) FtSize.touchGlove else FtSize.compactButton)
                    .semantics { role = Role.RadioButton },
                shapes = connectedToggleButtonShapes(index = i, count = options.size, selectedIndex = selectedIndex),
                border = outline,
                contentPadding = PaddingValues(horizontal = FtSpacing.xs + FtSpacing.xxs, vertical = FtSpacing.s),
            ) {
                Text(label(option), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

private fun ftMinTouchTargetOf(glove: Boolean) = if (glove) FtSize.touchGlove else FtSize.touch

/**
 * Filter chip: a toggle that narrows a list ("with finds", a sort option). Same parameters as Material's
 * `FilterChip`; sunlight mode outlines selected chips too (a white selected chip on a white page would vanish).
 * Chips are controls, never status indicators: a read-only state uses `FtStatusChip`.
 */
@Composable
fun FtFilterChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    shape: Shape = FilterChipDefaults.shape,
    colors: SelectableChipColors = FilterChipDefaults.filterChipColors(),
    border: BorderStroke? = null,
    interactionSource: MutableInteractionSource? = null,
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = label,
        modifier = modifier,
        enabled = enabled,
        leadingIcon = leadingIcon,
        trailingIcon = trailingIcon,
        shape = shape,
        colors = colors,
        border = if (LocalSunlightMode.current) BorderStroke(2.dp, MaterialTheme.colorScheme.outline) else border ?: FilterChipDefaults.filterChipBorder(enabled, selected),
        interactionSource = interactionSource,
    )
}

@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.designsystem

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ChipColors
import androidx.compose.material3.ChipElevation
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.ListItemShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.SelectableChipColors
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
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp

/** From this font scale on, [FtSegmented] wraps its options onto several lines instead of cutting their labels. */
private const val SEGMENTED_WRAP_FONT_SCALE = 1.15f

/**
 * Single choice among a few options, drawn as an expressive connected toggle-button group whose selected segment
 * and its neighbours share round corners. Every option is a radio button for TalkBack. At large fonts the segments
 * wrap onto several lines instead of cutting ("Alar..."); glove mode makes them 56 dp tall, sunlight mode outlines
 * them. [label] is composable so it can use `stringResource`; [optionIcon] optionally draws an icon before each
 * option's label (a wizard step picker, a view switch with picture symbols). Set [compact] for a trailing header
 * slot (an `FtSectionHeader` `trailing`, a card header): the group then wraps its content instead of filling the
 * width, the segments keep their natural width, and the enclosing flow wraps the whole group when it does not fit.
 * At large fonts both forms wrap their options instead of ellipsising their labels.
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
    optionIcon: (@Composable (T) -> Unit)? = null,
    compact: Boolean = false,
) {
    val glove = LocalGloveMode.current
    val haptics = rememberFtHaptics()
    val selectedIndex = options.indexOf(selected)
    val outline = ftSunlightBorder()
    if (LocalDensity.current.fontScale > SEGMENTED_WRAP_FONT_SCALE) {
        FlowRow(
            if (compact) modifier else modifier.fillMaxWidth(),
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
                ) {
                    if (optionIcon == null) {
                        Text(label(option), style = MaterialTheme.typography.labelLarge)
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(FtSpacing.xs)) {
                            optionIcon(option)
                            Text(label(option), style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
        }
        return
    }
    Row(
        if (compact) modifier else modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
    ) {
        options.forEachIndexed { i, option ->
            ToggleButton(
                checked = option == selected,
                onCheckedChange = { haptics.toggle(true); onSelect(option) },
                enabled = enabled,
                modifier = (if (compact) Modifier else Modifier.weight(1f))
                    .heightIn(min = if (glove) FtSize.touchGlove else FtSize.compactButton)
                    .semantics { role = Role.RadioButton },
                shapes = connectedToggleButtonShapes(index = i, count = options.size, selectedIndex = selectedIndex),
                border = outline,
                contentPadding = PaddingValues(horizontal = FtSpacing.xs + FtSpacing.xxs, vertical = FtSpacing.s),
            ) {
                if (optionIcon == null) {
                    Text(label(option), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(FtSpacing.xs)) {
                        optionIcon(option)
                        Text(label(option), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}

/**
 * Settings row with a title (and optional summary) above an [FtSegmented] group: the single-choice counterpart of
 * the other list rows. Use [FtSegmented] directly outside lists.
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
                FtSegmented(options, selected, onSelect, label, enabled = enabled)
            }
        },
    )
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
        border = ftSunlightBorder() ?: border ?: FilterChipDefaults.filterChipBorder(enabled, selected),
        interactionSource = interactionSource,
    )
}

/**
 * Action chip: a compact button that does something ("Open in Maps", "Calibrate now", a point's links),
 * usually with a leading icon. Same parameters as Material's `AssistChip`; sunlight mode outlines it so a
 * flat chip does not melt into a white map. A chip that only reports a state (never tapped, or tapped
 * nowhere) is not a control: use `FtStatusChip` or `FtTag` for that.
 */
@Composable
fun FtActionChip(
    onClick: () -> Unit,
    label: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    shape: Shape = AssistChipDefaults.shape,
    colors: ChipColors = AssistChipDefaults.assistChipColors(),
    elevation: ChipElevation? = AssistChipDefaults.assistChipElevation(),
    border: BorderStroke? = AssistChipDefaults.assistChipBorder(enabled),
    interactionSource: MutableInteractionSource? = null,
) {
    AssistChip(
        onClick = onClick,
        label = label,
        modifier = modifier,
        enabled = enabled,
        leadingIcon = leadingIcon,
        trailingIcon = trailingIcon,
        shape = shape,
        colors = colors,
        elevation = elevation,
        border = ftSunlightBorder() ?: border,
        interactionSource = interactionSource,
    )
}

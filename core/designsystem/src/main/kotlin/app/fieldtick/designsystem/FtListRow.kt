@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.designsystem

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemColors
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.ListItemShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.contentColorFor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

// ---------------------------------------------------------------------------------------------
// Row variants on SegmentedListItem. Pass the `shapes` handed out by FtRowGroup (or
// ftStandaloneShapes() for a lone row). Glove mode makes every row at least 72 dp tall.
// ---------------------------------------------------------------------------------------------

private val GloveRowMinHeight = 72.dp

@Composable
internal fun Modifier.gloveRow(shapes: ListItemShapes): Modifier {
    // Sunlight paints every container white: outline each row so the segments stay visible.
    val framed = if (LocalSunlightMode.current) border(2.dp, MaterialTheme.colorScheme.outline, shapes.shape) else this
    return if (LocalGloveMode.current) framed.heightIn(min = GloveRowMinHeight) else framed
}

/** Leading icon for a row: plain, 24 dp, decorative. */
@Composable
fun FtRowIcon(icon: androidx.compose.ui.graphics.vector.ImageVector, tint: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(24.dp))
}

/** Expressive leading icon on a tinted Material shape (a 40 dp badge), used on hub lists and onboarding pages. Decorative. */
@Composable
fun FtShapeIcon(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    shape: androidx.compose.ui.graphics.Shape,
    container: Color,
    content: Color = contentColorFor(container),
) {
    Surface(shape = shape, color = container, contentColor = content, modifier = Modifier.size(40.dp)) {
        Box(contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(22.dp))
        }
    }
}

/**
 * Line count of a row's supporting text. Rows with a title and two or more supporting lines (three-line items) put their
 * leading icon and trailing control at the top, as Material 3 list guidance says; one- and two-line rows stay centred.
 */
@Stable
class FtRowLines {
    var lines by mutableIntStateOf(1)
    val alignment: Alignment.Vertical get() = if (lines >= 2) Alignment.Top else Alignment.CenterVertically
}

@Composable
fun rememberFtRowLines(): FtRowLines = remember { FtRowLines() }

/** Supporting text that reports its line count to [tracker]. */
@Composable
fun FtTrackedText(text: String, tracker: FtRowLines, modifier: Modifier = Modifier) {
    Text(text, modifier = modifier, onTextLayout = { tracker.lines = it.lineCount })
}

@Composable
private fun SupportingOrNull(text: String?, tracker: FtRowLines): (@Composable () -> Unit)? = text?.let { { FtTrackedText(it, tracker) } }

/**
 * Navigates somewhere. Optional trailing value or badge and a chevron.
 *
 * The list item measures [trailing] first and gives the title what is left, so keep it short (a number, a word). Anything
 * that can be long once translated or at a large font scale, such as a status chip, goes in [below]: it sits under the
 * summary at the full text width and wraps there instead of squeezing the title.
 */
@Composable
fun FtNavRow(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shapes: ListItemShapes = ftStandaloneShapes(),
    summary: String? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
    showChevron: Boolean = true,
    below: (@Composable () -> Unit)? = null,
) {
    val rowLines = rememberFtRowLines()
    SegmentedListItem(
        onClick = onClick,
        shapes = shapes,
        modifier = modifier.gloveRow(shapes),
        enabled = enabled,
        leadingContent = leading,
        // Title, summary and the content below make a three-line item: icon and chevron go to the top.
        verticalAlignment = if (below != null) Alignment.Top else rowLines.alignment,
        trailingContent = if (trailing != null || showChevron) {
            {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    trailing?.invoke()
                    if (showChevron) Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null)
                }
            }
        } else null,
        supportingContent = if (below != null) {
            {
                Column {
                    if (summary != null) FtTrackedText(summary, rowLines)
                    below()
                }
            }
        } else SupportingOrNull(summary, rowLines),
    ) { Text(title) }
}

/** A row whose trailing value opens an editor (dialog or sheet). */
@Composable
fun FtValueRow(
    title: String,
    value: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shapes: ListItemShapes = ftStandaloneShapes(),
    summary: String? = null,
    leading: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
    error: String? = null,
) {
    val rowLines = rememberFtRowLines()
    SegmentedListItem(
        onClick = onClick,
        shapes = shapes,
        modifier = modifier.gloveRow(shapes),
        enabled = enabled,
        leadingContent = leading,
        verticalAlignment = rowLines.alignment,
        trailingContent = {
            Text(
                value,
                style = MaterialTheme.typography.labelLargeEmphasized,
                color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            )
        },
        supportingContent = if (summary != null || error != null) {
            {
                Column {
                    if (summary != null) FtTrackedText(summary, rowLines)
                    if (error != null) Text(error, color = MaterialTheme.colorScheme.error)
                }
            }
        } else null,
    ) { Text(title) }
}

/** A labelled switch; the whole row toggles. */
@Composable
fun FtSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    shapes: ListItemShapes = ftStandaloneShapes(),
    summary: String? = null,
    leading: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
) {
    val rowLines = rememberFtRowLines()
    val haptics = rememberFtHaptics()
    SegmentedListItem(
        checked = checked,
        onCheckedChange = { on -> haptics.toggle(on); onCheckedChange(on) },
        shapes = shapes,
        modifier = modifier.gloveRow(shapes),
        enabled = enabled,
        leadingContent = leading,
        verticalAlignment = rowLines.alignment,
        trailingContent = {
            FtSwitch(
                checked = checked,
                onCheckedChange = null,
                enabled = enabled,
                thumbContent = if (checked) {
                    { Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                } else null,
            )
        },
        supportingContent = SupportingOrNull(summary, rowLines),
        colors = neutralToggleColors(),
    ) { Text(title) }
}

/** One option of a single-choice list: radio button, whole row selects. */
@Composable
fun FtRadioRow(
    title: String,
    selected: Boolean,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier,
    shapes: ListItemShapes = ftStandaloneShapes(),
    summary: String? = null,
    enabled: Boolean = true,
) {
    val rowLines = rememberFtRowLines()
    val haptics = rememberFtHaptics()
    SegmentedListItem(
        selected = selected,
        onClick = { haptics.toggle(true); onSelect() },
        shapes = shapes,
        modifier = modifier.gloveRow(shapes).semantics { role = Role.RadioButton },
        enabled = enabled,
        leadingContent = { FtRadioButton(selected = selected, onClick = null, enabled = enabled) },
        verticalAlignment = rowLines.alignment,
        supportingContent = SupportingOrNull(summary, rowLines),
        colors = neutralToggleColors(),
    ) { Text(title) }
}

/** A labelled checkbox; the whole row toggles. */
@Composable
fun FtCheckboxRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    shapes: ListItemShapes = ftStandaloneShapes(),
    summary: String? = null,
    leading: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
) {
    val rowLines = rememberFtRowLines()
    val haptics = rememberFtHaptics()
    SegmentedListItem(
        checked = checked,
        onCheckedChange = { on -> haptics.toggle(on); onCheckedChange(on) },
        shapes = shapes,
        modifier = modifier.gloveRow(shapes).semantics { role = Role.Checkbox },
        enabled = enabled,
        leadingContent = leading,
        verticalAlignment = rowLines.alignment,
        trailingContent = { FtCheckbox(checked = checked, onCheckedChange = null, enabled = enabled) },
        supportingContent = SupportingOrNull(summary, rowLines),
        colors = neutralToggleColors(),
    ) { Text(title) }
}

/** Static content inside a group (no click). */
@Composable
fun FtContentRow(
    modifier: Modifier = Modifier,
    shapes: ListItemShapes = ftStandaloneShapes(),
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    supporting: (@Composable () -> Unit)? = null,
    title: @Composable () -> Unit,
) {
    SegmentedListItem(
        shapes = shapes,
        modifier = modifier.gloveRow(shapes),
        leadingContent = leading,
        trailingContent = trailing,
        supportingContent = supporting,
        content = title,
    )
}

/**
 * A row of a sheet or card that ends in one or more action buttons (save, share, ...): [leading] badge, [title],
 * optional [supporting] lines and [actions]. Unlike [FtContentRow] the text never gets only what the buttons leave:
 * from a font scale of [StackActionsAtFontScale] the [actions] move below the text (end-aligned) and the title and
 * supporting lines use the full width.
 */
@Composable
fun FtActionRow(
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null,
    supporting: (@Composable () -> Unit)? = null,
    actions: @Composable () -> Unit,
    title: @Composable () -> Unit,
) {
    val stacked = LocalDensity.current.fontScale >= StackActionsAtFontScale
    Row(
        modifier.fillMaxWidth().padding(horizontal = FtSpacing.l, vertical = FtSpacing.s),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FtSpacing.m),
    ) {
        leading?.invoke()
        if (stacked) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(FtSpacing.xs)) {
                ActionRowText(title, supporting)
                Row(Modifier.align(Alignment.End), verticalAlignment = Alignment.CenterVertically) { actions() }
            }
        } else {
            Box(Modifier.weight(1f)) { ActionRowText(title, supporting) }
            Row(verticalAlignment = Alignment.CenterVertically) { actions() }
        }
    }
}

@Composable
private fun ActionRowText(title: @Composable () -> Unit, supporting: (@Composable () -> Unit)?) {
    Column {
        ProvideTextStyle(MaterialTheme.typography.titleSmall) { title() }
        if (supporting != null) {
            ProvideTextStyle(MaterialTheme.typography.bodySmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)) { supporting() }
        }
    }
}

/** Font scale from which [FtActionRow] puts its actions under the text. */
const val StackActionsAtFontScale = 1.5f

/** Toggle rows keep the normal container when checked; the switch or radio already shows the state. */
@Composable
private fun neutralToggleColors(): ListItemColors {
    val base = ListItemDefaults.segmentedColors()
    return ListItemDefaults.segmentedColors(
        selectedContainerColor = base.containerColor,
        selectedContentColor = base.contentColor,
        selectedLeadingContentColor = base.leadingContentColor,
        selectedTrailingContentColor = base.trailingContentColor,
        selectedSupportingContentColor = base.supportingContentColor,
        selectedOverlineContentColor = base.overlineContentColor,
    )
}

/**
 * Slider with a live value label that updates while dragging. The value is committed through
 * [onValueChangeFinished] only (persisted settings should not be written on every drag frame);
 * [onValueChange] fires on every frame with the snapped value so coupled sliders (a linked pair, a
 * ladder) can follow live, and must feed back into [value].
 */
@Composable
fun FtSliderRow(
    title: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChangeFinished: (Float) -> Unit,
    valueLabel: (Float) -> String,
    modifier: Modifier = Modifier,
    shapes: ListItemShapes = ftStandaloneShapes(),
    steps: Int = 0,
    summary: String? = null,
    leading: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
    error: String? = null,
    /** Limits the thumb while dragging (e.g. keep above a paired threshold), so what you see is what is committed. */
    coerce: (Float) -> Float = { it },
    onValueChange: ((Float) -> Unit)? = null,
    below: (@Composable ColumnScope.(current: Float) -> Unit)? = null,
) {
    var current by remember(value) { mutableFloatStateOf(value) }
    SegmentedListItem(
        shapes = shapes,
        modifier = modifier.gloveRow(shapes),
        enabled = enabled,
        leadingContent = leading,
        verticalAlignment = Alignment.Top,
        content = {
            Column(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(title, modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(FtSpacing.s))
                    Text(
                        valueLabel(current),
                        style = MaterialTheme.typography.labelLargeEmphasized,
                        color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    )
                }
                if (summary != null) {
                    Text(summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                FtSlider(
                    value = current,
                    onValueChange = { next ->
                        current = next
                        onValueChange?.invoke(next)
                    },
                    onValueChangeFinished = { onValueChangeFinished(current) },
                    valueRange = valueRange,
                    steps = steps,
                    enabled = enabled,
                    modifier = Modifier.fillMaxWidth(),
                    description = title,
                    valueDescription = valueLabel(current),
                    coerce = coerce,
                )
                if (error != null) Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                below?.invoke(this, current)
            }
        },
    )
}

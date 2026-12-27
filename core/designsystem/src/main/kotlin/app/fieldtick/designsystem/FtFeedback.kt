@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.designsystem

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Inbox
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroup
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp

// ---------------------------------------------------------------------------------------------
// Hero value
// ---------------------------------------------------------------------------------------------

/** A number with its unit on a shared baseline, announced as one phrase ("0.12 microsieverts per hour"-style text comes from the caller's [description]). */
@Composable
fun FtHeroValue(
    value: String,
    modifier: Modifier = Modifier,
    unit: String? = null,
    valueStyle: TextStyle = MaterialTheme.typography.displayMediumEmphasized,
    unitStyle: TextStyle = MaterialTheme.typography.titleMedium,
    color: androidx.compose.ui.graphics.Color = androidx.compose.ui.graphics.Color.Unspecified,
    description: String? = null,
) {
    if (unit != null && androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.15f) {
        // Large fonts: three tiles across a row cannot hold "value unit" side by side, so the unit wraps to its own line
        // instead of being clipped.
        @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
        androidx.compose.foundation.layout.FlowRow(
            modifier.semantics(mergeDescendants = true) { if (description != null) contentDescription = description },
            horizontalArrangement = Arrangement.spacedBy(FtSpacing.xs + 2.dp),
            itemVerticalAlignment = Alignment.Bottom,
        ) {
            Text(value, style = valueStyle, color = color, maxLines = 1)
            Text(unit, style = unitStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    Row(
        modifier.semantics(mergeDescendants = true) { if (description != null) contentDescription = description },
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(FtSpacing.xs + 2.dp),
    ) {
        Text(value, style = valueStyle, color = color, maxLines = 1, modifier = Modifier.alignByBaseline())
        if (unit != null) {
            Text(
                unit, style = unitStyle, maxLines = 1, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.alignByBaseline(),
            )
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Loading
// ---------------------------------------------------------------------------------------------

/**
 * The expressive morphing loading indicator. Freezes (determinate, half way) when the user turned
 * animations off. Announces "Loading" to TalkBack unless [description] says otherwise.
 */
@Composable
fun FtLoadingIndicator(
    modifier: Modifier = Modifier,
    size: androidx.compose.ui.unit.Dp = 48.dp,
    description: String = stringResource(R.string.ft_ds_loading),
    contained: Boolean = false,
) {
    val reduce = rememberReduceMotion()
    val m = modifier.size(size).semantics { contentDescription = description }
    when {
        contained && reduce -> ContainedLoadingIndicator(progress = { 0.5f }, modifier = m)
        contained -> ContainedLoadingIndicator(modifier = m)
        reduce -> LoadingIndicator(progress = { 0.5f }, modifier = m)
        else -> LoadingIndicator(modifier = m)
    }
}

/** A centred loading indicator with an optional line of text under it, filling the available space. */
@Composable
fun FtLoadingBox(modifier: Modifier = Modifier, message: String? = null) {
    Column(
        modifier.fillMaxWidth().padding(FtSpacing.xl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(FtSpacing.l, Alignment.CenterVertically),
    ) {
        FtLoadingIndicator(contained = true, size = 56.dp)
        if (message != null) {
            Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        }
    }
}

/** Wavy linear progress; null [progress] is indeterminate. The wave stops when animations are off. */
@Composable
fun FtProgressBar(modifier: Modifier = Modifier, progress: (() -> Float)? = null) {
    val reduce = rememberReduceMotion()
    val m = modifier.fillMaxWidth()
    val amplitude: (Float) -> Float = { if (reduce) 0f else 1f }
    if (progress != null) LinearWavyProgressIndicator(progress = progress, modifier = m, amplitude = amplitude)
    else LinearWavyProgressIndicator(modifier = m, amplitude = if (reduce) 0f else 1f)
}

// ---------------------------------------------------------------------------------------------
// Buttons
// ---------------------------------------------------------------------------------------------

/** Emphasis of a button in an [FtButtonRow]. */
enum class FtButtonKind { Filled, Tonal, Outlined, Text }

/** One action of an [FtButtonRow]. */
data class FtAction(
    val label: String,
    val onClick: () -> Unit,
    val kind: FtButtonKind = FtButtonKind.Tonal,
    val icon: ImageVector? = null,
    val enabled: Boolean = true,
)

/**
 * Related actions in an expressive [ButtonGroup]: buttons that squash their neighbours while pressed
 * and spill into an overflow menu when they do not fit (large fonts, narrow screens).
 */
@Composable
fun FtButtonRow(actions: List<FtAction>, modifier: Modifier = Modifier) {
    ButtonGroup(
        overflowIndicator = { menuState ->
            IconButton(onClick = { if (menuState.isShowing) menuState.dismiss() else menuState.show() }) {
                Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.ft_ds_more_actions))
            }
        },
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween.coerceAtLeast(FtSpacing.s)),
    ) {
        actions.forEach { action ->
            customItem(
                buttonGroupContent = {
                    val source = remember { MutableInteractionSource() }
                    val m = Modifier.animateWidth(source)
                    val content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {
                        if (action.icon != null) {
                            Icon(action.icon, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                            androidx.compose.foundation.layout.Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                        }
                        Text(action.label, maxLines = 1)
                    }
                    when (action.kind) {
                        FtButtonKind.Filled -> Button(action.onClick, m, enabled = action.enabled, interactionSource = source, content = content)
                        FtButtonKind.Tonal -> FilledTonalButton(action.onClick, m, enabled = action.enabled, interactionSource = source, content = content)
                        FtButtonKind.Outlined -> OutlinedButton(action.onClick, m, enabled = action.enabled, interactionSource = source, content = content)
                        FtButtonKind.Text -> FilledTonalButton(action.onClick, m, enabled = action.enabled, interactionSource = source, content = content)
                    }
                },
                menuContent = { state ->
                    DropdownMenuItem(
                        text = { Text(action.label) },
                        enabled = action.enabled,
                        onClick = { action.onClick(); state.dismiss() },
                    )
                },
            )
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Banner and empty state
// ---------------------------------------------------------------------------------------------

/** A secondary (outlined pill) action of an [FtBanner], shown left of the primary one. */
class FtBannerAction(val label: String, val onClick: () -> Unit)

/**
 * Inline message with an optional action and dismiss button. Errors are announced to TalkBack as
 * they appear. Use for state that needs attention while the user stays on the screen; use a snackbar
 * for transient confirmation.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FtBanner(
    message: String,
    modifier: Modifier = Modifier,
    tone: FtTone = FtTone.Neutral,
    title: String? = null,
    icon: ImageVector = ftToneIcon(tone),
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    secondaryActions: List<FtBannerAction> = emptyList(),
    onDismiss: (() -> Unit)? = null,
) {
    val colors = ftToneColors(tone)
    Surface(
        modifier = modifier.fillMaxWidth().then(
            if (tone == FtTone.Error || tone == FtTone.Warn) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier,
        ),
        shape = MaterialTheme.shapes.large,
        color = colors.container,
        contentColor = colors.content,
        border = ftSunlightBorder(),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
            // Leading icon and dismiss button are centred on the first text line (20 dp line height).
            Icon(
                icon, contentDescription = null, tint = colors.accent,
                modifier = Modifier.padding(start = FtSpacing.l, top = FtSpacing.m).size(20.dp),
            )
            Column(
                Modifier.weight(1f).padding(start = FtSpacing.m, end = FtSpacing.s, top = FtSpacing.m, bottom = FtSpacing.m),
                verticalArrangement = Arrangement.spacedBy(FtSpacing.xs),
            ) {
                if (title != null) Text(title, style = MaterialTheme.typography.titleSmallEmphasized)
                Text(message, style = MaterialTheme.typography.bodyMedium)
                if ((actionLabel != null && onAction != null) || secondaryActions.isNotEmpty()) {
                    // Pill buttons in the banner's own on-container colours (contrast checked by FtButtonDefaultsContrastTest);
                    // they wrap to a second row instead of overflowing the card.
                    FlowRow(
                        Modifier.fillMaxWidth().padding(top = FtSpacing.xs),
                        horizontalArrangement = Arrangement.spacedBy(FtSpacing.s, Alignment.End),
                        verticalArrangement = Arrangement.spacedBy(FtSpacing.xs),
                    ) {
                        secondaryActions.forEach { a ->
                            FtOnContainerOutlinedButton(
                                onClick = a.onClick, container = colors.container, onContainer = colors.content,
                            ) { Text(a.label, fontWeight = FontWeight.Medium) }
                        }
                        if (actionLabel != null && onAction != null) {
                            FtOnContainerButton(onClick = onAction, container = colors.container, onContainer = colors.content) {
                                Text(actionLabel, fontWeight = FontWeight.Medium)
                            }
                        }
                    }
                }
            }
            if (onDismiss != null) {
                IconButton(onClick = onDismiss, modifier = Modifier.padding(top = FtSpacing.xs, end = FtSpacing.xs).size(40.dp)) {
                    Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.ft_ds_dismiss), modifier = Modifier.size(20.dp))
                }
            }
        }
    }
}

/** Stacks banners with the standard 8 dp gap. */
@Composable
fun FtBannerStack(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(FtSpacing.s), content = content)
}

/**
 * Empty state: an expressive-shape illustration, a title, one line of help and at most one primary
 * action. Say what to do next, not what is missing ("Record your first walk").
 */
@Composable
fun FtEmptyState(
    title: String,
    modifier: Modifier = Modifier,
    message: String? = null,
    icon: ImageVector = Icons.Rounded.Inbox,
    shape: Shape = MaterialShapes.Cookie9Sided.toShape(),
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = FtSpacing.xl, vertical = FtSpacing.xxl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(FtSpacing.m),
    ) {
        Surface(shape = shape, color = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer, modifier = Modifier.size(112.dp)) {
            Box(contentAlignment = Alignment.Center) { Icon(icon, contentDescription = null, modifier = Modifier.size(48.dp)) }
        }
        Text(title, style = MaterialTheme.typography.titleLargeEmphasized, textAlign = TextAlign.Center)
        if (message != null) {
            Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        }
        if (actionLabel != null && onAction != null) {
            Button(onClick = onAction, modifier = Modifier.padding(top = FtSpacing.s)) { Text(actionLabel) }
        }
    }
}

/**
 * Shared caution shown wherever counts per second are the primary or selected unit: cps is a
 * relative value that depends on the detector, so it must not be compared between detectors.
 */
@Composable
fun ftCpsCompareNote(): String = stringResource(R.string.ft_ds_cps_compare_note)

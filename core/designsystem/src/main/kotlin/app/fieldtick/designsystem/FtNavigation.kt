@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.designsystem

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.FloatingToolbarColors
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonColors
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.VerticalFloatingToolbar
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Past this font scale the labels of a fixed (non-scrollable) tab row stop growing. */
private const val FIXED_TABS_MAX_FONT_SCALE = 1.3f

/** One tab of an [FtTabRow]. [testTag]-style tags are added by the caller through [modifier]. */
data class FtTab(
    val label: String,
    val icon: ImageVector? = null,
    val modifier: Modifier = Modifier,
)

/**
 * Tabs of a screen: a primary tab row with single-line labels. [scrollable] keeps every tab reachable on a narrow
 * screen or at a large font (the selected tab scrolls into view); a fixed row shares the width, so its labels are
 * capped at 1.3x font scale (a clipped label is worse than a slightly smaller one). Glove mode makes tabs at least
 * 64 dp tall. The selected tab stays actionable so keyboard and switch access behave like touch.
 */
@Composable
fun FtTabRow(
    tabs: List<FtTab>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    scrollable: Boolean = false,
    containerColor: Color = TabRowContainerColor,
) {
    val glove = LocalGloveMode.current
    val content: @Composable () -> Unit = {
        tabs.forEachIndexed { index, tab ->
            val selected = index == selectedIndex
            Tab(
                selected = selected,
                onClick = { onSelect(index) },
                modifier = tab.modifier.let { if (scrollable) it.heightIn(min = if (glove) 64.dp else 56.dp) else if (glove) it.heightIn(min = 64.dp) else it },
                text = {
                    val label: @Composable () -> Unit = {
                        Text(
                            tab.label,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            fontWeight = if (scrollable) (if (selected) FontWeight.SemiBold else FontWeight.Normal) else null,
                        )
                    }
                    if (scrollable) label() else FtCapFontScale(FIXED_TABS_MAX_FONT_SCALE, label)
                },
                icon = tab.icon?.let { icon -> { Icon(icon, contentDescription = null, modifier = Modifier.size(FtSize.iconSmall)) } },
            )
        }
    }
    if (scrollable) {
        PrimaryScrollableTabRow(selectedTabIndex = selectedIndex, modifier = modifier, containerColor = containerColor, edgePadding = 0.dp, tabs = content)
    } else {
        PrimaryTabRow(selectedTabIndex = selectedIndex, modifier = modifier, containerColor = containerColor, tabs = content)
    }
}

private val TabRowContainerColor: Color
    @Composable get() = MaterialTheme.colorScheme.surface

/**
 * Floating action button: an extended one with a text label, or an icon-only one. [collapseAtFontScale] turns the
 * extended button into an icon-only one (the label becomes its content description) from that font scale on, so
 * tall stacked buttons do not cover the content at large fonts; leave it `null` to keep the label always.
 */
@Composable
fun FtFab(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    extended: Boolean = true,
    collapseAtFontScale: Float? = null,
) {
    val collapsed = !extended || (collapseAtFontScale != null && LocalDensity.current.fontScale >= collapseAtFontScale)
    if (collapsed) {
        FloatingActionButton(onClick = onClick, modifier = modifier) { Icon(icon, contentDescription = label) }
    } else {
        ExtendedFloatingActionButton(
            onClick = onClick,
            icon = { Icon(icon, contentDescription = null) },
            text = { Text(label, maxLines = 1) },
            modifier = modifier,
        )
    }
}

/** Where an icon button's tooltip opens relative to the button. */
enum class FtTooltipSide { Above, Below, Start, End }

/**
 * Icon button whose accessible name is mandatory: [label] is the content description of the icon (and the tooltip
 * text when [tooltip] is on), so no icon-only control can ship without a name. Use [content] for a button that
 * draws more than one icon (a badge); the icon inside must then be decorative (`contentDescription = null`).
 */
@Composable
fun FtIconButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = Color.Unspecified,
    colors: IconButtonColors = IconButtonDefaults.iconButtonColors(),
    tooltip: Boolean = false,
    tooltipSide: FtTooltipSide = FtTooltipSide.Above,
) {
    FtIconButton(label, onClick, modifier, enabled, colors, tooltip, tooltipSide) {
        Icon(icon, contentDescription = null, tint = tint)
    }
}

@Composable
fun FtIconButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: IconButtonColors = IconButtonDefaults.iconButtonColors(),
    tooltip: Boolean = false,
    tooltipSide: FtTooltipSide = FtTooltipSide.Above,
    content: @Composable () -> Unit,
) {
    val button: @Composable () -> Unit = {
        IconButton(onClick = onClick, modifier = modifier.semantics { contentDescription = label }, enabled = enabled, colors = colors, content = content)
    }
    if (tooltip) {
        TooltipBox(
            positionProvider = TooltipDefaults.rememberTooltipPositionProvider(
                when (tooltipSide) {
                    FtTooltipSide.Above -> TooltipAnchorPosition.Above
                    FtTooltipSide.Below -> TooltipAnchorPosition.Below
                    FtTooltipSide.Start -> TooltipAnchorPosition.Start
                    FtTooltipSide.End -> TooltipAnchorPosition.End
                },
            ),
            tooltip = { PlainTooltip { Text(label) } },
            state = rememberTooltipState(),
            content = button,
        )
    } else {
        button()
    }
}

/**
 * Floating toolbar: the toolbar colours of the app in one place. [vibrant] picks the saturated scheme (primary
 * container) over the standard one; sunlight mode always uses surface colours with a 2 dp outline, because tonal
 * containers all turn white there. [fab] is the toolbar's emphasised action.
 */
@Composable
fun FtFloatingToolbar(
    vertical: Boolean,
    modifier: Modifier = Modifier,
    vibrant: Boolean = false,
    fab: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val sunlight = LocalSunlightMode.current
    val scheme = MaterialTheme.colorScheme
    val colors: FloatingToolbarColors = when {
        sunlight -> FloatingToolbarDefaults.standardFloatingToolbarColors(
            toolbarContainerColor = scheme.surface, toolbarContentColor = scheme.onSurface,
            fabContainerColor = scheme.onSurface, fabContentColor = scheme.surface,
        )
        vibrant -> FloatingToolbarDefaults.vibrantFloatingToolbarColors()
        else -> FloatingToolbarDefaults.standardFloatingToolbarColors()
    }
    val sunlightBorder = ftSunlightBorder()
    val framed = modifier.let { if (sunlightBorder != null) it.border(sunlightBorder, FloatingToolbarDefaults.ContainerShape) else it }
    if (vertical) {
        if (fab != null) VerticalFloatingToolbar(expanded = true, floatingActionButton = fab, modifier = framed, colors = colors) { content() }
        else VerticalFloatingToolbar(expanded = true, modifier = framed, colors = colors) { content() }
    } else {
        if (fab != null) HorizontalFloatingToolbar(expanded = true, floatingActionButton = fab, modifier = framed, colors = colors) { content() }
        else HorizontalFloatingToolbar(expanded = true, modifier = framed, colors = colors) { content() }
    }
}

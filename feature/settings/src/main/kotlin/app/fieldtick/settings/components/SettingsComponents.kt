@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.settings.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItemColors
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.ListItemShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MediumFlexibleTopAppBar
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.contentColorFor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.LocalSunlightMode
import app.fieldtick.designsystem.connectedToggleButtonShapes
import app.fieldtick.settings.R
import kotlinx.coroutines.delay

// ---------------------------------------------------------------------------------------------
// Scaffold
// ---------------------------------------------------------------------------------------------

/**
 * Common settings page: an expressive flexible top app bar that collapses on scroll, and a
 * lazy column of grouped rows.
 */
@Composable
fun SettingsScaffold(
    title: String,
    onBack: (() -> Unit)?,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    actions: @Composable () -> Unit = {},
    listState: LazyListState = rememberLazyListState(),
    bottomBar: @Composable () -> Unit = {},
    /** False on the Settings root: a search result's "show this row" request is for the page it opens, not for the list that issued it. */
    searchFocus: Boolean = true,
    content: LazyListScope.() -> Unit,
) {
    val focusScope = rememberSearchFocusScope(searchFocus, listState)
    androidx.compose.runtime.CompositionLocalProvider(LocalSearchFocus provides focusScope) {
    // Landscape phones: the large collapsing bar would eat most of the height, so use a pinned small bar.
    val compactHeight = LocalConfiguration.current.screenHeightDp < 480
    val scroll = if (compactHeight) TopAppBarDefaults.pinnedScrollBehavior() else TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = modifier.nestedScroll(scroll.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        topBar = {
            if (compactHeight) {
                TopAppBar(
                    title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() }) },
                    navigationIcon = {
                        if (onBack != null) {
                            IconButton(onClick = onBack) {
                                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.action_back))
                            }
                        }
                    },
                    actions = { actions() },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                        scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                    ),
                    scrollBehavior = scroll,
                )
            } else MediumFlexibleTopAppBar(
                title = { Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading(); contentDescription = title }) },
                subtitle = subtitle?.let { { Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis) } },
                navigationIcon = {
                    if (onBack != null) {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.action_back))
                        }
                    }
                },
                actions = { actions() },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
                scrollBehavior = scroll,
            )
        },
        bottomBar = bottomBar,
    ) { padding ->
        // Tablets and unfolded phones: a centred column of readable width instead of rows stretched across the screen.
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                state = listState,
                modifier = Modifier.widthIn(max = 720.dp).fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = padding.calculateTopPadding() + 4.dp,
                    bottom = padding.calculateBottomPadding() + 24.dp,
                ),
            ) {
                content()
                item(key = "__nav_bar_spacer") { Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars)) }
            }
        }
    }
    }
}

/**
 * The search request this page should act on (null: none, or this page ignores it). Rows are grouped into one lazy item per
 * section, so the row is found by scrolling item by item until one composes a row with the wanted title; a page without
 * that row gives up after the last item and drops the request.
 */
@Composable
private fun rememberSearchFocusScope(enabled: Boolean, listState: LazyListState): SearchFocusScope? {
    val pending by SettingsSearchFocus.pending.collectAsState()
    val request = pending?.takeIf { enabled && SettingsSearchFocus.isFresh(it) }
    val scope = remember(request) { request?.let { SearchFocusScope(it) } }
    LaunchedEffect(scope) {
        if (scope == null) return@LaunchedEffect
        delay(120) // the first frame of the page
        var i = 0
        while (!scope.placed && i < listState.layoutInfo.totalItemsCount) {
            if (i > 0) listState.scrollToItem(i)
            delay(90)
            i++
        }
        if (!scope.placed) {
            scope.finish() // this page has no such row (a page, a header, or a screen of another module)
            listState.scrollToItem(0)
        }
    }
    return scope
}

// ---------------------------------------------------------------------------------------------
// Groups and headers
// ---------------------------------------------------------------------------------------------

@Composable
fun SectionHeader(text: String, modifier: Modifier = Modifier) =
    app.fieldtick.designsystem.FtSectionHeader(text, modifier)

/** Collects the rows of a [SettingsGroup] so each can get its segmented (top/middle/bottom) shape. */
class GroupScope internal constructor() {
    internal val rows = mutableListOf<@Composable (ListItemShapes) -> Unit>()

    fun row(content: @Composable (shapes: ListItemShapes) -> Unit) {
        rows += content
    }
}

/**
 * A run of expressive segmented list items: rounded group corners, small gaps between rows.
 * Use plain Kotlin `if` inside [build] to show rows conditionally.
 */
@Composable
fun SettingsGroup(
    modifier: Modifier = Modifier,
    header: String? = null,
    footer: String? = null,
    build: GroupScope.() -> Unit,
) {
    val scope = GroupScope().apply(build)
    Column(modifier.fillMaxWidth()) {
        if (header != null) SectionHeader(header) else Spacer(Modifier.size(16.dp))
        Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
            scope.rows.forEachIndexed { i, row ->
                row(unifiedSegmentedShapes(index = i, count = scope.rows.size))
            }
        }
        if (footer != null) {
            Text(
                footer,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
            )
        }
    }
}

/**
 * Keeps the segmented outer corners, but uses the same geometry in every interaction state.
 * Material's default selected/pressed shapes are fully rounded and would otherwise make a selected
 * middle row look like a different, standalone card.
 */
@Composable
private fun unifiedSegmentedShapes(index: Int, count: Int): ListItemShapes {
    val shapes = ListItemDefaults.segmentedShapes(index = index, count = count)
    val shape = shapes.shape
    return shapes.copy(
        selectedShape = shape,
        pressedShape = shape,
        focusedShape = shape,
        hoveredShape = shape,
        draggedShape = shape,
    )
}

/** Adds a [SettingsGroup] as a lazy item. */
fun LazyListScope.group(
    key: String,
    header: (@Composable () -> String)? = null,
    footer: (@Composable () -> String)? = null,
    build: GroupScope.() -> Unit,
) {
    item(key = key) {
        SettingsGroup(header = header?.invoke(), footer = footer?.invoke(), build = build)
    }
}

private val gloveRowMinHeight = 72.dp

@Composable
private fun Modifier.gloveRow(): Modifier =
    if (LocalGloveMode.current) this.heightIn(min = gloveRowMinHeight) else this

// ---------------------------------------------------------------------------------------------
// Icons
// ---------------------------------------------------------------------------------------------

/** Plain leading icon for sub-screen rows. */
@Composable
fun RowIcon(icon: ImageVector, tint: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(24.dp))
}

/** Expressive leading icon on a tinted Material shape, used on the top-level settings list. */
@Composable
fun ShapeIcon(icon: ImageVector, shape: Shape, container: Color, content: Color = contentColorFor(container)) {
    Surface(shape = shape, color = container, contentColor = content, modifier = Modifier.size(40.dp)) {
        Box(contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(22.dp))
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Rows
// ---------------------------------------------------------------------------------------------

@Composable
private fun Supporting(text: String?, tracker: app.fieldtick.designsystem.FtRowLines) {
    if (text != null) app.fieldtick.designsystem.FtTrackedText(text, tracker)
}

/** Navigates somewhere. Optional trailing value / badge. */
@Composable
fun NavRow(
    shapes: ListItemShapes,
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    summary: String? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
    showChevron: Boolean = true,
) {
    val rowLines = app.fieldtick.designsystem.rememberFtRowLines()
    SegmentedListItem(
        onClick = onClick,
        shapes = shapes,
        modifier = modifier.gloveRow().searchTarget(title),
        enabled = enabled,
        leadingContent = leading,
        verticalAlignment = rowLines.alignment,
        trailingContent = if (trailing != null || showChevron) {
            {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    trailing?.invoke()
                    if (showChevron) Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null)
                }
            }
        } else null,
        supportingContent = summary?.let { { Supporting(it, rowLines) } },
    ) { Text(title) }
}

/** A row whose trailing value opens an editor (dialog). */
@Composable
fun ValueRow(
    shapes: ListItemShapes,
    title: String,
    value: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    summary: String? = null,
    leading: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
    error: String? = null,
) {
    val rowLines = app.fieldtick.designsystem.rememberFtRowLines()
    SegmentedListItem(
        onClick = onClick,
        shapes = shapes,
        modifier = modifier.gloveRow().searchTarget(title),
        enabled = enabled,
        leadingContent = leading,
        verticalAlignment = rowLines.alignment,
        trailingContent = {
            Text(
                value,
                style = MaterialTheme.typography.labelLarge,
                color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            )
        },
        supportingContent = if (summary != null || error != null) {
            {
                Column {
                    if (summary != null) app.fieldtick.designsystem.FtTrackedText(summary, rowLines)
                    if (error != null) Text(error, color = MaterialTheme.colorScheme.error)
                }
            }
        } else null,
    ) { Text(title) }
}

/** A labelled switch; the whole row toggles. */
@Composable
fun SwitchRow(
    shapes: ListItemShapes,
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    summary: String? = null,
    leading: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
) {
    val rowLines = app.fieldtick.designsystem.rememberFtRowLines()
    SegmentedListItem(
        checked = checked,
        onCheckedChange = onCheckedChange,
        shapes = shapes,
        modifier = modifier.gloveRow().searchTarget(title),
        enabled = enabled,
        leadingContent = leading,
        verticalAlignment = rowLines.alignment,
        trailingContent = {
            Switch(
                checked = checked,
                onCheckedChange = null,
                enabled = enabled,
                thumbContent = if (checked) {
                    { Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                } else null,
            )
        },
        supportingContent = summary?.let { { Supporting(it, rowLines) } },
        colors = neutralToggleColors(),
    ) { Text(title) }
}

/** Toggle rows keep the normal container when checked; the switch already shows the state. */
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

/** Above this many steps the stop dots get too dense; snap a continuous slider instead. */
private const val MAX_VISIBLE_STEPS = 12

private fun snapTo(value: Float, range: ClosedFloatingPointRange<Float>, steps: Int): Float {
    if (steps <= 0) return value
    val stepSize = (range.endInclusive - range.start) / (steps + 1)
    return (range.start + kotlin.math.round((value - range.start) / stepSize) * stepSize).coerceIn(range)
}

/** Static content inside a group (no click). */
@Composable
fun ContentRow(
    shapes: ListItemShapes,
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    supporting: (@Composable () -> Unit)? = null,
    title: @Composable () -> Unit,
) {
    SegmentedListItem(
        shapes = shapes,
        modifier = modifier.gloveRow(),
        leadingContent = leading,
        trailingContent = trailing,
        supportingContent = supporting,
        content = title,
    )
}

/**
 * Slider with a live value label. The value is committed through [onValueChangeFinished] only
 * (persisted settings shouldn't be written on every drag frame), while [onValueChange] is optional.
 */
@Composable
fun SliderRow(
    shapes: ListItemShapes,
    title: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChangeFinished: (Float) -> Unit,
    valueLabel: (Float) -> String,
    modifier: Modifier = Modifier,
    steps: Int = 0,
    summary: String? = null,
    leading: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
    error: String? = null,
    /** Limits the thumb while dragging (e.g. keep above a paired threshold), so what you see is what is committed. */
    coerce: (Float) -> Float = { it },
    /**
     * Called on every drag frame with the snapped value, so a parent that couples this slider to others
     * (a linked pair, a ladder) can update them live. It must feed back into [value]; nothing is persisted here.
     */
    onValueChange: ((Float) -> Unit)? = null,
    below: (@Composable ColumnScope.(current: Float) -> Unit)? = null,
) {
    var current by remember(value) { mutableFloatStateOf(value) }
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    SegmentedListItem(
        shapes = shapes,
        modifier = modifier.gloveRow().searchTarget(title),
        enabled = enabled,
        leadingContent = leading,
        verticalAlignment = Alignment.Top,
        content = {
            Column(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(title, modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        valueLabel(current),
                        style = MaterialTheme.typography.labelLarge,
                        color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    )
                }
                if (summary != null) {
                    Text(
                        summary,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Slider(
                    value = current,
                    onValueChange = {
                        val next = coerce(snapTo(it, valueRange, steps))
                        // Too many stops to draw: tick by hand when the thumb moves onto a new one (the slider does it itself otherwise).
                        if (next != current && steps > MAX_VISIBLE_STEPS) {
                            haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.SegmentFrequentTick)
                        }
                        current = next
                        onValueChange?.invoke(next)
                    },
                    onValueChangeFinished = { onValueChangeFinished(current) },
                    valueRange = valueRange,
                    steps = if (steps > MAX_VISIBLE_STEPS) 0 else steps,
                    enabled = enabled,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = title; stateDescription = valueLabel(current) },
                )
                if (error != null) {
                    Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                below?.invoke(this, current)
            }
        },
    )
}

/**
 * Single choice among a few options, rendered as an expressive connected button group
 * (shape-morphing toggle buttons).
 */
@Composable
fun <T> ChoiceRow(
    shapes: ListItemShapes,
    title: String,
    options: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    label: @Composable (T) -> String,
    modifier: Modifier = Modifier,
    summary: String? = null,
    leading: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
) {
    SegmentedListItem(
        shapes = shapes,
        modifier = modifier.gloveRow().searchTarget(title),
        enabled = enabled,
        leadingContent = leading,
        verticalAlignment = Alignment.Top,
        content = {
            Column(Modifier.fillMaxWidth()) {
                Text(title)
                if (summary != null) {
                    Text(summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.size(8.dp))
                ConnectedChoice(options, selected, onSelect, label, enabled = enabled)
            }
        },
    )
}

/** Connected toggle-button group for a single-select enum. */
@Composable
fun <T> ConnectedChoice(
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
    // At large font sizes equal-width segments cut their labels ("Alar…"): the options wrap onto several lines instead.
    if (androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.15f) {
        androidx.compose.foundation.layout.FlowRow(
            modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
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

/** A full-width block inside the list (cards, buttons) with the standard spacing. */
fun LazyListScope.block(key: String, topPadding: Boolean = true, content: @Composable () -> Unit) {
    item(key = key) {
        Box(Modifier.fillMaxWidth().padding(top = if (topPadding) 12.dp else 0.dp)) { content() }
    }
}

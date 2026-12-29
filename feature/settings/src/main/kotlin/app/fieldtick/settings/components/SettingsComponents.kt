@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.settings.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ListItemShapes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.FtChoiceRow
import app.fieldtick.designsystem.FtContentRow
import app.fieldtick.designsystem.FtNavRow
import app.fieldtick.designsystem.FtRowGroup
import app.fieldtick.designsystem.FtSliderRow
import app.fieldtick.designsystem.FtSwitchRow
import app.fieldtick.designsystem.FtValueRow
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
    app.fieldtick.designsystem.FtScreenScaffold(
        title = title,
        modifier = modifier,
        onBack = onBack,
        subtitle = subtitle,
        actions = { actions() },
        bottomBar = bottomBar,
        titleMaxLines = 2, // page titles can be a long user-chosen name
        contentMaxWidth = 720.dp, // tablets and unfolded phones: a centred column of readable width
    ) { padding ->
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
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
 * A run of expressive segmented list items ([FtRowGroup]); a group without a header keeps a 16 dp lead-in so groups stay apart.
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
        if (header == null) Spacer(Modifier.size(16.dp))
        FtRowGroup(header = header, supporting = footer) { scope.rows.forEach { row(it) } }
    }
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

// ---------------------------------------------------------------------------------------------
// Icons
// ---------------------------------------------------------------------------------------------

// ---------------------------------------------------------------------------------------------
// Rows: thin settings wrappers over the design-system rows. They take `shapes` first (the group DSL hands it out) and mark
// the row as a possible search target; all look and behaviour lives in FtListRow.kt / FtChoice.kt.
// ---------------------------------------------------------------------------------------------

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
) = FtNavRow(
    title, onClick, modifier.searchTarget(title), shapes, summary, leading, trailing, enabled, showChevron,
)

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
) = FtValueRow(title, value, onClick, modifier.searchTarget(title), shapes, summary, leading, enabled, error)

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
) = FtSwitchRow(title, checked, onCheckedChange, modifier.searchTarget(title), shapes, summary, leading, enabled)

/** Static content inside a group (no click). */
@Composable
fun ContentRow(
    shapes: ListItemShapes,
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    supporting: (@Composable () -> Unit)? = null,
    title: @Composable () -> Unit,
) = FtContentRow(modifier, shapes, leading, trailing, supporting, title)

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
    /** Called on every drag frame with the snapped value, so a parent that couples this slider to others can update them live. */
    onValueChange: ((Float) -> Unit)? = null,
    below: (@Composable ColumnScope.(current: Float) -> Unit)? = null,
) = FtSliderRow(
    title, value, valueRange, onValueChangeFinished, valueLabel, modifier.searchTarget(title), shapes, steps, summary, leading,
    enabled, error, coerce, onValueChange, below,
)

/** Single choice among a few options as a connected button group. */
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
) = FtChoiceRow(title, options, selected, onSelect, label, modifier.searchTarget(title), shapes, summary, leading, enabled)

/** A full-width block inside the list (cards, buttons) with the standard spacing. */
fun LazyListScope.block(key: String, topPadding: Boolean = true, content: @Composable () -> Unit) {
    item(key = key) {
        Box(Modifier.fillMaxWidth().padding(top = if (topPadding) 12.dp else 0.dp)) { content() }
    }
}

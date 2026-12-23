package app.fieldtick.zhava.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.NearMe
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.Thermostat
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.VerticalFloatingToolbar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.LocalGloveMode
import app.fieldtick.designsystem.LocalSunlightMode
import app.fieldtick.map.Attribution
import app.fieldtick.map.BaseMap
import app.fieldtick.map.LatLon
import app.fieldtick.map.MapViewport
import app.fieldtick.map.ui.AttributionBar
import app.fieldtick.map.ui.SurveyMapController
import app.fieldtick.map.ui.rememberSurveyMapController
import app.fieldtick.zhava.R
import app.fieldtick.zhava.data.LoadError
import app.fieldtick.zhava.data.NearbyItem
import app.fieldtick.zhava.data.ZhavaColors
import app.fieldtick.zhava.data.ZhavaFilter
import app.fieldtick.zhava.data.ZhavaKind
import app.fieldtick.zhava.data.ZhavaRouteSummary
import app.fieldtick.zhava.data.ZhavaUrls
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/** Callbacks of the Žhavá místa layer UI (sheets, status row, search results) hosted by the Map tab. */
class ZhavaActions(
    val onBack: () -> Unit = {},
    val onRefresh: () -> Unit = {},
    val onFilter: (ZhavaFilter) -> Unit = {},
    val onResetFilters: () -> Unit = {},
    val onPanel: (Panel) -> Unit = {},
    val onPointClick: (Long) -> Unit = {},
    val onStationClick: (Long) -> Unit = {},
    val onRouteClick: (ZhavaRouteSummary) -> Unit = {},
    val onNearbyClick: (NearbyItem) -> Unit = {},
    val onCloseSelection: () -> Unit = {},
    val onRetryDetail: () -> Unit = {},
    val onSearchOpen: () -> Unit = {},
    val onSearchQuery: (String) -> Unit = {},
    val onSearchSubmit: () -> Unit = {},
    val onSearchClose: () -> Unit = {},
    val onSearchRow: (SearchRow) -> Unit = {},
    val onNavigate: (lat: Double, lon: Double, name: String) -> Unit = { _, _, _ -> },
    val onOpenUrl: (String) -> Unit = {},
    val onOpenOwnFind: ((String) -> Unit)? = null,
    val onDismissIntro: () -> Unit = {},
    val onDismissEmpty: () -> Unit = {},
)

/** Credit for the community data, shown next to the base-map attribution. */
val ZHAVA_ATTRIBUTION = Attribution("Data © Žhavá místa (zhavamista.cz) contributors, CC BY-NC", ZhavaUrls.SITE)

/** Rounded top sheet with a drag-handle look, scrollable content, optional close button. */
@Composable
internal fun SheetCard(maxHeight: Dp, onClose: (() -> Unit)?, content: @Composable () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp).heightIn(max = maxHeight),
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 2.dp,
        shadowElevation = 8.dp,
    ) {
        Box {
            Column(Modifier.fillMaxWidth()) {
                Box(Modifier.fillMaxWidth().padding(top = 10.dp), contentAlignment = Alignment.Center) {
                    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.size(width = 36.dp, height = 4.dp)) {}
                }
                content()
            }
            if (onClose != null) {
                IconButton(onClick = onClose, modifier = Modifier.align(Alignment.TopEnd).padding(6.dp)) {
                    Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.zm_close))
                }
            }
        }
    }
}

@Composable
fun ZhavaStatusRow(state: ZhavaUiState, actions: ZhavaActions, nowMs: Long, modifier: Modifier = Modifier) {
    val sunlight = LocalSunlightMode.current
    val chipHeight = if (LocalGloveMode.current) 56.dp else 40.dp
    val st = state.status
    Row(modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = if (sunlight) 1f else 0.94f),
            shadowElevation = 2.dp,
            onClick = actions.onRefresh,
            modifier = Modifier.heightIn(min = chipHeight),
        ) {
            Row(Modifier.padding(start = 12.dp, end = 14.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                when {
                    st.loading -> LoadingDot()
                    st.error == LoadError.OFFLINE || st.error == LoadError.THROTTLED || st.error == LoadError.SERVER ->
                        Icon(Icons.Rounded.CloudOff, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.error)
                    else -> Icon(Icons.Rounded.Refresh, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                }
                Spacer(Modifier.width(6.dp))
                val count = pluralStringResource(R.plurals.zm_places_count, state.points.size, state.points.size)
                val ageText = st.fetchedAtMs?.let { ago(it, nowMs) }
                val text = when {
                    st.loading && st.fetchedAtMs == null -> stringResource(R.string.zm_status_loading)
                    st.error != null && ageText != null -> stringResource(R.string.zm_status_offline_cached, count, ageText)
                    st.error != null -> stringResource(R.string.zm_status_offline)
                    ageText != null && st.fromCache -> stringResource(R.string.zm_status_cached, count, ageText)
                    ageText != null -> stringResource(R.string.zm_status_fresh, count)
                    else -> count
                }
                Text(text, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (state.filter.showRoutes) {
            val r = state.routes
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = if (sunlight) 1f else 0.94f),
                shadowElevation = 2.dp,
                onClick = { actions.onPanel(Panel.ROUTES) },
                modifier = Modifier.heightIn(min = chipHeight),
            ) {
                Row(Modifier.padding(horizontal = 14.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (r.loading) LoadingDot() else Icon(Icons.Rounded.Route, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        when {
                            r.needZoom -> stringResource(R.string.zm_routes_zoom_in)
                            else -> pluralStringResource(R.plurals.zm_routes_here, r.items.size, r.items.size)
                        },
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                    )
                }
            }
        }
        val nearOn = state.panel == Panel.NEAR_ME
        Surface(
            shape = CircleShape,
            color = if (nearOn) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = if (sunlight) 1f else 0.94f),
            contentColor = if (nearOn) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onTertiaryContainer,
            shadowElevation = 2.dp,
            onClick = { actions.onPanel(Panel.NEAR_ME) },
            modifier = Modifier.heightIn(min = chipHeight).widthIn(min = chipHeight),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.NearMe, stringResource(R.string.zm_near_me), Modifier.size(20.dp))
            }
        }
    }
}

/** Search field for the Map tab's top bar (local suggestions while typing, server search on submit). */
@Composable
fun ZhavaSearchField(state: ZhavaUiState, actions: ZhavaActions, modifier: Modifier = Modifier) {
    val focus = remember { FocusRequester() }
    val inPreview = LocalInspectionMode.current
    TextField(
        value = state.search.query,
        onValueChange = actions.onSearchQuery,
        placeholder = { Text(stringResource(R.string.zm_search_hint), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { actions.onSearchSubmit() }),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = Color.Transparent,
            unfocusedContainerColor = Color.Transparent,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
        ),
        modifier = modifier.focusRequester(focus),
    )
    if (!inPreview) LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
}

/**
 * The layer's bottom sheet for the Map tab: intro, detail of the selection, near-me, routes in view,
 * legend, or the "couldn't load" state. Draws nothing when there is nothing to show.
 */
@Composable
fun ZhavaSheet(
    state: ZhavaUiState,
    colors: ZhavaColors,
    nowMs: Long,
    actions: ZhavaActions,
    maxHeight: Dp,
    modifier: Modifier = Modifier,
) {
    val content: SheetContent = when {
        state.search.active -> SheetContent.None
        state.showIntro -> SheetContent.Intro
        state.selection != null -> SheetContent.Detail
        state.status.empty && state.allPoints.isEmpty() && !state.emptyDismissed -> SheetContent.Empty
        state.panel == Panel.NEAR_ME -> SheetContent.NearMe
        state.panel == Panel.LEGEND -> SheetContent.Legend
        state.panel == Panel.ROUTES -> SheetContent.Routes
        state.panel == Panel.FILTERS -> SheetContent.Filters
        else -> SheetContent.None
    }
    AnimatedContent(
        targetState = content,
        transitionSpec = {
            (slideInVertically(tween(260)) { it / 3 } + fadeIn(tween(200))) togetherWith
                (slideOutVertically(tween(180)) { it / 3 } + fadeOut(tween(150)))
        },
        modifier = modifier,
        label = "zhava-sheet",
    ) { c ->
        when (c) {
            SheetContent.None -> Spacer(Modifier.size(0.dp))
            SheetContent.Intro -> SheetCard(maxHeight, onClose = actions.onDismissIntro) { IntroContent(actions) }
            SheetContent.Detail -> state.selection?.let { sel ->
                SheetCard(maxHeight, onClose = actions.onCloseSelection) { DetailContent(sel, state, colors, nowMs, actions) }
            } ?: Spacer(Modifier.size(0.dp))
            SheetContent.Empty -> SheetCard(maxHeight, onClose = actions.onDismissEmpty) { EmptyContent(state.status.error, actions) }
            SheetContent.NearMe -> SheetCard(maxHeight, onClose = { actions.onPanel(Panel.NONE) }) { NearMeContent(state, colors, actions) }
            SheetContent.Legend -> SheetCard(maxHeight, onClose = { actions.onPanel(Panel.NONE) }) { LegendContent(colors) }
            SheetContent.Routes -> SheetCard(maxHeight, onClose = { actions.onPanel(Panel.NONE) }) { RoutesContent(state, colors, nowMs, actions) }
            SheetContent.Filters -> SheetCard(maxHeight, onClose = { actions.onPanel(Panel.NONE) }) { ZhavaFilterContent(state, actions) }
        }
    }
}

private enum class SheetContent { None, Intro, Detail, Empty, NearMe, Legend, Routes, Filters }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun LoadingDot() {
    if (LocalInspectionMode.current) {
        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primary, modifier = Modifier.size(12.dp)) {}
    } else {
        LoadingIndicator(Modifier.size(20.dp))
    }
}

@Composable
fun ZhavaSearchResults(state: ZhavaUiState, colors: ZhavaColors, actions: ZhavaActions, modifier: Modifier = Modifier) {
    val s = state.search
    Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerLow, shadowElevation = 6.dp, modifier = modifier.fillMaxWidth()) {
        LazyColumn(contentPadding = PaddingValues(vertical = 8.dp)) {
            if (s.query.trim().length < 2) {
                item { Hint(stringResource(R.string.zm_search_type_more)) }
            } else {
                if (s.local.isNotEmpty()) {
                    item { SectionLabel(stringResource(R.string.zm_search_local)) }
                    items(s.local, key = { "l${it.kind}${it.id}" }) { row -> SearchRowItem(row, colors) { actions.onSearchRow(row) } }
                }
                item { HorizontalDivider(Modifier.padding(vertical = 4.dp)) }
                when (val r = s.remote) {
                    null -> item {
                        TextButton(onClick = actions.onSearchSubmit, modifier = Modifier.padding(horizontal = 12.dp)) {
                            Icon(Icons.Rounded.Search, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.zm_search_online_for, s.query.trim()))
                        }
                    }
                    Remote.Loading -> item { Hint(stringResource(R.string.zm_loading)) }
                    is Remote.Failed -> item { Hint(errorText(r.error)) }
                    is Remote.Ready -> {
                        val f = state.filter
                        val rows = ZhavaViewModel.searchRows(r.value.data, state.allPoints).distinctBy { it.kind to it.id }.filter {
                            when (it.kind) {
                                ZhavaKind.POINT -> f.showPoints
                                ZhavaKind.ROUTE -> f.showRoutes
                                ZhavaKind.STATION -> f.showStations
                                ZhavaKind.SPECTRUM -> f.showSpectra
                                else -> true
                            }
                        }
                        item { SectionLabel(stringResource(R.string.zm_search_online_results)) }
                        if (rows.isEmpty()) item { Hint(stringResource(R.string.zm_search_nothing)) }
                        items(rows, key = { "r${it.kind}${it.id}" }) { row -> SearchRowItem(row, colors) { actions.onSearchRow(row) } }
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchRowItem(row: SearchRow, colors: ZhavaColors, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        KindIcon(row.kind, row.microSvH, colors)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(row.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(kindLabel(row.kind), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        row.microSvH?.let {
            Text("${ZhavaFormat.dose(it)} µSv/h", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** Community places are diamonds, stations rounded squares (own finds are round): same as on the map. */
internal val DiamondShape = androidx.compose.foundation.shape.GenericShape { size, _ ->
    moveTo(size.width / 2f, 0f)
    lineTo(size.width, size.height / 2f)
    lineTo(size.width / 2f, size.height)
    lineTo(0f, size.height / 2f)
    close()
}

@Composable
internal fun KindIcon(kind: ZhavaKind, microSvH: Double?, colors: ZhavaColors) {
    val bg = if (microSvH != null) Color(colors.argb(microSvH)) else MaterialTheme.colorScheme.secondaryContainer
    val fg = if (microSvH != null) Color.White else MaterialTheme.colorScheme.onSecondaryContainer
    val shape = when (kind) {
        ZhavaKind.POINT -> DiamondShape
        ZhavaKind.STATION -> RoundedCornerShape(10.dp)
        else -> CircleShape
    }
    Box(Modifier.size(if (kind == ZhavaKind.POINT) 42.dp else 38.dp).background(bg, shape), contentAlignment = Alignment.Center) {
        Icon(
            when (kind) {
                ZhavaKind.POINT -> Icons.Rounded.Place
                ZhavaKind.ROUTE -> Icons.Rounded.Route
                ZhavaKind.STATION -> Icons.Rounded.Sensors
                ZhavaKind.SPECTRUM -> Icons.Rounded.Layers
                ZhavaKind.AREA, ZhavaKind.ITEM -> Icons.Rounded.Map
            },
            contentDescription = null,
            tint = fg,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
internal fun kindLabel(kind: ZhavaKind): String = stringResource(
    when (kind) {
        ZhavaKind.POINT -> R.string.zm_kind_point
        ZhavaKind.ROUTE -> R.string.zm_kind_route
        ZhavaKind.STATION -> R.string.zm_kind_station
        ZhavaKind.SPECTRUM -> R.string.zm_kind_spectrum
        ZhavaKind.AREA -> R.string.zm_kind_area
        ZhavaKind.ITEM -> R.string.zm_kind_item
    },
)

@Composable
internal fun errorText(e: LoadError): String = stringResource(
    when (e) {
        LoadError.OFFLINE -> R.string.zm_err_offline
        LoadError.SERVER -> R.string.zm_err_server
        LoadError.THROTTLED -> R.string.zm_err_throttled
        LoadError.NOT_FOUND -> R.string.zm_err_not_found
        LoadError.PARSE -> R.string.zm_err_parse
    },
)

@Composable
internal fun SectionLabel(text: String, modifier: Modifier = Modifier, inset: Boolean = true) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier.padding(horizontal = if (inset) 20.dp else 0.dp, vertical = if (inset) 8.dp else 0.dp),
    )
}

@Composable
internal fun Hint(text: String, modifier: Modifier = Modifier, inset: Boolean = true) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(horizontal = if (inset) 20.dp else 0.dp, vertical = if (inset) 10.dp else 0.dp),
    )
}

@Composable
internal fun IntroContent(actions: ZhavaActions) {
    Column(Modifier.padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.zm_intro_title), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(end = 32.dp))
        Text(stringResource(R.string.zm_intro_body), style = MaterialTheme.typography.bodyMedium)
        Text(stringResource(R.string.zm_intro_rules), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = actions.onDismissIntro) { Text(stringResource(R.string.zm_intro_ok)) }
            OutlinedButton(onClick = { actions.onOpenUrl(ZhavaUrls.SITE) }) { Text(stringResource(R.string.zm_open_site)) }
        }
    }
}

@Composable
internal fun EmptyContent(error: LoadError?, actions: ZhavaActions) {
    Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(Icons.Rounded.CloudOff, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.error)
        Text(stringResource(R.string.zm_empty_title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        Text(
            (error?.let { errorText(it) } ?: "") + " " + stringResource(R.string.zm_empty_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Button(onClick = actions.onRefresh) {
            Icon(Icons.Rounded.Refresh, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.zm_retry))
        }
    }
}

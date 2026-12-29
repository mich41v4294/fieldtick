package app.fieldtick.community.ui

import app.fieldtick.community.data.CommunityNames
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.NearMe
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.ZoomIn
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.fieldtick.community.R
import app.fieldtick.community.data.Capability
import app.fieldtick.community.data.CommunityColors
import app.fieldtick.community.data.CommunityFilter
import app.fieldtick.community.data.CommunityRoute
import app.fieldtick.community.data.LoadError
import app.fieldtick.community.data.MarkerShape
import app.fieldtick.community.data.NearbyItem
import app.fieldtick.community.data.RecordKind
import app.fieldtick.community.data.SourceInfo
import app.fieldtick.designsystem.LocalGloveMode
import app.fieldtick.designsystem.LocalSunlightMode
import app.fieldtick.map.LatLon
import app.fieldtick.map.Attribution
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import app.fieldtick.designsystem.FtTonalButton
import app.fieldtick.designsystem.ftAgoText

/** Callbacks of the community layers' UI (sheets, status row, search results) hosted by the Map tab. */
class CommunityActions(
    val onBack: () -> Unit = {},
    val onRefresh: () -> Unit = {},
    val onEnabled: (sourceId: String, on: Boolean) -> Unit = { _, _ -> },
    val onFilter: (sourceId: String, CommunityFilter) -> Unit = { _, _ -> },
    val onResetFilters: (sourceId: String) -> Unit = {},
    val onPanel: (Panel) -> Unit = {},
    /** Opens the FILTERS panel for one source. */
    val onFilters: (sourceId: String) -> Unit = {},
    val onPointClick: (sourceId: String, id: Long) -> Unit = { _, _ -> },
    val onStationClick: (sourceId: String, id: Long) -> Unit = { _, _ -> },
    val onRouteClick: (sourceId: String, CommunityRoute) -> Unit = { _, _ -> },
    val onAreaClick: (sourceId: String, id: Long) -> Unit = { _, _ -> },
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
    val onDismissIntro: (sourceId: String) -> Unit = {},
    val onDismissEmpty: (sourceId: String) -> Unit = {},
    val onFitRoute: () -> Unit = {},
    /** Rows of a list now on screen whose points have no name yet; the host loads them lazily ([listKey] = one list opening). */
    val onNeedNames: (sourceId: String, ids: List<Long>, listKey: String) -> Unit = { _, _, _ -> },
    /**
     * "Plan a sweep in this area": hands the host an area's [name], its rings (outer first, then holes; open,
     * no repeated closing vertex) and the source name. Null = the host has no sweep helper (button hidden).
     */
    val onPlanSweep: ((name: String, rings: List<List<LatLon>>, sourceName: String) -> Unit)? = null,
    /** Scrub on the open route's dose-along-route chart (null clears it); the map shows that point. */
    val onRouteScrub: (RouteScrubHit?) -> Unit = {},
)

/** Credits of the enabled layers, for the map's attribution bar (disabled sources are not credited). */
fun CommunityUiState.attributions(): List<Attribution> = enabledLayers.map { it.info.attribution }

/** Rounded top sheet with a drag-handle look, scrollable content, optional close button. */
@Composable
fun SheetCard(maxHeight: Dp, onClose: (() -> Unit)?, content: @Composable () -> Unit) {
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
                    Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.cm_close))
                }
            }
        }
    }
}

/**
 * A non-modal pull-down sheet for map details and panels. Unlike a modal bottom sheet it has no
 * scrim, so the map can still be panned and zoomed while the details are open. Dragging the handle
 * down dismisses it; the ordinary close button remains available to TalkBack and mouse users.
 */
@Composable
fun PullDownSheet(maxHeight: Dp, onClose: () -> Unit, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    var offsetPx by remember { mutableFloatStateOf(0f) }
    val dismissDistance = with(density) { 96.dp.toPx() }
    val pullDownLabel = stringResource(R.string.cm_pull_down_sheet)
    val dragState = rememberDraggableState { delta ->
        offsetPx = (offsetPx + delta).coerceAtLeast(0f)
    }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .heightIn(max = maxHeight)
            .offset { IntOffset(0, offsetPx.roundToInt()) }
            .semantics { testTag = "community_pull_down_sheet" },
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 2.dp,
        shadowElevation = 8.dp,
    ) {
        Box {
            Column(Modifier.fillMaxWidth()) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .clickable(onClick = onClose)
                        .draggable(
                            orientation = Orientation.Vertical,
                            state = dragState,
                            onDragStopped = { velocity ->
                                if (offsetPx > dismissDistance || velocity > 1_000f) onClose() else offsetPx = 0f
                            },
                        )
                        .semantics {
                            contentDescription = pullDownLabel
                            role = Role.Button
                            testTag = "community_pull_down_sheet_handle"
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.outlineVariant,
                        modifier = Modifier.size(width = 36.dp, height = 4.dp),
                    ) {}
                }
                content()
            }
            IconButton(onClick = onClose, modifier = Modifier.align(Alignment.TopEnd).padding(6.dp)) {
                Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.cm_close))
            }
        }
    }
}

/**
 * Status chips under the Map tab's top bar: one per enabled source, routes in view, and (unless the
 * host shows its own "Near me" button, [showNearMe] = false) a near-me chip.
 */
@Composable
fun CommunityStatusRow(state: CommunityUiState, actions: CommunityActions, nowMs: Long, modifier: Modifier = Modifier, showNearMe: Boolean = true) {
    val sunlight = LocalSunlightMode.current
    val chipHeight = if (LocalGloveMode.current) 56.dp else 40.dp
    val multi = state.enabledLayers.size > 1
    Row(modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        for (l in state.enabledLayers) {
            val st = l.status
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
                        l.isViewport && l.needZoom -> Icon(Icons.Rounded.ZoomIn, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                        else -> Icon(Icons.Rounded.Refresh, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                    }
                    Spacer(Modifier.width(6.dp))
                    if (multi) {
                        SourceBadge(l.info)
                        Spacer(Modifier.width(6.dp))
                    }
                    val n = l.points.size
                    val count = if (l.isViewport) pluralStringResource(R.plurals.cm_readings_count, n, n) else pluralStringResource(R.plurals.cm_places_count, n, n)
                    val ageText = st.fetchedAtMs?.let { ftAgoText(it, nowMs) }
                    val text = when {
                        // With several sources the badge already names it: keep chips short so all fit.
                        l.isViewport && l.needZoom && l.allPoints.isEmpty() ->
                            if (multi) stringResource(R.string.cm_zoom_in_load) else stringResource(R.string.cm_zoom_in_for, l.info.displayName)
                        st.loading && st.fetchedAtMs == null -> stringResource(R.string.cm_status_loading, l.info.displayName)
                        st.error != null && ageText != null -> stringResource(R.string.cm_status_offline_cached, count, ageText)
                        st.error != null -> stringResource(R.string.cm_status_offline)
                        l.isViewport && l.needZoom -> stringResource(R.string.cm_status_zoom_more, count)
                        multi -> count
                        ageText != null && st.fromCache -> stringResource(R.string.cm_status_cached, count, ageText)
                        ageText != null -> stringResource(R.string.cm_status_fresh, count)
                        else -> count
                    }
                    Text(text, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        val routeLayers = state.enabledLayers.filter { it.info.has(Capability.ROUTES) && it.filter.showRoutes }
        if (routeLayers.isNotEmpty()) {
            val loading = routeLayers.any { it.routes.loading }
            val needZoom = routeLayers.all { it.routes.needZoom }
            val count = routeLayers.sumOf { if (it.routes.needZoom) 0 else it.routes.items.size }
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = if (sunlight) 1f else 0.94f),
                shadowElevation = 2.dp,
                onClick = { actions.onPanel(Panel.ROUTES) },
                modifier = Modifier.heightIn(min = chipHeight),
            ) {
                Row(Modifier.padding(horizontal = 14.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (loading) LoadingDot() else Icon(Icons.Rounded.Route, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        if (needZoom) stringResource(R.string.cm_routes_zoom_in) else pluralStringResource(R.plurals.cm_routes_here, count, count),
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                    )
                }
            }
        }
        if (!showNearMe) return@Row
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
                Icon(Icons.Rounded.NearMe, stringResource(R.string.cm_near_me), Modifier.size(20.dp))
            }
        }
    }
}

/** Search field for the Map tab's top bar (local suggestions while typing, server search on submit). */
@Composable
fun CommunitySearchField(state: CommunityUiState, actions: CommunityActions, modifier: Modifier = Modifier) {
    val focus = remember { FocusRequester() }
    val inPreview = LocalInspectionMode.current
    TextField(
        value = state.search.query,
        onValueChange = actions.onSearchQuery,
        placeholder = { Text(stringResource(R.string.cm_search_hint), maxLines = 1, overflow = TextOverflow.Ellipsis) },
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

/** Whether some enabled source can search on its server. */
val CommunityUiState.canSearchOnline: Boolean get() = enabledLayers.any { it.info.has(Capability.SEARCH) }

/** "zhavamista.cz" or "zhavamista.cz, example.org": the servers a search submit asks. */
val CommunityUiState.searchDomains: String
    get() = enabledLayers.filter { it.info.has(Capability.SEARCH) }.joinToString(", ") { it.info.domain }

/**
 * The layers' bottom sheet for the Map tab: intro, detail of the selection, near-me, routes in view,
 * legend, filters, or the "couldn't load" state. Draws nothing when there is nothing to show.
 */
@Composable
fun CommunitySheet(
    state: CommunityUiState,
    colors: CommunityColors,
    nowMs: Long,
    actions: CommunityActions,
    maxHeight: Dp,
    modifier: Modifier = Modifier,
) {
    val intro = state.intro
    val empty = state.emptyLayer
    val content: SheetContent = when {
        state.search.active -> SheetContent.None
        intro != null -> SheetContent.Intro
        state.selection != null -> SheetContent.Detail
        empty != null -> SheetContent.Empty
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
        label = "community-sheet",
    ) { c ->
        when (c) {
            SheetContent.None -> Spacer(Modifier.size(0.dp))
            SheetContent.Intro -> state.intro?.let { l ->
                SheetCard(maxHeight, onClose = { actions.onDismissIntro(l.id) }) { IntroContent(l.info, actions) }
            } ?: Spacer(Modifier.size(0.dp))
            SheetContent.Detail -> state.selection?.let { sel ->
                key(sel.sourceId, sel.id) {
                    PullDownSheet(maxHeight, onClose = actions.onCloseSelection) {
                        DetailContent(sel, state, colors, nowMs, actions)
                    }
                }
            } ?: Spacer(Modifier.size(0.dp))
            SheetContent.Empty -> state.emptyLayer?.let { l ->
                SheetCard(maxHeight, onClose = { actions.onDismissEmpty(l.id) }) { EmptyContent(l.info, l.status.error, actions) }
            } ?: Spacer(Modifier.size(0.dp))
            SheetContent.NearMe -> SheetCard(maxHeight, onClose = { actions.onPanel(Panel.NONE) }) { NearMeContent(state, colors, actions) }
            SheetContent.Legend -> SheetCard(maxHeight, onClose = { actions.onPanel(Panel.NONE) }) { LegendContent(state, colors) }
            SheetContent.Routes -> SheetCard(maxHeight, onClose = { actions.onPanel(Panel.NONE) }) { RoutesContent(state, colors, nowMs, actions) }
            SheetContent.Filters -> SheetCard(maxHeight, onClose = { actions.onPanel(Panel.NONE) }) {
                (state.filtersFor?.let { state.layer(it) } ?: state.enabledLayers.firstOrNull())?.let { CommunityFilterContent(it, actions) }
            }
        }
    }
}

private enum class SheetContent { None, Intro, Detail, Empty, NearMe, Legend, Routes, Filters }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun LoadingDot() {
    if (LocalInspectionMode.current) {
        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primary, modifier = Modifier.size(12.dp)) {}
    } else {
        LoadingIndicator(Modifier.size(20.dp))
    }
}

@Composable
fun CommunitySearchResults(state: CommunityUiState, colors: CommunityColors, actions: CommunityActions, modifier: Modifier = Modifier) {
    val s = state.search
    val multi = state.enabledLayers.size > 1
    Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerLow, shadowElevation = 6.dp, modifier = modifier.fillMaxWidth()) {
        LazyColumn(contentPadding = PaddingValues(vertical = 8.dp)) {
            if (s.query.trim().length < 2) {
                item {
                    Hint(
                        if (state.canSearchOnline) stringResource(R.string.cm_search_type_more, state.searchDomains)
                        else stringResource(R.string.cm_search_type_more_local),
                    )
                }
            } else {
                if (s.local.isNotEmpty()) {
                    item { SectionLabel(stringResource(R.string.cm_search_local)) }
                    items(s.local, key = { "l${it.sourceId}${it.kind}${it.id}" }) { row -> SearchRowItem(row, state, colors, multi) { actions.onSearchRow(row) } }
                }
                if (s.local.isEmpty() && !state.canSearchOnline) item { Hint(stringResource(R.string.cm_search_nothing)) }
                if (state.canSearchOnline) {
                    item { HorizontalDivider(Modifier.padding(vertical = 4.dp)) }
                    when (val r = s.remote) {
                        null -> item {
                            FtTonalButton(onClick = actions.onSearchSubmit, modifier = Modifier.padding(horizontal = 12.dp)) {
                                Icon(Icons.Rounded.Search, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.cm_search_online_for, s.query.trim(), state.searchDomains))
                            }
                        }
                        Remote.Loading -> item { Hint(stringResource(R.string.cm_loading)) }
                        is Remote.Failed -> item { Hint(errorText(r.error, state.searchDomains)) }
                        is Remote.Ready -> {
                            val rows = r.value.data.distinctBy { Triple(it.sourceId, it.kind, it.id) }.filter { row ->
                                val f = state.layer(row.sourceId)?.filter ?: return@filter true
                                when (row.kind) {
                                    RecordKind.POINT -> f.showPoints
                                    RecordKind.ROUTE -> f.showRoutes
                                    RecordKind.STATION -> f.showStations
                                    RecordKind.SPECTRUM -> f.showSpectra
                                    RecordKind.AREA -> f.showAreas
                                    else -> true
                                }
                            }
                            item { SectionLabel(stringResource(R.string.cm_search_online_results, state.searchDomains)) }
                            if (rows.isEmpty()) item { Hint(stringResource(R.string.cm_search_nothing)) }
                            items(rows, key = { "r${it.sourceId}${it.kind}${it.id}" }) { row -> SearchRowItem(row, state, colors, multi) { actions.onSearchRow(row) } }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun SearchRowItem(row: SearchRow, state: CommunityUiState, colors: CommunityColors, showSource: Boolean, onClick: () -> Unit) {
    val info = state.info(row.sourceId)
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        KindIcon(row.kind, row.microSvH, colors, info?.pointShape ?: MarkerShape.DIAMOND)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(if (row.unnamed) pointDisplayName(null, null) else row.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (showSource && info != null) {
                    SourceBadge(info)
                    Spacer(Modifier.width(6.dp))
                }
                Text(kindLabel(row.kind), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        row.microSvH?.let {
            Text("${CommunityFormat.dose(it)} μSv/h", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** Community places of a diamond-shaped source (own finds are round). */
val DiamondShape: Shape = GenericShape { size, _ ->
    moveTo(size.width / 2f, 0f)
    lineTo(size.width, size.height / 2f)
    lineTo(size.width / 2f, size.height)
    lineTo(0f, size.height / 2f)
    close()
}

/** Readings of a hexagon-shaped source (pointy-top hexagon, like the map marker). */
val HexagonShape: Shape = GenericShape { size, _ ->
    val cx = size.width / 2f
    val cy = size.height / 2f
    val r = minOf(size.width, size.height) / 2f
    for (i in 0 until 6) {
        val a = Math.toRadians(-90.0 + 60.0 * i)
        val x = cx + r * cos(a).toFloat()
        val y = cy + r * sin(a).toFloat()
        if (i == 0) moveTo(x, y) else lineTo(x, y)
    }
    close()
}

fun MarkerShape.shape(): Shape = when (this) {
    MarkerShape.DIAMOND -> DiamondShape
    MarkerShape.HEXAGON -> HexagonShape
}

/** Small tonal pill with the source's short name ("ŽM", "SC"), used wherever sources are mixed. */
@Composable
fun SourceBadge(info: SourceInfo, modifier: Modifier = Modifier) {
    Surface(shape = RoundedCornerShape(6.dp), color = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer, modifier = modifier) {
        Text(
            info.badge,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold, fontSize = 11.sp, letterSpacing = 0.3.sp),
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
            maxLines = 1,
        )
    }
}

@Composable
fun KindIcon(kind: RecordKind, microSvH: Double?, colors: CommunityColors, pointShape: MarkerShape = MarkerShape.DIAMOND) {
    val bg = if (microSvH != null) Color(colors.argb(microSvH)) else MaterialTheme.colorScheme.secondaryContainer
    val fg = if (microSvH != null) Color.White else MaterialTheme.colorScheme.onSecondaryContainer
    val shape = when (kind) {
        RecordKind.POINT -> pointShape.shape()
        RecordKind.STATION -> RoundedCornerShape(10.dp)
        else -> CircleShape
    }
    Box(Modifier.size(if (kind == RecordKind.POINT) 42.dp else 38.dp).background(bg, shape), contentAlignment = Alignment.Center) {
        Icon(
            when (kind) {
                RecordKind.POINT -> Icons.Rounded.Place
                RecordKind.ROUTE -> Icons.Rounded.Route
                RecordKind.STATION -> Icons.Rounded.Sensors
                RecordKind.SPECTRUM -> Icons.Rounded.Layers
                RecordKind.AREA, RecordKind.ITEM -> Icons.Rounded.Map
            },
            contentDescription = null,
            tint = fg,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
fun kindLabel(kind: RecordKind): String = stringResource(
    when (kind) {
        RecordKind.POINT -> R.string.cm_kind_point
        RecordKind.ROUTE -> R.string.cm_kind_route
        RecordKind.STATION -> R.string.cm_kind_station
        RecordKind.SPECTRUM -> R.string.cm_kind_spectrum
        RecordKind.AREA -> R.string.cm_kind_area
        RecordKind.ITEM -> R.string.cm_kind_item
    },
)

/** [server] names the source in "not answering" / "unexpected answer". */
@Composable
fun errorText(e: LoadError, server: String): String = when (e) {
    LoadError.OFFLINE -> stringResource(R.string.cm_err_offline)
    LoadError.SERVER -> stringResource(R.string.cm_err_server, server)
    LoadError.THROTTLED -> stringResource(R.string.cm_err_throttled)
    LoadError.NOT_FOUND -> stringResource(R.string.cm_err_not_found)
    LoadError.PARSE -> stringResource(R.string.cm_err_parse, server)
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier, inset: Boolean = true) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier.padding(horizontal = if (inset) 20.dp else 0.dp, vertical = if (inset) 8.dp else 0.dp),
    )
}

@Composable
fun Hint(text: String, modifier: Modifier = Modifier, inset: Boolean = true) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(horizontal = if (inset) 20.dp else 0.dp, vertical = if (inset) 10.dp else 0.dp),
    )
}

@Composable
internal fun IntroContent(info: SourceInfo, actions: CommunityActions) {
    val t = info.texts
    Column(Modifier.padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        t.introTitle?.let { Text(stringResource(it), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(end = 32.dp)) }
        t.introBody?.let { Text(stringResource(it), style = MaterialTheme.typography.bodyMedium) }
        t.introRules?.let { Text(stringResource(it), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { actions.onDismissIntro(info.id) }) { Text(stringResource(R.string.cm_intro_ok)) }
            // Label and target are the same site ("Open safecast.org" opens safecast.org).
            val site = runCatching { java.net.URI(info.homepage).host.removePrefix("www.") }.getOrNull() ?: info.domain
            OutlinedButton(onClick = { actions.onOpenUrl(info.homepage) }) { Text(stringResource(R.string.cm_open_site, site)) }
        }
    }
}

@Composable
internal fun EmptyContent(info: SourceInfo, error: LoadError?, actions: CommunityActions) {
    Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(Icons.Rounded.CloudOff, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.error)
        Text(stringResource(R.string.cm_empty_title, info.displayName), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        Text(
            (error?.let { errorText(it, info.displayName) } ?: "") + " " + stringResource(R.string.cm_empty_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Button(onClick = actions.onRefresh) {
            Icon(Icons.Rounded.Refresh, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.cm_retry))
        }
    }
}

/**
 * Display name of a point: the source's real name when it has one; otherwise "Measurement" with the
 * date when known. Single place for every list, sheet header and callout.
 */
@Composable
internal fun pointDisplayName(title: String?, createdMs: Long?): String =
    CommunityNames.normalise(title)
        ?: createdMs?.let { stringResource(R.string.cm_untitled_point_dated, CommunityFormat.date(it)) }
        ?: stringResource(R.string.cm_untitled_point)

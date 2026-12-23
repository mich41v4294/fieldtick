package app.fieldtick.zhava.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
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

/** Callbacks of [ZhavaMapScreen]. */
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
    val onEmptyMapClick: () -> Unit = {},
    val onCloseSelection: () -> Unit = {},
    val onRetryDetail: () -> Unit = {},
    val onViewport: (MapViewport) -> Unit = {},
    val onSearchOpen: () -> Unit = {},
    val onSearchQuery: (String) -> Unit = {},
    val onSearchSubmit: () -> Unit = {},
    val onSearchClose: () -> Unit = {},
    val onSearchRow: (SearchRow) -> Unit = {},
    val onNavigate: (lat: Double, lon: Double, name: String) -> Unit = { _, _, _ -> },
    val onOpenUrl: (String) -> Unit = {},
    val onOpenOwnFind: ((String) -> Unit)? = null,
    val onDismissIntro: () -> Unit = {},
)

/** Credit for the community data, shown next to the base-map attribution. */
val ZHAVA_ATTRIBUTION = Attribution("Data © Žhavá místa (zhavamista.cz) contributors, CC BY-NC", ZhavaUrls.SITE)

/**
 * The Žhavá místa viewer: full-screen map with clustered, dose-coloured places, stations and the
 * selected route; floating search/filter bar, quick layer chips, status ("cached · 3 h ago"),
 * near-me list, legend, and a detail sheet. Stateless: state in, [ZhavaActions] out.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ZhavaMapScreen(
    state: ZhavaUiState,
    actions: ZhavaActions,
    baseMap: BaseMap,
    colors: ZhavaColors,
    modifier: Modifier = Modifier,
    nowMs: Long = System.currentTimeMillis(),
    cameraRequests: Flow<CameraRequest> = emptyFlow(),
    controller: SurveyMapController = rememberSurveyMapController(),
    initialCenter: LatLon? = null,
) {
    val glove = LocalGloveMode.current
    val sunlight = LocalSunlightMode.current
    val wideScreen = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp >= 700
    val revealTop = if (wideScreen) 0.12f else 0.22f
    val revealBottom = if (wideScreen) 0.08f else 0.6f
    LaunchedEffect(cameraRequests, controller, wideScreen) {
        cameraRequests.collect { r ->
            when (r) {
                // A FlyTo is followed by a Reveal so the target ends up above the sheet.
                is CameraRequest.FlyTo -> if (controller.flyTo(r.target, maxOf(r.zoom, controller.zoom))) {
                    kotlinx.coroutines.delay(800)
                    controller.reveal(r.target, topFraction = revealTop, bottomFraction = revealBottom)
                }
                is CameraRequest.Fit -> controller.fitBounds(r.bounds, 140)
                is CameraRequest.Reveal -> controller.reveal(r.target, topFraction = revealTop, bottomFraction = revealBottom)
            }
        }
    }
    val surface = LocalZhavaMapSurface.current
    val selectedLatLon = selectedLatLon(state)
    val routeSamples = ((state.selection as? Selection.Route)?.detail as? Remote.Ready)?.value?.data?.samples
    val start = initialCenter ?: state.position?.let { LatLon(it.lat, it.lon) }
    Box(modifier.fillMaxSize().semantics { testTag = "zhava" }) {
        surface(
            ZhavaMapParams(
                baseMap = baseMap,
                points = state.points,
                stations = if (state.filter.showStations) state.stations else emptyList(),
                heatmap = state.filter.heatmap,
                selectedLatLon = selectedLatLon,
                routeSamples = routeSamples,
                position = state.position,
                colors = colors,
                controller = controller,
                initialCenter = start ?: LatLon(49.75, 15.6),
                initialZoom = if (start != null) 12.0 else 6.6,
                onPointClick = actions.onPointClick,
                onStationClick = actions.onStationClick,
                onEmptyClick = actions.onEmptyMapClick,
                onViewport = actions.onViewport,
            ),
            Modifier.fillMaxSize(),
        )

        BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            // Wide screens (landscape, tablets): everything lives in a left side panel so the map stays visible.
            val wide = maxWidth >= 700.dp
            val panelWidth = if (wide) 420.dp else 640.dp
            val content: SheetContent = when {
                state.search.active -> SheetContent.None
                state.showIntro -> SheetContent.Intro
                state.selection != null -> SheetContent.Detail
                state.status.empty && state.allPoints.isEmpty() -> SheetContent.Empty
                state.panel == Panel.FILTERS -> SheetContent.Filters
                state.panel == Panel.NEAR_ME -> SheetContent.NearMe
                state.panel == Panel.LEGEND -> SheetContent.Legend
                state.panel == Panel.ROUTES -> SheetContent.Routes
                else -> SheetContent.None
            }
            val sheetMax = if (wide) maxHeight - (if (glove) 96.dp else 88.dp) else maxHeight * 0.62f
            val sheet: @Composable () -> Unit = {
                AnimatedContent(
                    targetState = content,
                    transitionSpec = {
                        (slideInVertically(tween(260)) { it / 3 } + fadeIn(tween(200))) togetherWith
                            (slideOutVertically(tween(180)) { it / 3 } + fadeOut(tween(150)))
                    },
                    label = "sheet",
                ) { c ->
                    when (c) {
                        SheetContent.None -> Spacer(Modifier.size(0.dp))
                        SheetContent.Intro -> SheetCard(sheetMax, onClose = actions.onDismissIntro) { IntroContent(actions) }
                        SheetContent.Detail -> state.selection?.let { sel ->
                            SheetCard(sheetMax, onClose = actions.onCloseSelection) {
                                DetailContent(sel, state, colors, nowMs, actions)
                            }
                        } ?: Spacer(Modifier.size(0.dp))
                        SheetContent.Empty -> SheetCard(sheetMax, onClose = null) { EmptyContent(state.status.error, actions) }
                        SheetContent.Filters -> SheetCard(sheetMax, onClose = { actions.onPanel(Panel.NONE) }) { FilterContent(state, actions) }
                        SheetContent.NearMe -> SheetCard(sheetMax, onClose = { actions.onPanel(Panel.NONE) }) { NearMeContent(state, colors, actions) }
                        SheetContent.Legend -> SheetCard(sheetMax, onClose = { actions.onPanel(Panel.NONE) }) { LegendContent(colors) }
                        SheetContent.Routes -> SheetCard(sheetMax, onClose = { actions.onPanel(Panel.NONE) }) { RoutesContent(state, colors, nowMs, actions) }
                    }
                }
            }
            // ---- top: search bar + chips + status (+ side panel on wide screens) --------------------
            Column(
                Modifier
                    .align(if (wide) Alignment.TopStart else Alignment.TopCenter)
                    .widthIn(max = panelWidth)
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SearchBarRow(state, actions, glove, sunlight)
                AnimatedVisibility(!state.search.active && !(wide && content != SheetContent.None)) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        QuickChips(state.filter, actions, sunlight)
                        StatusRow(state, actions, nowMs, sunlight)
                    }
                }
                AnimatedVisibility(state.search.active, enter = fadeIn(), exit = fadeOut()) {
                    SearchResults(state, colors, actions, Modifier.heightIn(max = sheetMax))
                }
                if (wide) sheet()
            }

            // ---- right: map controls -------------------------------------------------------------
            if (!state.search.active) {
                MapButtons(controller, state, actions, glove, Modifier.align(Alignment.CenterEnd).padding(end = 12.dp))
            }

            // ---- bottom: sheet (phones) + attribution ----------------------------------------------
            Column(
                Modifier
                    .align(if (wide) Alignment.BottomEnd else Alignment.BottomCenter)
                    .widthIn(max = if (wide) 560.dp else panelWidth)
                    .then(if (wide) Modifier else Modifier.fillMaxWidth()),
            ) {
                if (!wide) sheet()
                AttributionBar(baseMap, Modifier.padding(8.dp), extra = listOf(ZHAVA_ATTRIBUTION))
            }
        }
    }
}

private enum class SheetContent { None, Intro, Detail, Empty, Filters, NearMe, Legend, Routes }

private fun selectedLatLon(s: ZhavaUiState): LatLon? = when (val sel = s.selection) {
    is Selection.Point -> sel.point?.let { LatLon(it.lat, it.lon) }
        ?: ((sel.detail as? Remote.Ready)?.value?.data?.let { d -> if (d.lat != null && d.lon != null) LatLon(d.lat, d.lon) else null })
    is Selection.Station -> sel.station?.let { LatLon(it.lat, it.lon) }
    is Selection.Spectrum -> (sel.detail as? Remote.Ready)?.value?.data?.let { d -> if (d.lat != null && d.lon != null) LatLon(d.lat, d.lon) else null }
        ?: sel.hit?.let { h -> if (h.lat != null && h.lon != null) LatLon(h.lat, h.lon) else null }
    else -> null
}

/** Rounded top sheet with a drag-handle look, scrollable content, optional close button. */
@Composable
internal fun SheetCard(maxHeight: Dp, onClose: (() -> Unit)?, content: @Composable () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp).heightIn(max = maxHeight),
        shape = RoundedCornerShape(28.dp),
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
private fun SearchBarRow(state: ZhavaUiState, actions: ZhavaActions, glove: Boolean, sunlight: Boolean) {
    val focus = remember { FocusRequester() }
    val inPreview = LocalInspectionMode.current
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = if (sunlight) 1f else 0.97f),
        shadowElevation = 6.dp,
        modifier = Modifier.fillMaxWidth().heightIn(min = if (glove) 64.dp else 56.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 4.dp)) {
            IconButton(onClick = if (state.search.active) actions.onSearchClose else actions.onBack, modifier = Modifier.size(if (glove) 56.dp else 48.dp)) {
                Icon(
                    if (state.search.active) Icons.Rounded.Close else Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = stringResource(if (state.search.active) R.string.zm_search_close else R.string.zm_back),
                )
            }
            if (state.search.active) {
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
                    modifier = Modifier.weight(1f).focusRequester(focus),
                )
                if (!inPreview) LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
                IconButton(onClick = actions.onSearchSubmit, enabled = state.search.query.trim().length >= 2) {
                    Icon(Icons.Rounded.Search, contentDescription = stringResource(R.string.zm_search_online))
                }
            } else {
                Column(
                    Modifier.weight(1f).clickable(onClickLabel = stringResource(R.string.zm_search_open)) { actions.onSearchOpen() }.padding(vertical = 6.dp),
                ) {
                    Text(stringResource(R.string.zm_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    Text(
                        stringResource(R.string.zm_search_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(onClick = actions.onSearchOpen, modifier = Modifier.size(if (glove) 56.dp else 48.dp)) {
                    Icon(Icons.Rounded.Search, contentDescription = stringResource(R.string.zm_search_open))
                }
                BadgedBox(
                    badge = { if (state.filter.activeCount > 0) Badge { Text("${state.filter.activeCount}") } },
                    modifier = Modifier.padding(end = 6.dp),
                ) {
                    FilledTonalIconButton(
                        onClick = { actions.onPanel(Panel.FILTERS) },
                        modifier = Modifier.size(if (glove) 56.dp else 44.dp),
                    ) { Icon(Icons.Rounded.Tune, contentDescription = stringResource(R.string.zm_filters)) }
                }
            }
        }
    }
}

@Composable
private fun QuickChips(f: ZhavaFilter, actions: ZhavaActions, sunlight: Boolean) {
    val chipColors = FilterChipDefaults.filterChipColors(
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = if (sunlight) 1f else 0.94f),
    )
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(
            selected = f.showPoints, onClick = { actions.onFilter(f.copy(showPoints = !f.showPoints)) },
            label = { Text(stringResource(R.string.zm_type_points)) }, leadingIcon = { Icon(Icons.Rounded.Place, null, Modifier.size(18.dp)) }, colors = chipColors,
        )
        FilterChip(
            selected = f.showRoutes, onClick = { actions.onFilter(f.copy(showRoutes = !f.showRoutes)) },
            label = { Text(stringResource(R.string.zm_type_routes)) }, leadingIcon = { Icon(Icons.Rounded.Route, null, Modifier.size(18.dp)) }, colors = chipColors,
        )
        FilterChip(
            selected = f.showStations, onClick = { actions.onFilter(f.copy(showStations = !f.showStations)) },
            label = { Text(stringResource(R.string.zm_type_stations)) }, leadingIcon = { Icon(Icons.Rounded.Sensors, null, Modifier.size(18.dp)) }, colors = chipColors,
        )
        FilterChip(
            selected = f.heatmap, onClick = { actions.onFilter(f.copy(heatmap = !f.heatmap)) },
            label = { Text(stringResource(R.string.zm_heatmap)) }, leadingIcon = { Icon(Icons.Rounded.Thermostat, null, Modifier.size(18.dp)) }, colors = chipColors,
        )
        FilterChip(
            selected = f.onlyPhotos, onClick = { actions.onFilter(f.copy(onlyPhotos = !f.onlyPhotos)) },
            label = { Text(stringResource(R.string.zm_only_photos_short)) }, leadingIcon = { Icon(Icons.Rounded.PhotoCamera, null, Modifier.size(18.dp)) }, colors = chipColors,
        )
    }
}

@Composable
private fun StatusRow(state: ZhavaUiState, actions: ZhavaActions, nowMs: Long, sunlight: Boolean) {
    val st = state.status
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = if (sunlight) 1f else 0.94f),
            shadowElevation = 2.dp,
            onClick = actions.onRefresh,
        ) {
            Row(Modifier.padding(start = 10.dp, end = 12.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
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
            ) {
                Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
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
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun LoadingDot() {
    if (LocalInspectionMode.current) {
        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primary, modifier = Modifier.size(12.dp)) {}
    } else {
        LoadingIndicator(Modifier.size(20.dp))
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun MapButtons(controller: SurveyMapController, state: ZhavaUiState, actions: ZhavaActions, glove: Boolean, modifier: Modifier) {
    val size = if (glove) 72.dp else 56.dp
    val icon = if (glove) 32.dp else 26.dp
    VerticalFloatingToolbar(expanded = true, modifier = modifier) {
        FilledTonalIconButton(onClick = { controller.zoomIn() }, shapes = IconButtonDefaults.shapes(), modifier = Modifier.size(size)) {
            Icon(Icons.Rounded.Add, stringResource(R.string.zm_zoom_in), Modifier.size(icon))
        }
        FilledTonalIconButton(onClick = { controller.zoomOut() }, shapes = IconButtonDefaults.shapes(), modifier = Modifier.size(size)) {
            Icon(Icons.Rounded.Remove, stringResource(R.string.zm_zoom_out), Modifier.size(icon))
        }
        val nearOn = state.panel == Panel.NEAR_ME
        FilledTonalIconButton(
            onClick = { actions.onPanel(Panel.NEAR_ME) },
            shapes = IconButtonDefaults.shapes(),
            modifier = Modifier.size(size),
            colors = if (nearOn) IconButtonDefaults.filledIconButtonColors() else IconButtonDefaults.filledTonalIconButtonColors(),
        ) { Icon(Icons.Rounded.MyLocation, stringResource(R.string.zm_near_me), Modifier.size(icon)) }
        FilledTonalIconButton(onClick = { actions.onPanel(Panel.LEGEND) }, shapes = IconButtonDefaults.shapes(), modifier = Modifier.size(size)) {
            Icon(Icons.Rounded.Info, stringResource(R.string.zm_legend), Modifier.size(icon))
        }
    }
}

@Composable
private fun SearchResults(state: ZhavaUiState, colors: ZhavaColors, actions: ZhavaActions, modifier: Modifier) {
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
                        val rows = ZhavaViewModel.searchRows(r.value.data, state.allPoints).filter {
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

@Composable
internal fun KindIcon(kind: ZhavaKind, microSvH: Double?, colors: ZhavaColors) {
    val bg = if (microSvH != null) Color(colors.argb(microSvH)) else MaterialTheme.colorScheme.secondaryContainer
    val fg = if (microSvH != null) Color.White else MaterialTheme.colorScheme.onSecondaryContainer
    Surface(shape = CircleShape, color = bg, modifier = Modifier.size(36.dp)) {
        Box(contentAlignment = Alignment.Center) {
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
                modifier = Modifier.size(20.dp),
            )
        }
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
private fun IntroContent(actions: ZhavaActions) {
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
private fun EmptyContent(error: LoadError?, actions: ZhavaActions) {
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

package app.fieldtick.ui.map

import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DownloadForOffline
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.NearMe
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.IconButton
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import app.fieldtick.importer.IncomingImportUri
import app.fieldtick.map.ui.CustomMapPlugin
import app.fieldtick.map.ui.AttributionDialog
import app.fieldtick.map.ui.MapCompassButton
import app.fieldtick.map.ui.MapControlMetrics
import app.fieldtick.map.ui.MapLocateButton
import app.fieldtick.map.ui.MapMotion
import app.fieldtick.map.ui.MapZoomGroup
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.fieldtick.R
import app.fieldtick.app
import app.fieldtick.designsystem.LevelColors
import app.fieldtick.designsystem.LocalGloveMode
import app.fieldtick.live.LiveFormat
import app.fieldtick.ui.live.FindSavedDialog
import app.fieldtick.map.BaseMap
import app.fieldtick.map.GeoBounds
import app.fieldtick.map.LatLon
import app.fieldtick.map.LidarLayerController
import app.fieldtick.map.LidarProvider
import app.fieldtick.map.LidarSources
import app.fieldtick.map.MapLayerController
import app.fieldtick.map.MapLayerKind
import app.fieldtick.map.MapLayerProvider
import app.fieldtick.map.MapLayerProviders
import app.fieldtick.map.MapLayerSelection
import app.fieldtick.map.MapProxy
import app.fieldtick.map.MapOrientation
import app.fieldtick.map.MapViewport
import app.fieldtick.map.OfflineMapManager
import app.fieldtick.map.ui.NavigateToFindCard
import app.fieldtick.map.ui.OfflineRegionsRoute
import app.fieldtick.map.ui.SurveyMap
import app.fieldtick.map.ui.SurveyMapController
import app.fieldtick.map.ui.rememberHeatCells
import app.fieldtick.map.ui.rememberSurveyMapController
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalUriHandler
import app.fieldtick.map.Attribution
import app.fieldtick.map.ui.MapOverlayPlugin
import app.fieldtick.map.ui.LidarMapPlugin
import app.fieldtick.map.ui.OptionalMapLayerPlugin
import androidx.compose.runtime.CompositionLocalProvider
import app.fieldtick.community.CommunityGraph
import app.fieldtick.community.data.CommunityColors
import app.fieldtick.community.data.OwnFind
import app.fieldtick.community.ui.CameraRequest
import app.fieldtick.community.ui.CommunityActions
import app.fieldtick.community.ui.CommunitySearchResults
import app.fieldtick.community.ui.CommunitySheet
import app.fieldtick.community.ui.CommunityStatusRow
import app.fieldtick.community.ui.CommunityUiState
import app.fieldtick.community.ui.LocalCommunityImageLoader
import app.fieldtick.community.ui.Panel
import app.fieldtick.community.ui.attributions
import app.fieldtick.community.ui.rememberCommunityMapPlugins
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import app.fieldtick.community.R as CR

/** Something the map should show when it opens. */
sealed interface MapFocus {
    /** Guide to a point (find, detector) with the navigate-to card. */
    data class Target(val lat: Double, val lon: Double, val name: String, val isDetector: Boolean = false) : MapFocus

    /** Show an area (offline region). */
    data class Area(val bounds: GeoBounds) : MapFocus

    /** Community data near a place (from a find or a session): switches a community layer on there. */
    data class Community(val lat: Double, val lon: Double) : MapFocus
}

/** Inputs of the map surface (the MapLibre map in the app; a placeholder in Robolectric tests). */
class MapSurfaceParams(
    val state: MapUiState,
    val controller: SurveyMapController,
    val follow: Boolean,
    val onFollowChange: (Boolean) -> Unit,
    val orientation: MapOrientation,
    val onOrientationChange: (MapOrientation) -> Unit,
    val onLongPress: (LatLon) -> Unit,
    val onFindClick: (String) -> Unit,
    val onDetectorClick: () -> Unit,
    val onViewportChange: (MapViewport) -> Unit,
    val gloveMode: Boolean,
    val layers: MapLayers = MapLayers(),
    /** Extra map content of other features (community layers), drawn inside the same map. */
    val plugins: List<MapOverlayPlugin> = emptyList(),
    /** A tap on an empty spot of the map. */
    val onMapClick: (LatLon) -> Unit = {},
    val extraAttributions: List<Attribution> = emptyList(),
    val lidarEnabled: Boolean = false,
    val layerSelection: MapLayerSelection = MapLayerSelection(),
)

/** The map renderer. Tests replace it (MapLibre needs a GL surface that Robolectric doesn't have). */
val LocalMapSurface = staticCompositionLocalOf<@Composable (MapSurfaceParams, Modifier) -> Unit> {
    { p, m -> SurveyMapSurface(p, m) }
}

@Composable
internal fun SurveyMapSurface(p: MapSurfaceParams, modifier: Modifier) {
    val s = p.state
    val heat = rememberHeatCells(s.track, s.heatCellMeters)
    val target = (s.focus as? MapFocus.Target)?.let { LatLon(it.lat, it.lon) }
    SurveyMap(
        baseMap = s.baseMap,
        track = s.track,
        heatCells = heat,
        finds = if (p.layers.finds) s.finds else emptyList(),
        position = s.position,
        modifier = modifier,
        detectorLastKnown = s.detectorLastKnown,
        navigationTarget = target,
        colorScale = s.colorScale,
        showTrack = p.layers.track,
        showHeat = p.layers.heat,
        followPosition = p.follow,
        onFollowPositionChange = p.onFollowChange,
        orientation = p.orientation,
        onOrientationChange = p.onOrientationChange,
        onLongPress = p.onLongPress,
        onFindClick = p.onFindClick,
        onDetectorClick = p.onDetectorClick,
        onViewportChange = p.onViewportChange,
        controller = p.controller,
        gloveMode = p.gloveMode,
        // The Map tab lays out its own controls and attribution around its bars and sheets.
        showControls = false,
        showAttribution = false,
        lidarEnabled = p.lidarEnabled,
        plugins = p.plugins,
        onMapClick = p.onMapClick,
        extraAttributions = p.extraAttributions,
        layerSelection = p.layerSelection,
    )
}

/** Activity-scoped so the map state (track, viewport) survives tab switches. */
@Composable
internal fun mapViewModel(): MapViewModel {
    val app = LocalContext.current.app
    val owner = LocalActivity.current as? ComponentActivity
    return if (owner != null) viewModel(viewModelStoreOwner = owner, factory = MapViewModel.factory(app))
    else viewModel(factory = MapViewModel.factory(app))
}

/** The Map tab. */
@Composable
fun MapRoute(onOpenFind: (Long) -> Unit, onOpenOfflineMaps: () -> Unit, onOpenImport: () -> Unit = {}) {
    val vm = mapViewModel()
    val state by vm.state.collectAsStateWithLifecycle()
    val pending by vm.pendingFind.collectAsStateWithLifecycle()
    val cvm = communityViewModel()
    val community by cvm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val res = androidx.compose.ui.platform.LocalResources.current
    val openFind by rememberUpdatedState(onOpenFind)
    var savedFind by remember { mutableStateOf<MapMessage.FindSaved?>(null) }
    val uri = LocalUriHandler.current
    val context = LocalContext.current
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull()
            context.app.graph.pendingImportUris.value = listOf(IncomingImportUri(uri, mime))
            onOpenImport()
        }
    }
    val images = remember { CommunityGraph.imageLoader(context.applicationContext, CommunitySources.all(context.applicationContext)) }
    LaunchedEffect(vm) {
        vm.messages.collect { m ->
            when (m) {
                is MapMessage.FindSaved -> savedFind = m
                MapMessage.FindUndone -> snackbar.showSnackbar(res.getString(R.string.ft_map_find_undone))
                MapMessage.FindNotSaved -> snackbar.showSnackbar(res.getString(R.string.ft_map_find_not_saved), withDismissAction = true)
            }
        }
    }
    // The community layers know where the user is and which finds are theirs ("compare with my finds").
    LaunchedEffect(cvm, state.position) { cvm.setPosition(state.position) }
    LaunchedEffect(cvm, state.finds) { cvm.setOwnFinds(state.finds.map { OwnFind(it.id, it.lat, it.lon, it.title, it.doseRateMicroSvH) }) }
    val communityActions = remember(cvm, vm) {
        CommunityActions(
            onRefresh = { cvm.refresh(force = true) },
            onEnabled = cvm::setEnabled,
            onFilter = cvm::setFilter,
            onResetFilters = cvm::resetFilters,
            onPanel = { cvm.showPanel(it) },
            onFilters = { id -> cvm.showPanel(Panel.FILTERS, id) },
            onPointClick = { src, id -> cvm.selectPoint(src, id) },
            onStationClick = { src, id -> cvm.selectStation(src, id) },
            onRouteClick = { src, r -> cvm.selectRoute(src, r.id, r) },
            onFitRoute = cvm::fitRoute,
            onNearbyClick = cvm::selectNearby,
            onCloseSelection = cvm::clearSelection,
            onRetryDetail = cvm::retryDetail,
            onSearchOpen = cvm::openSearch,
            onSearchQuery = cvm::onSearchQuery,
            onSearchSubmit = cvm::submitSearch,
            onSearchClose = cvm::closeSearch,
            onSearchRow = cvm::selectSearchRow,
            onNavigate = { lat, lon, name ->
                // The app's own navigate-to card on this map.
                cvm.clearSelection()
                vm.focusOn(MapFocus.Target(lat, lon, name))
            },
            onOpenUrl = { runCatching { uri.openUri(it) } },
            onOpenOwnFind = { id -> id.toLongOrNull()?.let { openFind(it) } },
            onDismissIntro = cvm::dismissIntro,
            onDismissEmpty = cvm::dismissEmpty,
        )
    }
    // Photos of community records (only from the sources' declared photo hosts).
    CompositionLocalProvider(LocalCommunityImageLoader provides images) {
        MapContent(
            state = state,
            onFindClick = { id -> id.toLongOrNull()?.let(onOpenFind) },
            onLongPress = vm::onLongPress,
            onViewport = { v -> vm.onViewport(v); cvm.onViewport(v) },
            onCloseFocus = vm::clearFocus,
            onOpenOfflineMaps = onOpenOfflineMaps,
            onImportGpx = {
                importLauncher.launch(
                    arrayOf(
                        "application/gpx+xml", "application/xml", "text/xml",
                        "application/octet-stream", "*/*",
                    ),
                )
            },
            snackbar = snackbar,
            community = community,
            communityActions = communityActions,
            onRouteClick = { sourceId, routeId -> cvm.selectRoute(sourceId, routeId) },
            communityCamera = cvm.camera,
            // The entry point is labelled "Žhavá místa nearby": switch that layer on if none is.
            onCommunityFocus = { at -> cvm.showNearAt(at, app.fieldtick.zhava.ZhavaSourceInfo.ID) },
            onMapClick = { if (community.selection != null) cvm.clearSelection() },
            lidarController = context.app.graph.lidarLayer,
            satelliteController = context.app.graph.satelliteLayer,
            terrainController = context.app.graph.terrainLayer,
            touristController = context.app.graph.touristLayer,
        )
    }
    pending?.let { at ->
        val placed = stringResource(R.string.ft_map_find_placed)
        AddFindDialog(at, onConfirm = { note -> vm.confirmPendingFind(note, placed) }, onDismiss = vm::cancelPendingFind)
    }
    savedFind?.let { saved ->
        FindSavedDialog(
            message = res.getString(R.string.ft_map_find_saved),
            onOpen = { openFind(saved.findId); savedFind = null },
            onUndo = { vm.undoFind(saved.findId); savedFind = null },
            onDismiss = { savedFind = null },
        )
    }
}

/** Stateless map screen (tested with a fake [LocalMapSurface]). */
@Composable
internal fun MapContent(
    state: MapUiState,
    onFindClick: (String) -> Unit,
    onLongPress: (LatLon) -> Unit,
    onViewport: (MapViewport) -> Unit,
    onCloseFocus: () -> Unit,
    onOpenOfflineMaps: () -> Unit,
    onImportGpx: () -> Unit = {},
    snackbar: SnackbarHostState = remember { SnackbarHostState() },
    community: CommunityUiState = CommunityUiState(),
    communityActions: CommunityActions = CommunityActions(),
    onRouteClick: (sourceId: String, routeId: Long) -> Unit = { _, _ -> },
    communityCamera: Flow<CameraRequest> = emptyFlow(),
    onCommunityFocus: (LatLon) -> Unit = {},
    onMapClick: (LatLon) -> Unit = {},
    nowMs: Long = System.currentTimeMillis(),
    initialLayers: MapLayers = MapLayers(),
    layersOpen: Boolean = false,
    lidarController: LidarLayerController? = null,
    satelliteController: MapLayerController? = null,
    terrainController: MapLayerController? = null,
    touristController: MapLayerController? = null,
) {
    val lidar = remember(lidarController) { lidarController ?: LidarLayerController() }
    val satellite = remember(satelliteController) { satelliteController ?: MapLayerController(MapLayerKind.SATELLITE) }
    val terrain = remember(terrainController) { terrainController ?: MapLayerController(MapLayerKind.TERRAIN) }
    val tourist = remember(touristController) { touristController ?: MapLayerController(MapLayerKind.TOURIST) }
    val controller = rememberSurveyMapController()
    var follow by rememberSaveable { mutableStateOf(true) }
    var orientation by rememberSaveable { mutableStateOf(MapOrientation.NORTH_UP) }
    var layers by rememberSaveable(stateSaver = MapLayersSaver) {
        mutableStateOf(
            initialLayers.copy(
                lidar = initialLayers.lidar || lidar.state.value.enabled,
                satellite = initialLayers.satellite || satellite.state.value.enabled,
                terrain = initialLayers.terrain || terrain.state.value.enabled,
                tourist = initialLayers.tourist || tourist.state.value.enabled,
            ),
        )
    }
    var showLayers by rememberSaveable { mutableStateOf(layersOpen) }
    val lidarState by lidar.state.collectAsStateWithLifecycle()
    val satelliteState by satellite.state.collectAsStateWithLifecycle()
    val terrainState by terrain.state.collectAsStateWithLifecycle()
    val touristState by tourist.state.collectAsStateWithLifecycle()
    LaunchedEffect(lidar) { MapProxy.lidarController = lidar }
    LaunchedEffect(lidar, layers.lidar) { lidar.setEnabled(layers.lidar) }
    LaunchedEffect(satellite, layers.satellite) {
        MapProxy.setLayerController(MapLayerKind.SATELLITE, satellite)
        satellite.setEnabled(layers.satellite)
    }
    LaunchedEffect(terrain, layers.terrain) {
        MapProxy.setLayerController(MapLayerKind.TERRAIN, terrain)
        terrain.setEnabled(layers.terrain)
    }
    LaunchedEffect(tourist, layers.tourist) {
        MapProxy.setLayerController(MapLayerKind.TOURIST, tourist)
        tourist.setEnabled(layers.tourist)
    }
    // Anything a community layer opens (detail, near me, legend…) replaces the layers sheet.
    LaunchedEffect(community.selection != null, community.panel) {
        if (community.selection != null || community.panel != Panel.NONE) showLayers = false
    }
    // Back closes one level at a time: layers sheet → search → detail → panel.
    BackHandler(enabled = showLayers || (community.enabled && (community.search.active || community.selection != null || community.panel != Panel.NONE))) {
        when {
            showLayers -> showLayers = false
            community.search.active -> communityActions.onSearchClose()
            community.selection != null -> communityActions.onCloseSelection()
            else -> communityActions.onPanel(Panel.NONE)
        }
    }
    val focus = state.focus
    // A new focus: stop following and bring it into view (retried until the map is ready).
    LaunchedEffect(focus, controller.isReady) {
        when (focus) {
            is MapFocus.Target -> {
                follow = false
                val here = state.position
                val bounds = if (here != null) GeoBounds.of(listOf(LatLon(here.lat, here.lon), LatLon(focus.lat, focus.lon))) else null
                if (bounds != null && bounds.widthMeters < 5_000 && bounds.heightMeters < 5_000) controller.fitBounds(bounds, 160)
                else controller.flyTo(LatLon(focus.lat, focus.lon), 17.0)
            }
            is MapFocus.Area -> {
                follow = false
                if (controller.fitBounds(focus.bounds)) onCloseFocus()
            }
            is MapFocus.Community -> {
                follow = false
                // Like Area: retried until the map is ready, then the layer opens "near" that place.
                if (controller.flyTo(LatLon(focus.lat, focus.lon), 14.0)) {
                    onCommunityFocus(LatLon(focus.lat, focus.lon))
                    onCloseFocus()
                }
            }
            null -> Unit
        }
    }
    // Camera moves asked for by the community layer (fly to a search hit, fit a route, reveal a tapped place).
    val wideScreen = LocalConfiguration.current.screenWidthDp >= 700
    LaunchedEffect(communityCamera, controller) {
        communityCamera.collect { r ->
            follow = false
            val (top, bottom) = if (wideScreen) 0.12f to 0.08f else 0.24f to 0.58f
            when (r) {
                is CameraRequest.FlyTo -> if (controller.flyTo(r.target, maxOf(r.zoom, controller.zoom))) {
                    delay(800)
                    controller.reveal(r.target, topFraction = top, bottomFraction = bottom)
                }
                is CameraRequest.Fit -> controller.fitBounds(r.bounds, 140)
                is CameraRequest.Reveal -> controller.reveal(r.target, topFraction = top, bottomFraction = bottom)
            }
        }
    }
    val surface = LocalMapSurface.current
    val glove = LocalGloveMode.current
    val cColors = remember(state.colorScale) { CommunityColors(state.colorScale) }
    val communityPlugins = rememberCommunityMapPlugins(
        community, cColors, communityActions.onPointClick, communityActions.onStationClick, onRouteClick,
    )
    val lidarPlugin = remember(layers.lidar, lidar) { if (layers.lidar) LidarMapPlugin(lidar) else null }
    val customPlugin = remember { CustomMapPlugin() }
    customPlugin.visible = layers.custom
    LaunchedEffect(customPlugin, state.customLayers, layers.custom) {
        customPlugin.update(if (layers.custom) state.customLayers else emptyList())
    }
    val optionalPlugins = remember(layers.satellite, layers.terrain, layers.tourist, satellite, terrain, tourist) {
        val controllers = buildMap {
            if (layers.satellite) put(MapLayerKind.SATELLITE, satellite)
            if (layers.terrain) put(MapLayerKind.TERRAIN, terrain)
            if (layers.tourist) put(MapLayerKind.TOURIST, tourist)
        }
        if (controllers.isEmpty()) emptyList() else listOf(OptionalMapLayerPlugin(controllers))
    }
    val plugins = remember(communityPlugins, lidarPlugin, customPlugin, optionalPlugins) {
        communityPlugins + listOfNotNull(lidarPlugin) + customPlugin + optionalPlugins
    }
    val optionalAttributions = MapLayerProviders.enabled(layers.toLayerSelection())
        .filterNot { provider ->
            state.baseMap == BaseMap.SATELLITE && provider in setOf(MapLayerProvider.SATELLITE_CZ, MapLayerProvider.SATELLITE_SK)
        }
        .map { provider ->
            Attribution(
                text = stringResource(
                    when (provider) {
                        MapLayerProvider.SATELLITE_CZ -> R.string.ft_map_satellite_attribution_cz
                        MapLayerProvider.SATELLITE_SK -> R.string.ft_map_satellite_attribution_sk
                        MapLayerProvider.SATELLITE_GLOBAL -> R.string.ft_map_satellite_attribution_global
                        MapLayerProvider.TERRAIN_GLOBAL -> R.string.ft_map_terrain_attribution
                        MapLayerProvider.TOURIST_GLOBAL -> R.string.ft_map_tourist_attribution
                    },
                ),
                url = provider.attribution.url,
            )
        }
    val lidarAttributions = if (layers.lidar) LidarSources.ALL.map { provider ->
        Attribution(
            text = stringResource(
                when (provider) {
                    LidarProvider.CZ -> R.string.ft_map_lidar_attribution_cz
                    LidarProvider.SK -> R.string.ft_map_lidar_attribution_sk
                    LidarProvider.PL -> R.string.ft_map_lidar_attribution_pl
                    LidarProvider.DE -> R.string.ft_map_lidar_attribution_de
                    LidarProvider.AT -> R.string.ft_map_lidar_attribution_at
                    LidarProvider.HU -> R.string.ft_map_lidar_attribution_hu
                    LidarProvider.SI -> R.string.ft_map_lidar_attribution_si
                },
            ),
            url = provider.attribution.url,
        )
    } else emptyList()
    val attributions = (community.attributions() + lidarAttributions + optionalAttributions).distinct()
    var showMapData by rememberSaveable { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().semantics { testTag = "map" }) {
        surface(
            MapSurfaceParams(
                state = state,
                controller = controller,
                follow = follow,
                onFollowChange = { follow = it },
                orientation = orientation,
                onOrientationChange = { orientation = it },
                onLongPress = onLongPress,
                onFindClick = onFindClick,
                onDetectorClick = {},
                onViewportChange = { viewport ->
                    lidar.onViewport(viewport)
                    satellite.onViewport(viewport)
                    terrain.onViewport(viewport)
                    tourist.onViewport(viewport)
                    onViewport(viewport)
                },
                gloveMode = glove,
                layers = layers,
                plugins = plugins,
                onMapClick = { at ->
                    // A tap on empty map space dismisses the open non-modal sheet, just like a
                    // pull-down gesture. Marker and control taps are consumed before this callback.
                    if (showLayers) showLayers = false
                    if (community.selection != null) communityActions.onCloseSelection()
                    if (community.panel != Panel.NONE) communityActions.onPanel(Panel.NONE)
                    onMapClick(at)
                },
                // Only the sources that are switched on are credited.
                extraAttributions = attributions,
                lidarEnabled = layers.lidar,
                layerSelection = layers.toLayerSelection(),
            ),
            Modifier.fillMaxSize(),
        )
        // Layers, bottom to top: floating controls → top bar + status → sheets.
        BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            // Landscape phones (even under 700 dp beside a navigation rail) use the side-by-side
            // arrangement too: a full-width bar would leave no height for the control column.
            val wide = maxWidth >= 700.dp || maxWidth > maxHeight
            // M3 bottom sheets already include the system navigation-bar inset through safeDrawing.
            // Do not add another attribution-era margin below the sheet; floating controls keep 16 dp.
            val sheetBottomPadding = 0.dp
            // Wide: the sheet stops under the top bar + status chips (≈ 136 dp) and above the bottom inset.
            val sheetMax = if (wide) (maxHeight - 150.dp - sheetBottomPadding).coerceAtLeast(160.dp) else maxHeight * 0.6f
            val searching = community.enabled && community.search.active
            val sheetOpen = showLayers ||
                (community.enabled && (community.selection != null || community.panel != Panel.NONE || community.intro != null || community.emptyLayer != null))
            // Top: search bar (or a compact actions pill) and one row of status chips under it.
            Column(
                Modifier
                    .align(if (wide) Alignment.TopStart else Alignment.TopCenter)
                    .widthIn(max = if (wide) 456.dp else 640.dp)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (searching) {
                    MapSearchBar(community, communityActions)
                    CommunitySearchResults(community, cColors, communityActions, Modifier.heightIn(max = sheetMax))
                } else {
                    MapTopBar(
                        state = state,
                        community = community,
                        actions = communityActions,
                        layersOpen = showLayers,
                        onLayers = { showLayers = !showLayers },
                        onOpenOfflineMaps = onOpenOfflineMaps,
                        onImportGpx = onImportGpx,
                        onMapData = { showMapData = true },
                    )
                    if (community.enabled) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            LiveValuePill(state)
                            CommunityStatusRow(community, communityActions, nowMs, Modifier.weight(1f, fill = false), showNearMe = false)
                        }
                    }
                }
            }
            val controls = @Composable { m: Modifier ->
                MapFloatingControls(
                    controller = controller,
                    follow = follow,
                    hasPosition = state.position != null,
                    onFollowChange = { follow = it },
                    orientation = orientation,
                    onOrientationChange = { orientation = it },
                    community = community,
                    actions = communityActions,
                    glove = glove,
                    modifier = m,
                )
            }
            val target = focus as? MapFocus.Target
            val bottomContent = @Composable {
                SnackbarHost(snackbar)
                when {
                    showLayers -> MapLayersSheet(
                        layers = layers,
                        onLayers = { layers = it },
                        community = community,
                        communityActions = communityActions,
                        onClose = { showLayers = false },
                        maxHeight = sheetMax,
                        lidarState = lidarState,
                        satelliteState = satelliteState,
                        terrainState = terrainState,
                        touristState = touristState,
                    )
                    community.enabled && (community.selection != null || community.panel != Panel.NONE || community.intro != null || community.emptyLayer != null) ->
                        CommunitySheet(community, cColors, nowMs, communityActions, sheetMax)
                    target != null -> NavigateToFindCard(
                        targetName = target.name,
                        target = LatLon(target.lat, target.lon),
                        position = state.position,
                        accentColor = if (target.isDetector) LevelColors.lost else MaterialTheme.colorScheme.primary,
                        onClose = onCloseFocus,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                    )
                }
            }
            if (wide) {
                // Sheets on the start side, controls on the end side: they never meet.
                controls(Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = 16.dp))
                Column(
                    Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = 4.dp, end = 4.dp, bottom = sheetBottomPadding)
                        .widthIn(max = 448.dp)
                        .fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) { bottomContent() }
            } else {
                // The controls ride above the navigate-to card; a sheet (detail, layers, near me…)
                // takes 60 % of the height, so they step aside while one is open.
                Column(
                    Modifier.align(Alignment.BottomCenter).padding(bottom = sheetBottomPadding).fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AnimatedVisibility(
                        visible = !sheetOpen && !searching,
                        enter = fadeIn() + slideInVertically { it / 4 },
                        exit = fadeOut() + slideOutVertically { it / 4 },
                        modifier = Modifier.align(Alignment.End),
                    ) { controls(Modifier.padding(end = 16.dp, bottom = 16.dp)) }
                    Column(
                        Modifier.padding(horizontal = 4.dp).widthIn(max = 560.dp).fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) { bottomContent() }
                }
            }
        }
    }
    if (showMapData) AttributionDialog(state.baseMap, attributions, onDismiss = { showMapData = false })
}

/**
 * Top of the Map tab. With a community layer on: a full-width search bar ("Search places, routes…")
 * whose trailing actions are Layers and an overflow menu. Without one there is nothing to search
 * (search asks the community servers), so only the live value and a compact actions pill show.
 */
@Composable
private fun MapTopBar(
    state: MapUiState,
    community: CommunityUiState,
    actions: CommunityActions,
    layersOpen: Boolean,
    onLayers: () -> Unit,
    onOpenOfflineMaps: () -> Unit,
    onImportGpx: () -> Unit,
    onMapData: () -> Unit,
) {
    val glove = LocalGloveMode.current
    val height = if (glove) 64.dp else 56.dp
    val barColor = MaterialTheme.colorScheme.surfaceContainerHigh
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (community.enabled) {
            Surface(shape = CircleShape, color = barColor, shadowElevation = 6.dp, modifier = Modifier.weight(1f).heightIn(min = height)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val label = stringResource(CR.string.cm_search_open)
                    Row(
                        Modifier
                            .weight(1f)
                            .heightIn(min = height)
                            .clickable(onClickLabel = label, role = Role.Button, onClick = actions.onSearchOpen)
                            .padding(start = 18.dp, end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.Search, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.width(12.dp))
                        Text(
                            stringResource(R.string.ft_map_search_hint),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    MapBarActions(layersOpen, onLayers, onOpenOfflineMaps, onImportGpx, onMapData, Modifier.padding(end = 4.dp))
                }
            }
        } else {
            LiveValuePill(state)
            Spacer(Modifier.weight(1f))
            Surface(shape = CircleShape, color = barColor, shadowElevation = 6.dp, modifier = Modifier.heightIn(min = height)) {
                MapBarActions(layersOpen, onLayers, onOpenOfflineMaps, onImportGpx, onMapData, Modifier.padding(horizontal = 4.dp))
            }
        }
    }
}

/** Layers (highlighted while its sheet is open) and the overflow menu: offline maps, map data. */
@Composable
private fun MapBarActions(
    layersOpen: Boolean,
    onLayers: () -> Unit,
    onOpenOfflineMaps: () -> Unit,
    onImportGpx: () -> Unit,
    onMapData: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val size = if (LocalGloveMode.current) 56.dp else 48.dp
    var menu by remember { mutableStateOf(false) }
    // Fade the highlight instead of flashing it when the sheet opens or closes (M3E motion).
    val offColors = IconButtonDefaults.iconButtonColors()
    val onColors = IconButtonDefaults.filledIconButtonColors()
    val motion = tween<Color>(MapMotion.StateChangeMs, easing = MapMotion.EmphasizedEasing)
    val container by animateColorAsState(if (layersOpen) onColors.containerColor else offColors.containerColor, motion, label = "layersContainer")
    val content by animateColorAsState(if (layersOpen) onColors.contentColor else offColors.contentColor, motion, label = "layersContent")
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        IconButton(
            onClick = onLayers,
            modifier = Modifier.size(size),
            colors = IconButtonDefaults.iconButtonColors(containerColor = container, contentColor = content),
        ) {
            Icon(Icons.Rounded.Layers, contentDescription = stringResource(R.string.ft_map_layers))
        }
        Box {
            IconButton(onClick = { menu = true }, modifier = Modifier.size(size)) {
                Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.ft_map_more))
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.ft_map_import_gpx)) },
                    leadingIcon = { Icon(Icons.Rounded.UploadFile, null) },
                    onClick = { menu = false; onImportGpx() },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.ft_map_offline)) },
                    leadingIcon = { Icon(Icons.Rounded.DownloadForOffline, null) },
                    onClick = { menu = false; onOpenOfflineMaps() },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.ft_map_data)) },
                    leadingIcon = { Icon(Icons.Rounded.Info, null) },
                    onClick = { menu = false; onMapData() },
                )
            }
        }
    }
}

/**
 * The floating controls at the bottom end: compass (only while rotated), the zoom group, then a
 * row with "Near me" (community layer on) next to the locate / follow FAB.
 */
@Composable
private fun MapFloatingControls(
    controller: SurveyMapController,
    follow: Boolean,
    hasPosition: Boolean,
    onFollowChange: (Boolean) -> Unit,
    orientation: MapOrientation,
    onOrientationChange: (MapOrientation) -> Unit,
    community: CommunityUiState,
    actions: CommunityActions,
    glove: Boolean,
    modifier: Modifier = Modifier,
) {
    val m = MapControlMetrics.of(glove)
    Column(modifier, horizontalAlignment = Alignment.End) {
        MapCompassButton(controller, orientation, onOrientationChange, glove, Modifier.padding(bottom = m.groupGap))
        MapZoomGroup(controller, glove)
        Spacer(Modifier.size(m.groupGap))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(m.groupGap)) {
            if (community.enabled) {
                val on = community.panel == Panel.NEAR_ME
                val cs = MaterialTheme.colorScheme
                // Fade between the picked states instead of flashing the new colour (M3E motion).
                val motion = tween<Color>(MapMotion.StateChangeMs, easing = MapMotion.EmphasizedEasing)
                val container by animateColorAsState(if (on) cs.primary else cs.tertiaryContainer, motion, label = "nearMeContainer")
                val content by animateColorAsState(if (on) cs.onPrimary else cs.onTertiaryContainer, motion, label = "nearMeContent")
                ExtendedFloatingActionButton(
                    onClick = { actions.onPanel(Panel.NEAR_ME) },
                    containerColor = container,
                    contentColor = content,
                    modifier = Modifier.height(m.fab),
                ) {
                    Icon(Icons.Rounded.NearMe, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(CR.string.cm_near_me), style = MaterialTheme.typography.labelLarge, maxLines = 1)
                }
            }
            MapLocateButton(follow, hasPosition, onFollowChange, orientation, onOrientationChange, glove)
        }
    }
}

/** "0.24 µSv/h ●REC" bubble in the level colour while surveying. */
@Composable
private fun LiveValuePill(state: MapUiState) {
    val v = state.liveDoseRateMicroSvH ?: return
    val unit = state.settings.display.doseRateUnit
    val color = LevelColors.of(state.liveLevel)
    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh, shadowElevation = 3.dp) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Surface(shape = CircleShape, color = color, modifier = Modifier.size(12.dp)) {}
            Spacer(Modifier.size(8.dp))
            Text(
                "${LiveFormat.doseRate(v, unit)} ${unit.label}",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            if (state.recording) {
                Spacer(Modifier.size(10.dp))
                Icon(
                    Icons.Rounded.FiberManualRecord,
                    contentDescription = stringResource(R.string.ft_map_recording),
                    tint = LevelColors.danger,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
    }
}

@Composable
private fun AddFindDialog(at: LatLon, onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    var note by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.ft_map_add_find_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    stringResource(R.string.ft_map_add_find_body, LiveFormat.latLon(at.lat, at.lon)),
                    style = MaterialTheme.typography.bodyMedium,
                )
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it.take(200) },
                    label = { Text(stringResource(R.string.ft_map_add_find_note)) },
                    singleLine = true,
                )
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(note.trim()) }) { Text(stringResource(R.string.ft_map_add_find_confirm)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
    )
}

/** Offline map regions (download the visible area, pause/resume/delete). */
@Composable
fun OfflineMapsRoute(onBack: () -> Unit, onShowOnMap: (GeoBounds) -> Unit) {
    val context = LocalContext.current
    val vm = mapViewModel()
    val state by vm.state.collectAsStateWithLifecycle()
    val viewport by vm.viewport.collectAsStateWithLifecycle()
    val lidarState by context.app.graph.lidarLayer.state.collectAsStateWithLifecycle()
    val satelliteState by context.app.graph.satelliteLayer.state.collectAsStateWithLifecycle()
    val terrainState by context.app.graph.terrainLayer.state.collectAsStateWithLifecycle()
    val touristState by context.app.graph.touristLayer.state.collectAsStateWithLifecycle()
    // The map engine is native; if it can't load (unsupported ABI, tests) say so instead of crashing.
    val manager = remember { runCatching { OfflineMapManager.get(context.applicationContext) }.getOrNull() }
    if (manager == null) {
        Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.ft_map_offline_unavailable), style = MaterialTheme.typography.bodyLarge)
                TextButton(onClick = onBack) { Text(stringResource(R.string.ft_action_back)) }
            }
        }
        return
    }
    OfflineRegionsRoute(
        manager = manager,
        baseMap = state.baseMap,
        visibleViewport = viewport,
        onBack = onBack,
        onShowOnMap = onShowOnMap,
        lidarEnabled = lidarState.enabled,
        layerSelection = MapLayerSelection(
            lidar = lidarState.enabled,
            satellite = satelliteState.enabled,
            terrain = terrainState.enabled,
            tourist = touristState.enabled,
        ),
    )
}

package app.fieldtick.ui.map

import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DownloadForOffline
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.NearMe
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.fieldtick.R
import app.fieldtick.app
import app.fieldtick.car.DrivePayloads
import app.fieldtick.community.CommunityGraph
import app.fieldtick.community.R as CR
import app.fieldtick.community.data.CommunityColors
import app.fieldtick.community.data.OwnFind
import app.fieldtick.community.ui.CameraRequest
import app.fieldtick.community.ui.CommunityActions
import app.fieldtick.community.ui.CommunitySheet
import app.fieldtick.community.ui.CommunityStatusRow
import app.fieldtick.community.ui.CommunityUiState
import app.fieldtick.community.ui.LocalCommunityImageLoader
import app.fieldtick.community.ui.Panel
import app.fieldtick.community.ui.attributions
import app.fieldtick.community.ui.rememberCommunityMapPlugins
import app.fieldtick.data.db.EventKinds
import app.fieldtick.designsystem.FtAlertDialog
import app.fieldtick.designsystem.FtDialogConfirmButton
import app.fieldtick.designsystem.FtDialogDismissButton
import app.fieldtick.designsystem.FtSnackbarHost
import app.fieldtick.designsystem.FtTonalButton
import app.fieldtick.designsystem.LocalGloveMode
import app.fieldtick.designsystem.levelColor
import app.fieldtick.designsystem.FtIconButton
import app.fieldtick.designsystem.FtMenu
import app.fieldtick.designsystem.FtMenuItem
import app.fieldtick.designsystem.FtTextField
import app.fieldtick.designsystem.FtSecondaryButton
import app.fieldtick.importer.IncomingImportUri
import app.fieldtick.live.LiveFormat
import app.fieldtick.map.Attribution
import app.fieldtick.map.BaseMap
import app.fieldtick.map.CustomPointInfo
import app.fieldtick.map.CustomPointLookup
import app.fieldtick.map.GeoBounds
import app.fieldtick.map.HeatDetectorChoice
import app.fieldtick.map.HeatHistoryPrefs
import app.fieldtick.map.HeatSessionChoice
import app.fieldtick.map.HistoryHeatSource
import app.fieldtick.map.LatLon
import app.fieldtick.map.LidarFailover
import app.fieldtick.map.LidarLayerController
import app.fieldtick.map.LidarProvider
import app.fieldtick.map.LidarSources
import app.fieldtick.map.MapCameraStore
import app.fieldtick.map.MapLayerController
import app.fieldtick.map.MapLayerKind
import app.fieldtick.map.MapLayerProvider
import app.fieldtick.map.MapLayerProviders
import app.fieldtick.map.MapLayerSelection
import app.fieldtick.map.MapOrientation
import app.fieldtick.map.MapProxy
import app.fieldtick.map.MapStartFraming
import app.fieldtick.map.MapViewport
import app.fieldtick.map.OfflineMapManager
import app.fieldtick.map.SavedCamera
import app.fieldtick.map.StartFraming
import app.fieldtick.map.ui.AttributionDialog
import app.fieldtick.map.ui.CustomMapPlugin
import app.fieldtick.map.wms.WmsOverlayGroup
import app.fieldtick.map.ui.GeologyMapPlugin
import app.fieldtick.map.HistoricCoverage
import app.fieldtick.map.HistoricCoverageProbes
import app.fieldtick.map.HistoricImagery
import app.fieldtick.map.ui.HistoricImageryPlugin
import app.fieldtick.map.ui.WmsOverlayMapPlugin
import app.fieldtick.map.ui.HistoryHeatPlugin
import app.fieldtick.map.ui.LidarMapPlugin
import app.fieldtick.map.ui.MapCompassButton
import app.fieldtick.map.ui.MapControlMetrics
import app.fieldtick.map.ui.MapLocateButton
import app.fieldtick.map.ui.MapMotion
import app.fieldtick.map.ui.MapOverlayPlugin
import app.fieldtick.map.ui.MapZoomGroup
import app.fieldtick.map.ui.NavigateToFindCard
import app.fieldtick.map.ui.OfflineRegionsRoute
import app.fieldtick.map.ui.OptionalMapLayerPlugin
import app.fieldtick.map.ui.PeakMapPlugin
import app.fieldtick.map.ui.PeakPin
import app.fieldtick.map.ui.RevisitMapPlugin
import app.fieldtick.map.ui.RevisitSpot
import app.fieldtick.map.ui.SurveyMap
import app.fieldtick.map.ui.SurveyMapController
import app.fieldtick.map.ui.rememberHeatCells
import app.fieldtick.map.ui.rememberSurveyMapController
import app.fieldtick.map.ui.terrain3d.Terrain3dButtons
import app.fieldtick.map.ui.terrain3d.Terrain3dController
import app.fieldtick.map.ui.terrain3d.Terrain3dHaze
import app.fieldtick.map.ui.terrain3d.Terrain3dSection
import app.fieldtick.map.ui.terrain3d.rememberTerrain3d
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.MapStyle
import app.fieldtick.model.coroutines.runCatchingCancellable
import app.fieldtick.prefs.UiPrefs
import app.fieldtick.prefs.heatHistory
import app.fieldtick.prefs.withHeatHistory
import app.fieldtick.ui.adaptive.aboveHinge
import app.fieldtick.ui.connect.SurveyPermissions
import app.fieldtick.ui.live.FindSavedSnackbarContent
import app.fieldtick.ui.live.FindSavedVisuals
import app.fieldtick.map.layers.LayerId
import app.fieldtick.map.layers.LayerSelection
import app.fieldtick.map.layers.LayerStatusEngine
import app.fieldtick.map.layers.LayerStyles
import app.fieldtick.ui.map.layers.AdvancedPage
import app.fieldtick.ui.map.layers.BaseMapChoice
import app.fieldtick.ui.map.layers.BaseMapTile
import app.fieldtick.ui.map.layers.LayerInputs
import app.fieldtick.ui.map.layers.LayersPillButton
import app.fieldtick.ui.map.layers.LayersScreen
import app.fieldtick.ui.map.layers.StyleActions
import app.fieldtick.ui.map.layers.StylesModel
import app.fieldtick.ui.map.layers.StylesPage
import app.fieldtick.ui.map.layers.applyStyle
import app.fieldtick.ui.map.layers.layerName
import app.fieldtick.ui.map.layers.styleTitle
import app.fieldtick.ui.map.layers.GeologyControls
import app.fieldtick.ui.map.layers.HistoricControls
import app.fieldtick.ui.map.layers.HistoricMapControl
import app.fieldtick.ui.map.layers.OverlaySwitchControls
import app.fieldtick.ui.map.layers.LayerButtons
import app.fieldtick.ui.map.layers.LayerControls
import app.fieldtick.ui.map.layers.LayerSnapshot
import app.fieldtick.ui.map.layers.LayersSheetState
import app.fieldtick.ui.map.layers.LegendRules
import app.fieldtick.ui.map.layers.MapLayerPrefs
import app.fieldtick.ui.map.layers.MapLayersSheetHost
import app.fieldtick.ui.map.layers.MapLegend
import app.fieldtick.ui.map.layers.QuickChipRow
import app.fieldtick.ui.map.layers.QuickChips
import app.fieldtick.ui.map.layers.failingLayers
import app.fieldtick.ui.map.layers.BaseMapFooter
import app.fieldtick.ui.map.layers.labelRes
import app.fieldtick.ui.map.layers.titleRes
import androidx.compose.ui.res.pluralStringResource
import app.fieldtick.ui.map.layers.lidarProviderFor
import app.fieldtick.ui.map.layers.mapLayerPrefs
import app.fieldtick.ui.map.layers.withMapLayerPrefs
import app.fieldtick.ui.map.search.MapSearchSources
import app.fieldtick.ui.map.search.UnifiedMapSearch
import app.fieldtick.ui.settings.startSafely
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Something the map should show when it opens. */
sealed interface MapFocus {
    /** Guide to a point (find, detector) with the navigate-to card. */
    data class Target(
        val lat: Double,
        val lon: Double,
        val name: String,
        val isDetector: Boolean = false,
        /** What is being navigated to (decides the accent and the subtitle); see [NavKind]. */
        val kind: NavKind = if (isDetector) NavKind.DETECTOR else NavKind.PLACE,
        /** Set for a moving target (a group member): [MapViewModel.setLiveTargetPosition] keeps the coordinates current. */
        val liveId: String? = null,
        /** [NavKind.REVISIT_SPOT] only: when the spot was marked (epoch ms), shown in the card's subtitle. */
        val spotWallMs: Long? = null,
    ) : MapFocus

    /** Show an area (offline region). */
    data class Area(val bounds: GeoBounds) : MapFocus

    /** Community data near a place (from a find or a session): switches a community layer on there. */
    data class Community(val lat: Double, val lon: Double) : MapFocus

    /**
     * A group member (Group screen "Show on map", the Live strip): the camera frames the member (and me when near) and their
     * callout opens, once the map knows their position; no navigate card.
     */
    data class Member(val memberId: String) : MapFocus

    /** A waypoint of an imported layer picked in the map search: its details card opens ([ref] = the search item id). */
    data class Waypoint(val ref: String?, val lat: Double, val lon: Double, val name: String) : MapFocus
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
    /** The find whose callout is open (drawn larger, with a halo). */
    val selectedFindId: String? = null,
    /** Where the camera starts (the position the user left it at); null = the map's own default. */
    val initialCenter: LatLon? = null,
    val initialZoom: Double = MapStartFraming.FIX_ZOOM,
    val initialBearing: Double = 0.0,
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
        selectedFindId = p.selectedFindId,
        initialCenter = p.initialCenter,
        initialZoom = p.initialZoom,
        initialBearing = p.initialBearing,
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
fun MapRoute(onOpenFind: (Long) -> Unit, onOpenOfflineMaps: () -> Unit, onOpenImport: () -> Unit = {}, onOpenGroup: (String) -> Unit = {}) {
    val vm = mapViewModel()
    val state by vm.state.collectAsStateWithLifecycle()
    val pending by vm.pendingFind.collectAsStateWithLifecycle()
    val cvm = communityViewModel()
    val communityLoaded by cvm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var voiceNoteFor by rememberSaveable { mutableStateOf<Long?>(null) }
    val res = androidx.compose.ui.platform.LocalResources.current
    val openFind by rememberUpdatedState(onOpenFind)
    // Group mode: friends on the map while an outing runs (empty otherwise), the strip, and "Navigate to" / "Keep".
    val groupGraph = LocalContext.current.app.graph
    val groupState by groupGraph.groupMap.collectAsStateWithLifecycle(initialValue = app.fieldtick.map.GroupMapState.EMPTY)
    val groupStrip by groupGraph.groupUi.liveStrip.collectAsStateWithLifecycle(initialValue = null)
    // Layers sheet: the master "Group" switch and the members switched off (kept on this device only).
    val groupOverlayShown by GroupMapVisibility.shown(LocalContext.current).collectAsStateWithLifecycle()
    val groupHidden by GroupMapVisibility.hidden(LocalContext.current).collectAsStateWithLifecycle()
    val groupOnMap = remember(groupState, groupHidden) { groupState.hiding(groupHidden) }
    LaunchedEffect(groupState.members) { groupState.members.forEach { vm.setLiveTargetPosition(it.id, LatLon(it.lat, it.lon)) } }
    val groupScope = androidx.compose.runtime.rememberCoroutineScope()
    val groupRes = LocalContext.current.resources
    val groupActions = remember(groupState, groupGraph) {
        GroupMapActions(
            onNavigate = { t ->
                when (t) {
                    is GroupNavTarget.Member -> groupState.members.firstOrNull { it.id == t.memberId }?.let { vm.navigateTo(NavTargets.member(it.id, it.name, LatLon(it.lat, it.lon))) }
                    is GroupNavTarget.Find -> groupState.finds.firstOrNull { it.id == t.findId }?.let { vm.navigateTo(NavTargets.find(it.lat, it.lon, it.title)) }
                }
            },
            // Kept: the callout's button turns into "Kept" from the group state. A failure is said, with "Try again".
            onKeepFind = { id ->
                groupScope.launch {
                    keepFindWithRetry(
                        snackbar, groupRes.getString(app.fieldtick.groupui.R.string.ft_grp_keep_failed),
                        groupRes.getString(app.fieldtick.groupui.R.string.ft_grp_try_again),
                    ) { groupGraph.groupUi.keepFind(id) }
                }
            },
            blobs = groupGraph.groupBlobs,
        )
    }
    val uri = LocalUriHandler.current
    val context = LocalContext.current
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull()
            context.app.graph.pendingImportUris.value = listOf(IncomingImportUri(uri, mime))
            onOpenImport()
        }
    }
    // The all-surveys heat map: choices persist in the UI prefs; the cells come from the derived cell cache.
    val uiPrefs by context.app.graph.uiPrefs.prefs.collectAsStateWithLifecycle(initialValue = UiPrefs())
    val heatPrefs = remember(uiPrefs) { uiPrefs.heatHistory() }
    // The layers sheet (styles and Advanced): the switches, pins, LiDAR opacity and section state persist in the UI prefs.
    val layerPrefs = remember(uiPrefs) { uiPrefs.mapLayerPrefs() }
    val heatScope = androidx.compose.runtime.rememberCoroutineScope()
    // Coverage layer, area tools, sweep helper and voice guidance (lives in the activity, not in this screen).
    val coverage = coverageController()
    LaunchedEffect(coverage) {
        coverage.simplified.collect { n ->
            snackbar.showSnackbar(
                res.getString(R.string.ft_cov_area_simplified, app.fieldtick.model.DoseFormat.grouped(n.before.toDouble()), app.fieldtick.model.DoseFormat.grouped(n.after.toDouble())),
                withDismissAction = true,
            )
        }
    }
    // A layer's intro sheet waits while an area tool or the sweep planner is open: it used to pop up over the circle editor
    // (QA pass 1). The layer keeps showIntro, so the sheet appears once the tool is closed.
    val toolActive = coverage.ui.mode != CoverageMode.Idle || coverage.ui.plan != null
    val community = remember(communityLoaded, toolActive) {
        if (toolActive && communityLoaded.intro != null) communityLoaded.copy(layers = communityLoaded.layers.map { it.copy(showIntro = false) }) else communityLoaded
    }
    val heatSource = remember(context) {
        DataHistoryHeatSource({ context.app.graph.dataAsync().heatHistory })
    }
    val heatSessions by androidx.compose.runtime.produceState(emptyList<app.fieldtick.map.HeatSessionChoice>(), heatPrefs.enabled) {
        if (!heatPrefs.enabled) return@produceState
        context.app.graph.dataAsync().sessions.observeSessions().collect { list ->
            // A recording session's sample count changes every flush: not a reason to recompose the whole Map screen.
            val next = heatSessionChoices(list)
            val ongoing = list.filter { it.session.endWallMs == null }.mapTo(HashSet()) { it.session.id }
            if (!sameHeatSessionChoices(value, next, ongoing)) value = next
        }
    }
    val heatDetectors by androidx.compose.runtime.produceState(emptyList<app.fieldtick.map.HeatDetectorChoice>(), heatPrefs.enabled, heatSessions.size) {
        if (!heatPrefs.enabled) return@produceState
        value = context.app.graph.dataAsync().heatHistory.detectors().map {
            app.fieldtick.map.HeatDetectorChoice(it.deviceKey, listOf(it.model, it.serial).filter { p -> p.isNotBlank() }.joinToString(" ").ifBlank { it.deviceKey })
        }
    }
    val images = remember { CommunityGraph.imageLoader(context.applicationContext, CommunitySources.all(context.applicationContext)) }
    LaunchedEffect(vm) {
        // The find bar of the previous find must never stay (or queue) behind a new one: its Undo / visibility buttons
        // are bound to that find's id. A new find cancels the old bar's job (which dismisses it) before showing its own.
        var findBar: kotlinx.coroutines.Job? = null
        vm.messages.collect { m ->
            when (m) {
                is MapMessage.FindSaved -> {
                    findBar?.cancel()
                    snackbar.currentSnackbarData?.dismiss()
                    findBar = launch {
                        val result = snackbar.showSnackbar(FindSavedVisuals(res.getString(R.string.ft_map_find_saved), m.findId))
                        if (result == SnackbarResult.ActionPerformed) openFind(m.findId)
                    }
                }
                MapMessage.FindUndone -> snackbar.showSnackbar(res.getString(R.string.ft_map_find_undone))
                MapMessage.FindNotSaved -> snackbar.showSnackbar(res.getString(R.string.ft_map_find_not_saved), withDismissAction = true)
            }
        }
    }
    // A custom layer whose file is missing/corrupt/too big is skipped; tell the user which one(s).
    val failedLayers = state.failedCustomLayers
    LaunchedEffect(failedLayers) {
        if (failedLayers.isNotEmpty()) {
            snackbar.showSnackbar(
                res.getString(R.string.ft_map_custom_layers_failed, failedLayers.joinToString(", ")),
                withDismissAction = true,
            )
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
            onAreaClick = { src, id -> cvm.selectArea(src, id) },
            // A community zone becomes a sweep area (saved once; its panel opens, where "Plan a sweep" starts).
            onPlanSweep = { name, rings, sourceName ->
                fun ring(r: List<LatLon>) = r.map { app.fieldtick.model.coverage.GeoPoint(it.lat, it.lon) }
                cvm.clearSelection()
                coverage.useExternalArea(name, app.fieldtick.model.coverage.GeoPolygon(ring(rings.first()), rings.drop(1).map(::ring)), sourceName)
            },
            onFitRoute = cvm::fitRoute,
            onNeedNames = cvm::requestPointNames,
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
            onRouteScrub = cvm::setRouteScrub,
        )
    }
    // Photos of community records (only from the sources' declared photo hosts).
    val hiddenAreaLayers by androidx.compose.runtime.produceState(emptySet<String>()) {
        context.app.graph.dataAsync().mapLayers.observeOptions().collect { opts ->
            value = opts.filterValues { !it.showAreas }.keys.mapTo(HashSet()) { it.toString() }
        }
    }
    CompositionLocalProvider(LocalCommunityImageLoader provides images) {
        MapContent(
            hiddenAreaLayers = hiddenAreaLayers,
            state = state,
            onFindClick = { id -> id.toLongOrNull()?.let(onOpenFind) },
            onLongPress = vm::onLongPress,
            onViewport = { v -> vm.onViewport(v); cvm.onViewport(v) },
            cameraStore = remember { MapCameraStore.get(context.applicationContext) },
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
            onUndoFind = vm::undoFind,
            onVoiceNote = { voiceNoteFor = it },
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
            layerPrefs = layerPrefs,
            terrain3dEnabled = uiPrefs.map3dEnabled,
            terrain3dExaggeration = uiPrefs.map3dExaggeration,
            onTerrain3d = { on, strength -> heatScope.launch { runCatchingCancellable { context.app.graph.uiPrefs.update { it.copy(map3dEnabled = on, map3dExaggeration = strength) } } } },
            onLayerPrefs = { change -> heatScope.launch { runCatchingCancellable { context.app.graph.uiPrefs.update { it.withMapLayerPrefs(change(it.mapLayerPrefs())) } } } },
            // The Settings screen writes the same value (map.style): tiles and the Settings row always agree.
            onBaseMapStyle = { style -> heatScope.launch { runCatchingCancellable { context.app.graph.updateSettings { it.copy(map = it.map.copy(style = style)) } } } },
            heat = heatPrefs,
            onHeat = { next -> heatScope.launch { runCatchingCancellable { context.app.graph.uiPrefs.update { it.withHeatHistory(next) } } } },
            heatSource = heatSource,
            heatSessions = heatSessions,
            heatDetectors = heatDetectors,
            coverage = coverage,
            onNavigateTo = vm::navigateTo,
            group = groupOnMap,
            groupVisible = groupOverlayShown,
            groupStrip = groupStrip,
            groupActions = groupActions,
            onOpenGroup = { groupStrip?.groupId?.let(onOpenGroup) },
        )
    }
    voiceNoteFor?.let { id -> app.fieldtick.ui.live.VoiceNoteSheet(id) { voiceNoteFor = null } }
    val shareLocationFromMap = app.fieldtick.ui.location.LocalShareLocation.current
    pending?.let { at ->
        val placed = stringResource(R.string.ft_map_find_placed)
        val pointName = stringResource(R.string.ft_nav_name_map_point)
        AddFindDialog(
            at,
            onConfirm = { note -> vm.confirmPendingFind(note, placed) },
            onDismiss = vm::cancelPendingFind,
            onNavigate = { vm.navigateToPending(pointName) },
            onShare = {
                vm.cancelPendingFind()
                shareLocationFromMap(app.fieldtick.ui.location.ShareLocationRequest(at.lat, at.lon, null))
            },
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
    /** Remembers the camera across tab switches, sheets, rotation and process death; null in tests. */
    cameraStore: MapCameraStore? = null,
    onImportGpx: () -> Unit = {},
    snackbar: SnackbarHostState = remember { SnackbarHostState() },
    onUndoFind: (Long) -> Unit = {},
    onVoiceNote: (Long) -> Unit = {},
    community: CommunityUiState = CommunityUiState(),
    communityActions: CommunityActions = CommunityActions(),
    onRouteClick: (sourceId: String, routeId: Long) -> Unit = { _, _ -> },
    communityCamera: Flow<CameraRequest> = emptyFlow(),
    onCommunityFocus: (LatLon) -> Unit = {},
    onMapClick: (LatLon) -> Unit = {},
    nowMs: Long = System.currentTimeMillis(),
    initialLayers: MapLayers = MapLayers(),
    layersOpen: Boolean = false,
    /** Which screen [layersOpen] opens. */
    layersScreen: LayersScreen = LayersScreen.STYLES,
    /** Persisted layer choices (own-data switches, pins, LiDAR opacity, section/legend state) and how to change them atomically. */
    layerPrefs: MapLayerPrefs = MapLayerPrefs(),
    onLayerPrefs: ((MapLayerPrefs) -> MapLayerPrefs) -> Unit = {},
    /** The tilted 3D view (Advanced > Terrain): the saved switch and relief strength, and how to change them. */
    terrain3dEnabled: Boolean = false,
    terrain3dExaggeration: Float = app.fieldtick.map.terrain3d.Terrain3d.DEFAULT_EXAGGERATION,
    onTerrain3d: (Boolean, Float) -> Unit = { _, _ -> },
    /** The base map style the Settings screen also writes (`map.style`). */
    onBaseMapStyle: (MapStyle) -> Unit = {},
    lidarController: LidarLayerController? = null,
    satelliteController: MapLayerController? = null,
    terrainController: MapLayerController? = null,
    touristController: MapLayerController? = null,
    /** All-surveys heat map: the user's choices, where its cells come from and what the filters can offer. */
    heat: HeatHistoryPrefs = HeatHistoryPrefs(),
    onHeat: (HeatHistoryPrefs) -> Unit = {},
    heatSource: HistoryHeatSource? = null,
    heatSessions: List<HeatSessionChoice> = emptyList(),
    heatDetectors: List<HeatDetectorChoice> = emptyList(),
    /** Stored ids (as strings) of custom layers whose areas the user switched off. */
    hiddenAreaLayers: Set<String> = emptySet(),
    /** Coverage layer, area tools, sweep helper and voice guidance; null in tests that do not need them. */
    coverage: CoverageSweepController? = null,
    /** Start guiding to a find, an imported waypoint or any other point (the navigate-to card). */
    onNavigateTo: (MapFocus.Target) -> Unit = {},
    /** Group mode: friends' positions, tracks, finds and alarms (empty = no outing), the strip above the map and the callout hooks. */
    group: app.fieldtick.map.GroupMapState = app.fieldtick.map.GroupMapState.EMPTY,
    groupStrip: app.fieldtick.groupui.model.GroupStripUi? = null,
    groupVisible: Boolean = true,
    groupActions: GroupMapActions = GroupMapActions(),
    onOpenGroup: () -> Unit = {},
) {
    val lidar = remember(lidarController) { lidarController ?: LidarLayerController() }
    val satellite = remember(satelliteController) { satelliteController ?: MapLayerController(MapLayerKind.SATELLITE) }
    val terrain = remember(terrainController) { terrainController ?: MapLayerController(MapLayerKind.TERRAIN) }
    val tourist = remember(touristController) { touristController ?: MapLayerController(MapLayerKind.TOURIST) }
    val controller = rememberSurveyMapController()
    val locateContext = LocalContext.current
    val locateResources = androidx.compose.ui.platform.LocalResources.current
    val locateScope = androidx.compose.runtime.rememberCoroutineScope()
    val locationGate = app.fieldtick.ui.permissions.rememberPermissionGate()
    // The locate button is dimmed without a position: explain why just in time (rationale sheet, then the system
    // dialog, or the settings page after a permanent denial); with permission it is only waiting for a fix.
    val onLocateUnavailable: () -> Unit = {
        val granted = SurveyPermissions.location.any { SurveyPermissions.granted(locateContext, it) }
        if (granted) {
            locateScope.launch { snackbar.showSnackbar(locateResources.getString(R.string.ft_map_locate_waiting)) }
        } else {
            locationGate.ask(app.fieldtick.ui.permissions.JitFeature.LOCATION) { out ->
                if (!out.allGranted()) locateScope.launch { snackbar.showSnackbar(locateResources.getString(R.string.ft_map_locate_no_permission)) }
            }
        }
    }
    // Back where the user left it: a restored camera also restores whether it was following the position.
    val restoredCamera = (MapStartFraming.decide(cameraStore?.last, null, emptyList()) as? StartFraming.Restore)?.camera
    var follow by rememberSaveable { mutableStateOf(restoredCamera?.follow ?: true) }
    var orientation by rememberSaveable { mutableStateOf(MapOrientation.NORTH_UP) }
    // The raw switches: restored over rotation, seeded from the persisted prefs and the controllers; satellite is NOT one of them any more
    // (it is part of the base map choice, see [BaseMapChoice]) and only ever holds an old restored value until it is migrated below.
    var layerState by rememberSaveable(stateSaver = MapLayersSaver) {
        mutableStateOf(
            initialLayers.copy(
                lidar = initialLayers.lidar || lidar.state.value.enabled || layerPrefs.lidar,
                terrain = initialLayers.terrain || terrain.state.value.enabled || layerPrefs.terrain,
                tourist = (initialLayers.tourist || tourist.state.value.enabled || layerPrefs.tourist) && !layerPrefs.historic,
            ),
        )
    }
    val baseStyle = state.settings.map.style
    val baseChoice = BaseMapChoice(baseStyle, layerState.tourist, layerPrefs.historic)
    val layers = remember(layerState, baseChoice) { layerState.copy(satellite = baseChoice.satelliteOverlay) }
    // The saved prefs arrive a moment after the first frame: adopt them when they differ from what this screen started with.
    var adoptedPrefs by remember { mutableStateOf(layerPrefs) }
    var legendOpen by rememberSaveable { mutableStateOf(layerPrefs.legendOpen) }
    LaunchedEffect(layerPrefs) {
        if (layerPrefs != adoptedPrefs) {
            adoptedPrefs = layerPrefs
            legendOpen = layerPrefs.legendOpen
            layerState = layerState.copy(
                track = layerPrefs.track, heat = layerPrefs.heat, finds = layerPrefs.finds, custom = layerPrefs.custom,
                lidar = layerPrefs.lidar, terrain = layerPrefs.terrain, tourist = layerPrefs.tourist,
            )
        }
    }
    // Old saved state could hold both the historic and the tourist background: historic wins, stored once (the UI never sets both).
    LaunchedEffect(layerPrefs.historic, layerPrefs.tourist) {
        if (layerPrefs.historic && layerPrefs.tourist) {
            layerState = layerState.copy(tourist = false)
            onLayerPrefs { it.migrateBackground() }
        }
    }
    // Old saved state: "satellite overlay on" over another style is the Satellite style now (once; Settings keeps the user's value after).
    LaunchedEffect(Unit) {
        if (layerState.satellite) {
            val migrated = BaseMapChoice.migrate(baseStyle, layerState)
            if (migrated.style != baseStyle) onBaseMapStyle(migrated.style)
            layerState = layerState.copy(satellite = false)
        }
    }
    val setLayers: (MapLayers) -> Unit = { next ->
        val stored = next.copy(satellite = false)
        layerState = stored
        onLayerPrefs { it.withLayers(stored) }
    }
    var showLayers by rememberSaveable { mutableStateOf(layersOpen) }
    // The unified search (own data, offline gazetteer, online places, coordinates, community) replaces the top bar while open.
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var layersScreenState by rememberSaveable { mutableStateOf(layersScreen) }
    val pressLayers: () -> Unit = {
        val next = LayersSheetState(showLayers, layersScreenState).press()
        showLayers = next.open
        layersScreenState = next.screen
    }
    var liveLidarOpacity by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(layerPrefs.lidarOpacity) { liveLidarOpacity = null }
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
    BackHandler(enabled = showLayers || searchOpen || (community.enabled && (community.search.active || community.selection != null || community.panel != Panel.NONE))) {
        when {
            showLayers -> showLayers = false
            searchOpen -> { searchOpen = false; communityActions.onSearchClose() }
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
            // framed further down, where the group state and the member callout are known
            is MapFocus.Member -> follow = false
            // Opened straight from the search (never a stored focus).
            is MapFocus.Waypoint -> Unit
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
    // The follow switch is part of the remembered camera (a tab switch while following comes back following).
    LaunchedEffect(follow) { cameraStore?.last?.let { cameraStore.save(it.copy(follow = follow)) } }
    // First open without a remembered camera: show the whole session track if there is one, else zoom in on the
    // user's fix. Waits briefly so a track that is still loading wins over the bare fix; never fights a user who
    // already moved the map (follow off) or a focus request.
    var framed by rememberSaveable { mutableStateOf(restoredCamera != null) }
    LaunchedEffect(controller.isReady, state.position != null, state.track.size >= MapStartFraming.MIN_TRACK_POINTS, framed, focus) {
        if (framed || !controller.isReady || focus != null || !follow) return@LaunchedEffect
        delay(500)
        when (val f = MapStartFraming.decide(null, state.position?.let { LatLon(it.lat, it.lon) }, state.track.map { LatLon(it.lat, it.lon) })) {
            is StartFraming.FitTrack -> { follow = false; framed = controller.fitBounds(f.bounds, 140) }
            is StartFraming.ZoomToFix -> framed = controller.flyTo(f.at, f.zoom)
            else -> Unit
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
        community, cColors, communityActions.onPointClick, communityActions.onStationClick, onRouteClick, communityActions.onAreaClick,
    )
    val lidarPlugin = remember(layers.lidar, lidar) { if (layers.lidar) LidarMapPlugin(lidar) else null }
    // Live while the slider is dragged (written to the layers the style already holds), persisted on release.
    SideEffect { lidarPlugin?.opacity = liveLidarOpacity ?: layerPrefs.lidarOpacity }
    val customPlugin = remember { CustomMapPlugin() }
    customPlugin.visible = layers.custom
    val density = androidx.compose.ui.platform.LocalDensity.current.density
    SideEffect {
        // Cluster count badges: drawn for this screen density, decimal separator of the user's language ("1,2k").
        customPlugin.density = density
        customPlugin.decimalSeparator = java.text.DecimalFormatSymbols.getInstance().decimalSeparator
    }
    // Per-layer "show areas" switch: a style filter, so it is applied instantly and never rebuilds a layer.
    customPlugin.hiddenAreaLayers = hiddenAreaLayers
    var customPoint by remember { mutableStateOf<CustomPointInfo?>(null) }
    val pointContext = LocalContext.current
    val pointScope = androidx.compose.runtime.rememberCoroutineScope()
    // Photos an imported file links to: fetched from the file's own host only when a point's details are open.
    val importedPhotos = remember(pointContext) { CommunityGraph.importedPhotoLoader(pointContext.applicationContext) }
    val openPointLink: (String) -> Unit = { url ->
        // Only http(s) ever reaches here (PointLinks.safeUrl); the browser, not the app, makes the request.
        if (app.fieldtick.export.PointLinks.safeUrl(url) != null) {
            val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, url.toUri())
                .addCategory(android.content.Intent.CATEGORY_BROWSABLE)
            pointContext.startSafely(intent)
        }
    }
    SideEffect { customPlugin.onPointTap = { customPoint = it } }
    LaunchedEffect(customPlugin, state.customLayers, layers.custom) {
        customPlugin.update(if (layers.custom) state.customLayers else emptyList())
    }
    // Big layers: only the visible slice of their on-disk index is handed to the map, re-queried on camera idle.
    LaunchedEffect(customPlugin, state.indexedCustomLayers, layers.custom) {
        customPlugin.runIndexed(if (layers.custom) state.indexedCustomLayers else emptyList())
    }
    val optionalPlugins = remember(layers.satellite, layers.terrain, layers.tourist, satellite, terrain, tourist) {
        val controllers = buildMap {
            if (layers.satellite) put(MapLayerKind.SATELLITE, satellite)
            if (layers.terrain) put(MapLayerKind.TERRAIN, terrain)
            if (layers.tourist) put(MapLayerKind.TOURIST, tourist)
        }
        if (controllers.isEmpty()) emptyList() else listOf(OptionalMapLayerPlugin(controllers))
    }
    // The history heat map: cells of the visible area at a zoom-matched resolution, drawn above the other plugins.
    val historyPlugin = remember { HistoryHeatPlugin() }
    historyPlugin.visible = heat.enabled
    var liveHeatOpacity by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(heat.opacity) { liveHeatOpacity = null }
    historyPlugin.opacity = liveHeatOpacity ?: heat.opacity
    var heatViewport by remember { mutableStateOf<MapViewport?>(null) }
    var heatStatus by remember { mutableStateOf(HeatStatus.IDLE) }
    var heatTick by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    // While recording the cache grows: re-read every half minute (a no-op read when nothing is new).
    LaunchedEffect(heat.enabled, state.recording) {
        while (heat.enabled && state.recording) {
            delay(30_000)
            heatTick++
        }
    }
    LaunchedEffect(historyPlugin, heat.enabled, heat.stat, heat.rangeDays, heat.deviceKey, heat.sessionIds, state.colorScale, heatViewport, heatSource, heatTick) {
        val viewport = heatViewport
        if (!heat.enabled || heatSource == null || viewport == null) {
            if (!heat.enabled) historyPlugin.clear()
            heatStatus = HeatStatus.IDLE
            return@LaunchedEffect
        }
        delay(150) // camera still settling: a newer viewport cancels this one
        heatStatus = HeatStatus.UPDATING
        try {
            val result = heatSource.load(viewport.bounds, viewport.zoom, heat)
            historyPlugin.update(result, state.colorScale, heat.stat)
            heatStatus = if (result.cells.isEmpty()) HeatStatus.EMPTY else HeatStatus.IDLE
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("HeatHistory", "heat map load failed", e)
            heatStatus = HeatStatus.IDLE
        }
    }
    // Satellite / terrain / LIDAR rasters are installed when switched on, after the heat layer: lift it above them.
    LaunchedEffect(historyPlugin, lidarPlugin, optionalPlugins) {
        delay(400)
        historyPlugin.raise()
        coverage?.plugin?.raise()
    }
    if (coverage != null) {
        val cs = MaterialTheme.colorScheme
        SideEffect {
            coverage.colors = CoverageColors(
                me = cs.primary.toArgb(),
                done = cs.outline.toArgb(),
                area = cs.primary.toArgb(),
                others = listOf(cs.tertiary.toArgb(), cs.secondary.toArgb(), cs.error.toArgb(), 0xFF2E7D32.toInt()),
            )
        }
        LaunchedEffect(coverage, state.position) { coverage.onPosition(state.position) }
        val groupAreaLabel = stringResource(R.string.ft_cov_group_area)
        SideEffect { coverage.groupAreaName = groupAreaLabel }
    }
    val latestState by rememberUpdatedState(state)
    if (coverage != null) {
        // Tapping a sweep line (group claims) and picking an imported area need things only this screen knows.
        SideEffect {
            coverage.findImported = { at ->
                val st = latestState
                ImportedAreas.at(at.lat, at.lon, st.customLayers, st.indexedCustomLayers, hiddenAreaLayers.mapNotNull { it.toLongOrNull() }.toSet())
            }
        }
        androidx.compose.runtime.DisposableEffect(coverage) {
            coverage.plugin.onLineTap = { i -> coverage.onLineTapped(i) }
            onDispose { coverage.plugin.onLineTap = null }
        }
    }
    var groupSelection by remember { mutableStateOf<GroupSelection?>(null) }
    val groupPlugin = rememberGroupPlugin(group, groupVisible) { groupSelection = it }
    // The map opened for one member (Group screen, the Live strip, a chip of the strip here): frame them (and me when near) and
    // open their callout (e2e round 2: the camera stayed where it was, once hundreds of km away). False until the map is ready.
    val latestGroup by rememberUpdatedState(group)
    fun showMember(id: String): Boolean {
        val m = latestGroup.members.firstOrNull { it.id == id } ?: return false
        follow = false
        groupSelection = GroupSelection.OfMember(id)
        return controller.fitBounds(GroupMapFraming.memberBounds(LatLon(m.lat, m.lon), state.position?.let { LatLon(it.lat, it.lon) }), 160)
    }
    val memberFocus = focus as? MapFocus.Member
    val memberKnown = memberFocus != null && group.members.any { it.id == memberFocus.memberId }
    val memberFocusName = memberFocus?.let { f -> groupStrip?.members?.firstOrNull { it.id == f.memberId }?.name }
    LaunchedEffect(memberFocus, memberKnown, controller.isReady) {
        val f = memberFocus ?: return@LaunchedEffect
        if (memberKnown) {
            if (showMember(f.memberId)) onCloseFocus()
        } else {
            // no position of theirs on this phone yet (just joined, Ghost, out of range): wait a moment, then say so
            delay(GroupMapFraming.WAIT_MS)
            onCloseFocus()
            memberFocusName?.let { name -> locateScope.launch { snackbar.showSnackbar(locateResources.getString(R.string.ft_grpmap_no_position, name)) } }
        }
    }
    // "Show on map" from a friend's-find notification: open that find's callout once it is in the group state.
    val pendingFindFlow = LocalContext.current.app.graph.pendingGroupFind
    val pendingGroupFind by pendingFindFlow.collectAsStateWithLifecycle()
    LaunchedEffect(pendingGroupFind, group.finds) {
        val id = pendingGroupFind ?: return@LaunchedEffect
        if (group.finds.any { it.id == id }) {
            groupSelection = GroupSelection.OfFind(id)
            pendingFindFlow.value = null
        }
    }
    var selectedFindId by rememberSaveable { mutableStateOf<String?>(null) }
    val selectedFind = if (layers.finds) state.finds.firstOrNull { it.id == selectedFindId } else null
    val terrain3d = rememberTerrain3d(terrain3dEnabled, terrain3dExaggeration)
    // Spots marked in car mode ("to revisit"): their own flag marker, a tap starts Navigate to.
    val revisitPlugin = remember { RevisitMapPlugin() }
    val revisitDensity = androidx.compose.ui.platform.LocalDensity.current.density
    SideEffect { revisitPlugin.density = revisitDensity }
    val latestNavigateTo by rememberUpdatedState(onNavigateTo)
    SideEffect {
        revisitPlugin.onSpotTap = { spot -> latestNavigateTo(NavTargets.revisitSpot(spot.lat, spot.lon, spot.name, spot.wallMs)) }
    }
    LaunchedEffect(revisitPlugin, state.recording) {
        revisitPlugin.update(
            runCatchingCancellable {
                val rows = locateContext.app.graph.dataAsync().database.eventDao().payloadsOfKind(EventKinds.REVISIT)
                val counters = HashMap<Long, Int>()
                rows.mapNotNull { r ->
                    val pin = DrivePayloads.parsePin(r.wallMs, r.payload) ?: return@mapNotNull null
                    val n = (counters[r.sessionId] ?: 0) + 1
                    counters[r.sessionId] = n
                    RevisitSpot("${r.sessionId}:$n", pin.lat, pin.lon, locateResources.getString(R.string.car_spot_n, n), pin.wallMs)
                }
            }.getOrDefault(emptyList()),
        )
    }
    // The peak locator's estimated peak: a dashed circle and pin; a tap starts "Navigate to" it.
    val peakPlugin = remember { PeakMapPlugin() }
    SideEffect { peakPlugin.density = revisitDensity }
    val peakName = stringResource(R.string.ft_nav_name_peak)
    SideEffect { peakPlugin.onPinTap = { p -> latestNavigateTo(NavTargets.peak(p.lat, p.lon, peakName)) } }
    val peakPin by remember {
        locateContext.app.graph.state
            .map { s -> s.peak.estimate?.let { PeakPin(it.lat, it.lon, it.radiusM) } }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = null)
    LaunchedEffect(peakPlugin, peakPin) { peakPlugin.update(peakPin) }
    val peakScope = androidx.compose.runtime.rememberCoroutineScope()
    // Geology overlay (Macrostrat): tiles only while it is on; a tap on empty map asks for the rock unit at that point.
    val geologyOn = layerPrefs.geology
    var liveGeologyOpacity by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(layerPrefs.geologyOpacity) { liveGeologyOpacity = null }
    val geologyPlugin = remember(geologyOn) { if (geologyOn) GeologyMapPlugin() else null }
    SideEffect { geologyPlugin?.opacity = liveGeologyOpacity ?: layerPrefs.geologyOpacity }
    val geologyScope = androidx.compose.runtime.rememberCoroutineScope()
    val geologyId = remember { GeologyIdentifyController.create(locateContext.applicationContext, geologyScope) }
    LaunchedEffect(geologyOn) { if (!geologyOn) geologyId.dismiss() }
    SideEffect {
        geologyPlugin?.onTap = { lat, lon, zoom ->
            // Not while something else owns the bottom area (a sheet, a callout, an area tool): that tap only closes it.
            val busy = showLayers || selectedFindId != null || customPoint != null || groupSelection != null ||
                (latestState.focus as? MapFocus.Target) != null || community.selection != null || community.panel != Panel.NONE ||
                (coverage?.ui?.let { it.mode != CoverageMode.Idle || it.areasOpen || it.sweep != null } == true)
            if (!busy) geologyId.identify(lat, lon, zoom.roundToInt())
            else if (geologyId.state != GeologyCardState.Hidden) geologyId.dismiss()
        }
    }
    // Historic imagery (timeline): one epoch at a time, the one the shared prefs choose (or the nearest year available in view).
    var liveHistoricOpacity by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(layerPrefs.historicOpacity) { liveHistoricOpacity = null }
    // Archive years with no imagery in the view are probed (only while the layer is on, after the camera rests) and left off the timeline.
    val coverageRepository = HistoricCoverageProbes.repository
    val coverageCell = if (layerPrefs.historic) HistoricCoverage.cellOf(heatViewport?.bounds, heatViewport?.zoom) else null
    var coverageTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(coverageCell) {
        val cell = coverageCell ?: return@LaunchedEffect
        delay(HistoricCoverage.DEBOUNCE_MS)
        if (coverageRepository.probe(cell, HistoricImagery.availableFor(cell.bounds))) coverageTick++
    }
    val historicNoData = remember(coverageCell, coverageTick) { coverageCell?.let { coverageRepository.noData(it, HistoricImagery.EPOCHS) }.orEmpty() }
    val historicControls = HistoricControls.of(layerPrefs, heatViewport, onLayerPrefs, { liveHistoricOpacity = it }, liveHistoricOpacity ?: layerPrefs.historicOpacity, historicNoData)
    val historicEpoch = if (historicControls.enabled) historicControls.drawn else null
    val historicPlugin = remember(historicEpoch?.id, historicControls.roadsOnTop) { historicEpoch?.let { HistoricImageryPlugin(it, historicControls.roadsOnTop) } }
    SideEffect { historicPlugin?.opacity = historicControls.opacity }
    // Czech protected areas (AOPK ČR): tiles only while it is on.
    val protectedOn = layerPrefs.protectedAreas
    val protectedPlugin = remember(protectedOn) { if (protectedOn) WmsOverlayMapPlugin(WmsOverlayGroup.PROTECTED_AREAS) else null }
    // ČÚZK cadastral parcels and ZABAGED contour lines: thin lines that draw above the base map, the old imagery and the relief rasters.
    val cadastreOn = layerPrefs.cadastre
    val cadastrePlugin = remember(cadastreOn) { if (cadastreOn) WmsOverlayMapPlugin(WmsOverlayGroup.CADASTRE) else null }
    val contoursOn = layerPrefs.contours
    val contoursPlugin = remember(contoursOn) { if (contoursOn) WmsOverlayMapPlugin(WmsOverlayGroup.CONTOURS) else null }
    val plugins = remember(communityPlugins, lidarPlugin, customPlugin, optionalPlugins, historyPlugin, groupPlugin, coverage, terrain3d, revisitPlugin, peakPlugin, geologyPlugin, historicPlugin, protectedPlugin, cadastrePlugin, contoursPlugin) {
        // The coverage plugin goes last: it draws on top and gets the taps first while an area is being drawn.
        // The geology overlay sits low and its tap handler runs last, so everything else wins the tap.
        // The historic imagery is a background: it comes first, so geology and the protected-area hatching always draw over it.
        listOfNotNull(historicPlugin, geologyPlugin, protectedPlugin) + listOf(terrain3d.mapPlugin) + communityPlugins + listOfNotNull(lidarPlugin) + customPlugin + optionalPlugins + listOfNotNull(contoursPlugin, cadastrePlugin) + historyPlugin + groupPlugin + revisitPlugin + peakPlugin + listOfNotNull(coverage?.plugin)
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
    val lidarOnFallback by LidarFailover.shared.onFallback.collectAsStateWithLifecycle()
    val lidarAttributions = if (layers.lidar) LidarSources.ALL.map { provider ->
        val onFallback = provider.id in lidarOnFallback && provider.fallback != null
        Attribution(
            text = stringResource(
                when (provider) {
                    LidarProvider.CZ -> R.string.ft_map_lidar_attribution_cz
                    LidarProvider.SK ->
                        if (onFallback) R.string.ft_map_lidar_attribution_sk_fallback else R.string.ft_map_lidar_attribution_sk
                    LidarProvider.PL -> R.string.ft_map_lidar_attribution_pl
                    LidarProvider.DE -> R.string.ft_map_lidar_attribution_de
                    LidarProvider.AT -> R.string.ft_map_lidar_attribution_at
                    LidarProvider.HU -> R.string.ft_map_lidar_attribution_hu
                    LidarProvider.SI -> R.string.ft_map_lidar_attribution_si
                    LidarProvider.CH -> R.string.ft_map_lidar_attribution_ch
                    LidarProvider.FR -> R.string.ft_map_lidar_attribution_fr
                    LidarProvider.ES -> R.string.ft_map_lidar_attribution_es
                    LidarProvider.BE_FL -> R.string.ft_map_lidar_attribution_be_fl
                    LidarProvider.BE_WA -> R.string.ft_map_lidar_attribution_be_wa
                    LidarProvider.GB -> R.string.ft_map_lidar_attribution_gb
                    LidarProvider.NL -> R.string.ft_map_lidar_attribution_nl
                    LidarProvider.IT_BZ -> R.string.ft_map_lidar_attribution_it_bz
                },
            ),
            url = if (onFallback) provider.fallback!!.attribution.url else provider.attribution.url,
        )
    } else emptyList()
    val geologyAttributions = if (geologyOn) listOf(Attribution(stringResource(R.string.ft_geo_attribution), "https://tiles.macrostrat.org/")) else emptyList()
    val historicLanguage = app.fieldtick.ui.map.layers.historicLanguage()
    val historicAttributions = historicEpoch?.let { listOf(Attribution(it.attribution.resolve(historicLanguage), it.attributionUrl)) }.orEmpty()
    val protectedAttributions = if (protectedOn) listOf(Attribution(stringResource(R.string.ft_protected_attribution), WmsOverlayGroup.PROTECTED_AREAS.attributionUrl)) else emptyList()
    val cuzkOverlayAttributions = buildList {
        if (cadastreOn) add(Attribution(stringResource(R.string.ft_cadastre_attribution), WmsOverlayGroup.CADASTRE.attributionUrl))
        if (contoursOn) add(Attribution(stringResource(R.string.ft_contours_attribution), WmsOverlayGroup.CONTOURS.attributionUrl))
    }
    val attributions = (community.attributions() + lidarAttributions + optionalAttributions + geologyAttributions + historicAttributions + protectedAttributions + cuzkOverlayAttributions).distinct()
    var showMapData by rememberSaveable { mutableStateOf(false) }
    // An area tool, the plan preview or the saved-areas list took over: the layers sheet makes room for it.
    LaunchedEffect(coverage?.ui?.mode, coverage?.ui?.areasOpen) {
        val ui = coverage?.ui
        if (ui != null && (ui.mode != CoverageMode.Idle || ui.areasOpen)) showLayers = false
    }
    // Half-open foldable (tabletop): the map above the hinge, the sheets and controls in the half below it.
    val belowHinge = app.fieldtick.ui.adaptive.rememberBelowHingeHeight()
    Box(
        Modifier
            .fillMaxSize()
            .then(if (belowHinge > 0.dp) Modifier.background(MaterialTheme.colorScheme.surface) else Modifier)
            .semantics { testTag = "map" },
    ) {
        surface(
            MapSurfaceParams(
                state = state,
                controller = controller,
                follow = follow,
                onFollowChange = { follow = it },
                orientation = orientation,
                onOrientationChange = { orientation = it },
                onLongPress = onLongPress,
                onFindClick = { id -> selectedFindId = id },
                selectedFindId = selectedFind?.id,
                initialCenter = cameraStore?.last?.let { c -> (MapStartFraming.decide(c, null, emptyList()) as? StartFraming.Restore)?.camera?.center },
                initialZoom = cameraStore?.last?.zoom ?: MapStartFraming.FIX_ZOOM,
                initialBearing = cameraStore?.last?.bearingDeg ?: 0.0,
                onDetectorClick = {},
                onViewportChange = { viewport ->
                    cameraStore?.save(SavedCamera(viewport.center.lat, viewport.center.lon, viewport.zoom, viewport.bearingDeg, follow))
                    lidar.onViewport(viewport)
                    satellite.onViewport(viewport)
                    terrain.onViewport(viewport)
                    tourist.onViewport(viewport)
                    heatViewport = viewport
                    coverage?.onViewport(viewport)
                    onViewport(viewport)
                },
                gloveMode = glove,
                layers = layers,
                plugins = plugins,
                onMapClick = { at ->
                    // A tap on empty map space dismisses the open non-modal sheet, just like a
                    // pull-down gesture. Marker and control taps are consumed before this callback.
                    if (showLayers) showLayers = false
                    selectedFindId = null
                    groupSelection = null
                    if (community.selection != null) communityActions.onCloseSelection()
                    if (community.panel != Panel.NONE) communityActions.onPanel(Panel.NONE)
                    onMapClick(at)
                },
                // Only the sources that are switched on are credited.
                extraAttributions = attributions,
                lidarEnabled = layers.lidar,
                layerSelection = layers.toLayerSelection(),
            ),
            Modifier.fillMaxSize().aboveHinge(),
        )
        Terrain3dHaze(terrain3d, Modifier.fillMaxSize())
        // Layers, bottom to top: floating controls → top bar + status → sheets.
        // Screen-reader landmark: the map is a canvas with floating controls, so the screen announces itself and has a
        // heading to jump to ("Map"), like every other screen.
        val mapTitle = stringResource(R.string.ft_tab_map)
        // The map box's coordinates (read only in layout callbacks) and how far the bottom edge of the Near me / locate row sits
        // above the box's bottom edge: the legend pill at the bottom start takes the same bottom edge, whatever lifts the controls.
        val mapBoxCoords = remember { mutableStateOf<androidx.compose.ui.layout.LayoutCoordinates?>(null) }
        var fabRowLiftPx by remember { mutableStateOf<Float?>(null) }
        BoxWithConstraints(
            Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).semantics { paneTitle = mapTitle }
                .onGloballyPositioned { mapBoxCoords.value = it },
        ) {
            Spacer(Modifier.size(1.dp).semantics { heading(); contentDescription = mapTitle })
            // Landscape phones (even under 700 dp beside a navigation rail) use the side-by-side
            // arrangement too: a full-width bar would leave no height for the control column.
            // The window's adaptive class decides first (expanded / tablet widths always get the side panel), the local box size catches
            // narrow multi-window and rail cases.
            val adaptive = app.fieldtick.ui.adaptive.LocalAdaptiveInfo.current
            val wide = adaptive.sideBySide || adaptive.width >= app.fieldtick.ui.adaptive.WidthClass.EXPANDED ||
                maxWidth >= 700.dp || maxWidth > maxHeight || belowHinge > 0.dp
            // M3 bottom sheets already include the system navigation-bar inset through safeDrawing.
            // Do not add another attribution-era margin below the sheet; floating controls keep 16 dp.
            val sheetBottomPadding = 0.dp
            // Wide: the sheet stops under the top bar + status chips (≈ 136 dp) and above the bottom inset.
            val sheetMax = if (belowHinge > 0.dp) (belowHinge - 8.dp).coerceAtLeast(160.dp) else if (wide) (maxHeight - 150.dp - sheetBottomPadding).coerceAtLeast(160.dp) else maxHeight * 0.6f
            if (coverage != null) AreaEditorOverlay(coverage)
            val searching = searchOpen
            val sheetOpen = showLayers ||
                (community.enabled && (community.selection != null || community.panel != Panel.NONE || community.intro != null || community.emptyLayer != null))
            // Layer controls: what is on / has content right now, shared by the sheet rows, the quick chips, the badge and the legend.
            val shortScreen = maxHeight < 420.dp
            // Lower edge of the top stack and height of the bottom cards (px): the control column gets the height in between.
            var topStackBottomPx by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
            var bottomCardsPx by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
            val boxHeight = maxHeight
            val inOuting = groupStrip != null
            val groupShownNow by GroupMapVisibility.shown(locateContext).collectAsStateWithLifecycle()
            // Layers still being indexed count too: the imported layer must not vanish from the badge while it reloads.
            val hasImported = state.customLayers.isNotEmpty() || state.indexedCustomLayers.isNotEmpty() || state.indexingCustomLayers.isNotEmpty()
            // One evaluation of every layer for this view (on / zoom / coverage / covered): the badge, the sheet, the chips, the legend and
            // the timeline pill all read it, so they cannot disagree.
            val communityOn = community.layers.filter { it.enabled }.mapNotNull { LayerId.ofCommunitySource(it.id) }.toSet()
            val layerInputs = LayerInputs(
                choice = baseChoice, layers = layers, prefs = layerPrefs, terrain3d = terrain3dEnabled, historyHeat = heat.enabled,
                coverage = coverage?.ui?.enabled == true, group = inOuting && groupShownNow, imported = layers.custom && hasImported, communityOn = communityOn,
            )
            val layerReport = LayerStatusEngine.evaluate(
                background = baseChoice.layer, on = layerInputs.on, bounds = heatViewport?.bounds, zoom = heatViewport?.zoom,
                opacity = layerInputs::opacity,
            )
            val snapshot = LayerSnapshot(
                report = layerReport,
                hasContent = buildSet {
                    if (state.finds.isNotEmpty()) add(LayerId.FINDS)
                    if (state.track.isNotEmpty()) { add(LayerId.TRACK); add(LayerId.SURVEY_HEAT) }
                    add(LayerId.HISTORY_HEAT)
                    val cov = coverage?.ui
                    if (cov != null && (cov.enabled || cov.areas.isNotEmpty() || state.track.isNotEmpty())) add(LayerId.COVERAGE)
                    if (inOuting) add(LayerId.GROUP)
                    if (hasImported) add(LayerId.IMPORTED)
                },
            )
            val pinReplacedText = androidx.compose.ui.platform.LocalResources.current
            val layerControls = LayerControls(
                snapshot = snapshot,
                pinned = layerPrefs.pinned,
                onToggle = { l, v ->
                    when (l) {
                        LayerId.FINDS -> setLayers(layers.copy(finds = v))
                        LayerId.TRACK -> setLayers(layers.copy(track = v))
                        LayerId.SURVEY_HEAT -> setLayers(layers.copy(heat = v))
                        LayerId.HISTORY_HEAT -> onHeat(heat.copy(enabled = v))
                        LayerId.COVERAGE -> coverage?.setEnabled(v)
                        LayerId.GROUP -> GroupMapVisibility.setShown(locateContext, v)
                        LayerId.IMPORTED -> setLayers(layers.copy(custom = v))
                        else -> Unit
                    }
                },
                onPin = { l, pin ->
                    if (pin) {
                        val replaced = QuickChips.pin(layerPrefs.pinned, l).replaced
                        onLayerPrefs { it.copy(pinned = QuickChips.pin(it.pinned, l).list) }
                        if (replaced != null) {
                            locateScope.launch { snackbar.showSnackbar(pinReplacedText.getString(R.string.ft_map_pin_replaced, pinReplacedText.getString(replaced.labelRes()))) }
                        }
                    } else {
                        onLayerPrefs { it.copy(pinned = QuickChips.unpin(it.pinned, l)) }
                    }
                },
            )
            // The badge counts the overlays that are on. It rises at once but falls only after the count has
            // held for a moment, so layers that reload for an instant (imported, community) don't make it flicker.
            val rawActiveCount = snapshot.activeCount
            val shownActiveCount = remember { androidx.compose.runtime.mutableIntStateOf(rawActiveCount) }
            LaunchedEffect(rawActiveCount) {
                if (rawActiveCount < shownActiveCount.intValue) kotlinx.coroutines.delay(800)
                shownActiveCount.intValue = rawActiveCount
            }
            val buttons = LayerButtons(
                sheet = LayersSheetState(showLayers, layersScreenState),
                activeCount = shownActiveCount.intValue,
                background = baseChoice.tile,
                error = failingLayers(layers, lidarState, satelliteState, terrainState, touristState).isNotEmpty(),
                onPress = pressLayers,
            )
            // Map styles (presets): built-in and the user's own. Applying one sets the prefs-backed layers in one UiPrefs update and
            // carries out the layers that live elsewhere (map style, 3D, history heat, community sources) right after it.
            val userStyles = remember(layerPrefs.userStyles) { LayerStyles.decode(layerPrefs.userStyles) }
            val allStyles = LayerStyles.builtIn + userStyles
            val visibleHere = { id: LayerId -> layerReport[id].listed }
            val activeStyle = LayerStyles.find(LayerStyles.activeId(layerInputs.selection, layerPrefs.activeStyle, allStyles, visibleHere).orEmpty(), userStyles)
            val styleChanges = activeStyle?.let { LayerStyles.changes(layerInputs.selection, it, visibleHere).size } ?: 0
            val applyStyle: (app.fieldtick.map.layers.LayerStyle) -> Unit = { style ->
                val plan = LayerStyles.plan(style)
                onLayerPrefs { it.applyStyle(plan, style.id) }
                BaseMapTile.forLayer(plan.background).style?.let { if (it != baseStyle) onBaseMapStyle(it) }
                val want3d = plan.layers[LayerId.TERRAIN_3D] == true
                if (want3d != terrain3dEnabled) onTerrain3d(want3d, terrain3dExaggeration)
                val wantHistoryHeat = plan.layers[LayerId.HISTORY_HEAT] == true
                if (wantHistoryHeat != heat.enabled) onHeat(heat.copy(enabled = wantHistoryHeat))
                for (l in community.layers) {
                    val id = LayerId.ofCommunitySource(l.id) ?: continue
                    val want = plan.layers[id] == true
                    if (want != l.enabled) communityActions.onEnabled(l.id, want)
                }
            }
            val communityNames = community.layers.mapNotNull { l -> LayerId.ofCommunitySource(l.id)?.let { it to l.info.displayName } }.toMap()
            // Top: search bar (or a compact actions pill) and one row of status chips under it.
            Column(
                Modifier
                    .align(if (wide) Alignment.TopStart else Alignment.TopCenter)
                    .widthIn(max = if (wide) 456.dp else 640.dp)
                    .fillMaxWidth()
                    .onGloballyPositioned { topStackBottomPx = it.positionInParent().y + it.size.height }
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (searching) {
                    MapSearchHost(
                        state = state, community = community, communityActions = communityActions, coverage = coverage, group = group,
                        center = heatViewport?.center, sheetMax = sheetMax,
                        onPick = { picked ->
                            searchOpen = false
                            communityActions.onSearchClose()
                            when (picked) {
                                is MapFocus.Target -> onNavigateTo(picked)
                                // A saved sweep area: fit the map to its whole outline.
                                is MapFocus.Area -> { follow = false; controller.fitBounds(picked.bounds) }
                                is MapFocus.Community, is MapFocus.Member -> Unit
                                // An imported waypoint opens its details card (Navigate is a button there), and the map shows it.
                                is MapFocus.Waypoint -> {
                                    val info = CustomPointLookup.fromSearchRef(picked.ref, state.customLayers, state.indexedCustomLayers)
                                    if (info == null) {
                                        onNavigateTo(NavTargets.waypoint(picked.lat, picked.lon, picked.name))
                                    } else {
                                        follow = false
                                        customPoint = info
                                        val at = LatLon(info.lat, info.lon)
                                        pointScope.launch {
                                            if (controller.flyTo(at, maxOf(controller.zoom, 15.0))) {
                                                delay(800)
                                                val (top, bottom) = if (wideScreen) 0.12f to 0.08f else 0.24f to 0.58f
                                                controller.reveal(at, topFraction = top, bottomFraction = bottom)
                                            }
                                        }
                                    }
                                }
                            }
                        },
                        onClose = { searchOpen = false; communityActions.onSearchClose() },
                    )
                } else {
                    MapTopBar(
                        state = state,
                        community = community,
                        actions = communityActions,
                        buttons = buttons,
                        onOpenOfflineMaps = onOpenOfflineMaps,
                        onImportGpx = onImportGpx,
                        onMapData = { showMapData = true },
                        onSearchOpen = { searchOpen = true },
                    )
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        LiveValuePill(state)
                        if (community.enabled) CommunityStatusRow(community, communityActions, nowMs, Modifier.weight(1f, fill = false), showNearMe = false)
                    }
                }
                if (!searching && !shortScreen && !sheetOpen && selectedFind == null && customPoint == null) {
                    val chips = QuickChips.visible(layerPrefs.pinned, snapshot.hasContent, layerPrefs.quickChips)
                    if (chips.isNotEmpty()) QuickChipRow(layerControls, chips, onMore = { showLayers = true; layersScreenState = LayersScreen.ADVANCED })
                }
                // The historic imagery timeline: same state as the layers sheet (it hides while the sheet is open and shows there).
                if (!searching && !sheetOpen && historicControls.showOnMap && layerReport[LayerId.BG_HISTORIC].listed) {
                    HistoricMapControl(historicControls, Modifier.fillMaxWidth().semantics { testTag = "map_historic_timeline" })
                }
                if (controller.loadProblem && !searching) MapLoadBanner(controller, currentBaseMap = state.baseMap, onUseBaseMap = onBaseMapStyle)
                if (groupStrip != null && !searching) {
                    app.fieldtick.groupui.ui.GroupStrip(
                        strip = groupStrip,
                        onOpenMember = { id -> if (!showMember(id)) groupSelection = GroupSelection.OfMember(id) },
                        onOpenGroup = onOpenGroup,
                        modifier = Modifier.semantics { testTag = "map_group_strip" },
                    )
                }
            }
            val controls = @Composable { m: Modifier, compact: Boolean ->
                MapFloatingControls(
                    compact = compact,
                    controller = controller,
                    follow = follow,
                    hasPosition = state.position != null,
                    hasTrack = state.track.size >= MapStartFraming.MIN_TRACK_POINTS,
                    onShowTrack = {
                        MapStartFraming.trackBounds(state.track.map { LatLon(it.lat, it.lon) })?.let { b ->
                            follow = false
                            controller.fitBounds(b, 140)
                        }
                    },
                    onFollowChange = { follow = it },
                    orientation = orientation,
                    onOrientationChange = { orientation = it },
                    community = community,
                    actions = communityActions,
                    glove = glove,
                    onLocateUnavailable = onLocateUnavailable,
                    terrain3d = terrain3d,
                    fabRowModifier = Modifier.onGloballyPositioned { row ->
                        val box = mapBoxCoords.value
                        if (box != null && box.isAttached && row.isAttached) {
                            fabRowLiftPx = (box.size.height - box.localBoundingBoxOf(row, clipBounds = false).bottom).coerceAtLeast(0f)
                        }
                    },
                    modifier = m,
                )
            }
            val target = focus as? MapFocus.Target
            val navMapPointName = stringResource(R.string.ft_nav_name_map_point)
            val shareLocation = app.fieldtick.ui.location.LocalShareLocation.current
            val bottomContent = @Composable {
                FtSnackbarHost(snackbar) { data -> FindSavedSnackbarContent(data, onUndoFind, onVoiceNote = onVoiceNote) }
                if (layers.custom) {
                    CustomIndexingCard(state.indexingCustomLayers, Modifier.fillMaxWidth().padding(horizontal = 8.dp))
                }
                // Area tools and the running sweep (their own card, so a navigation target can show at the same time).
                if (coverage != null && !showLayers) CoverageBottomCard(coverage, Modifier.fillMaxWidth().padding(horizontal = 8.dp))
                when {
                    showLayers -> {
                        val bgName = stringResource(baseChoice.tile.titleRes())
                        val onCount = layerReport.onCount
                        val notShowing = layerReport.notShowing.size
                        val summary = pluralStringResource(R.plurals.ft_map_header_overlays, onCount, bgName, onCount).let {
                            if (notShowing > 0) stringResource(R.string.ft_map_header_join, it, stringResource(R.string.ft_map_header_not_showing, notShowing)) else it
                        }
                        // The cards already say which style is active: the header only reports what differs from it or draws nothing here
                        // (with no active style, the one-line summary of the map instead).
                        val stylesSubtitle = if (activeStyle == null) summary else listOfNotNull(
                            if (styleChanges > 0) pluralStringResource(R.plurals.ft_map_style_changes, styleChanges, styleChanges) else null,
                            if (notShowing > 0) stringResource(R.string.ft_map_header_not_showing, notShowing) else null,
                        ).takeIf { it.isNotEmpty() }?.joinToString(" · ")
                        MapLayersSheetHost(
                            screen = layersScreenState,
                            title = stringResource(if (layersScreenState == LayersScreen.STYLES) R.string.ft_map_styles_title else R.string.ft_map_advanced_title),
                            subtitle = if (layersScreenState == LayersScreen.STYLES) stylesSubtitle else summary,
                            onBack = { layersScreenState = LayersScreen.STYLES },
                            onClose = { showLayers = false },
                            maxHeight = sheetMax,
                            footer = {
                                BaseMapFooter(baseChoice, layers, lidarState, satelliteState, terrainState, touristState, onMapData = { showLayers = false; showMapData = true })
                            },
                        ) {
                            when (layersScreenState) {
                                LayersScreen.STYLES -> StylesPage(
                                    StylesModel(allStyles, activeStyle?.id, styleChanges, layerReport, communityNames, canSaveMore = userStyles.size < LayerStyles.MAX_USER_STYLES),
                                    StyleActions(
                                        onApply = applyStyle,
                                        onReset = { activeStyle?.let(applyStyle) },
                                        onSave = { name, overwriteId ->
                                            val selection = layerInputs.selection
                                            onLayerPrefs { p ->
                                                val saved = LayerStyles.saveCurrent(LayerStyles.decode(p.userStyles), overwriteId, name, selection)
                                                if (saved == null) p else p.copy(userStyles = LayerStyles.encode(saved.styles), activeStyle = saved.id)
                                            }
                                        },
                                        onRename = { id, name -> onLayerPrefs { p -> p.copy(userStyles = LayerStyles.encode(LayerStyles.rename(LayerStyles.decode(p.userStyles), id, name))) } },
                                        onDelete = { id ->
                                            onLayerPrefs { p ->
                                                p.copy(userStyles = LayerStyles.encode(LayerStyles.delete(LayerStyles.decode(p.userStyles), id)), activeStyle = if (p.activeStyle == id) "" else p.activeStyle)
                                            }
                                        },
                                        onAdvanced = { layersScreenState = LayersScreen.ADVANCED },
                                    ),
                                )
                                LayersScreen.ADVANCED -> AdvancedPage(
                                    report = layerReport,
                                    communityNames = communityNames,
                                    choice = baseChoice,
                                    onPickBackground = { tile ->
                                        val next = baseChoice.pick(tile)
                                        if (next.style != baseStyle) onBaseMapStyle(next.style)
                                        layerState = layerState.copy(tourist = next.tourist)
                                        onLayerPrefs { it.copy(tourist = next.tourist, historic = next.historic) }
                                    },
                                    layers = layers,
                                    onLayers = setLayers,
                                    prefs = layerPrefs,
                                    onPrefs = onLayerPrefs,
                                    controls = layerControls,
                                    lidarState = lidarState,
                                    satelliteState = satelliteState,
                                    terrainState = terrainState,
                                    touristState = touristState,
                                    lidarProvider = lidarProviderFor(heatViewport?.bounds),
                                    lidarOpacity = layerPrefs.lidarOpacity,
                                    onLidarOpacityLive = { liveLidarOpacity = it },
                                    onLidarOpacityCommit = { v -> liveLidarOpacity = v; onLayerPrefs { it.copy(lidarOpacity = v) } },
                                    onOpenOffline = { showLayers = false; onOpenOfflineMaps() },
                                    terrain3dControls = {
                                        Terrain3dSection(terrain3d, terrain3dEnabled, terrain3dExaggeration, { on -> onTerrain3d(on, terrain3dExaggeration) }, { v -> onTerrain3d(terrain3dEnabled, v) }, glove)
                                    },
                                    historic = historicControls,
                                    community = community,
                                    communityActions = communityActions,
                                    onClose = { showLayers = false },
                                    heat = heat,
                                    onHeat = onHeat,
                                    heatSessions = heatSessions,
                                    heatDetectors = heatDetectors,
                                    onHeatOpacity = { liveHeatOpacity = it },
                                    customAreas = CustomAreasInfo(
                                        loaded = state.customAreaCounts,
                                        progress = state.indexingCustomLayers.associate { it.id to it.progress },
                                        failedNames = state.failedCustomLayers,
                                    ),
                                    hasImported = hasImported,
                                    coverage = coverage,
                                    onDrawArea = { showLayers = false; coverage?.startDrawing() },
                                    onPickImported = {
                                        showLayers = false
                                        coverage?.startPicking { at ->
                                            val st = latestState
                                            ImportedAreas.at(at.lat, at.lon, st.customLayers, st.indexedCustomLayers, hiddenAreaLayers.mapNotNull { it.toLongOrNull() }.toSet())
                                        }
                                    },
                                    group = group,
                                    inOuting = inOuting,
                                    onImportGpx = { showLayers = false; onImportGpx() },
                                    geology = GeologyControls(
                                        enabled = geologyOn,
                                        opacity = liveGeologyOpacity ?: layerPrefs.geologyOpacity,
                                        onEnabled = { v -> onLayerPrefs { it.copy(geology = v) } },
                                        onOpacityLive = { liveGeologyOpacity = it },
                                        onOpacityCommit = { v -> liveGeologyOpacity = v; onLayerPrefs { it.copy(geologyOpacity = v) } },
                                        onOpenSource = { openPointLink("https://macrostrat.org/map") },
                                    ),
                                    protectedAreas = OverlaySwitchControls(protectedOn) { v -> onLayerPrefs { it.copy(protectedAreas = v) } },
                                    cadastre = OverlaySwitchControls(cadastreOn) { v -> onLayerPrefs { it.copy(cadastre = v) } },
                                    contours = OverlaySwitchControls(contoursOn) { v -> onLayerPrefs { it.copy(contours = v) } },
                                )
                            }
                        }
                    }
                    community.enabled && (community.selection != null || community.panel != Panel.NONE || community.intro != null || community.emptyLayer != null) ->
                        CommunitySheet(community, cColors, nowMs, communityActions, sheetMax)
                    geologyOn && geologyId.state != GeologyCardState.Hidden && customPoint == null && selectedFind == null -> GeologyCard(
                        state = geologyId.state,
                        onClose = { geologyId.dismiss() },
                        onRetry = { geologyId.retry() },
                        onOpenLink = openPointLink,
                        maxHeight = sheetMax,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    customPoint != null -> CustomPointCallout(
                        info = customPoint!!,
                        onClose = { customPoint = null },
                        onNavigate = {
                            val p = customPoint!!
                            customPoint = null
                            onNavigateTo(NavTargets.waypoint(p.lat, p.lon, p.name.ifBlank { p.layerName }.ifBlank { navMapPointName }))
                        },
                        onShare = {
                            val p = customPoint!!
                            shareLocation(app.fieldtick.ui.location.ShareLocationRequest(p.lat, p.lon, p.name.ifBlank { null }))
                        },
                        onOpenLink = openPointLink,
                        photoLoader = importedPhotos,
                        maxHeight = sheetMax,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    selectedFind != null -> FindCallout(
                        find = selectedFind,
                        scale = state.colorScale,
                        unit = state.settings.display.doseRateUnit,
                        onOpen = { onFindClick(selectedFind.id) },
                        onNavigate = {
                            selectedFindId = null
                            onNavigateTo(NavTargets.find(selectedFind.lat, selectedFind.lon, selectedFind.title))
                        },
                        // The map does not know a find's visibility: treat it as private (asks exact or approximate).
                        onShare = {
                            shareLocation(app.fieldtick.ui.location.ShareLocationRequest(selectedFind.lat, selectedFind.lon, selectedFind.title, app.fieldtick.ui.location.LocationPrivacy.FIND_PRIVATE))
                        },
                        onClose = { selectedFindId = null },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    // A friend's callout sits in the bottom stack like a find's, so the control column rides above it (it used to
                    // float on its own and run under the zoom and track buttons, e2e round 2).
                    groupSelection != null -> GroupCallout(
                        selection = groupSelection!!, state = group,
                        me = state.position?.let { LatLon(it.lat, it.lon) },
                        actions = groupActions, onClose = { groupSelection = null },
                        modifier = Modifier.fillMaxWidth().semantics { testTag = "map_group_callout" },
                    )
                    target != null -> NavigateToFindCard(
                        targetName = target.name,
                        target = LatLon(target.lat, target.lon),
                        position = state.position,
                        accentColor = when (target.kind) {
                            NavKind.DETECTOR -> levelColor(AlarmLevel.CONNECTION_LOST)
                            NavKind.MEMBER -> MaterialTheme.colorScheme.tertiary
                            NavKind.MAP_POINT -> MaterialTheme.colorScheme.secondary
                            else -> MaterialTheme.colorScheme.primary
                        },
                        subtitle = when (target.kind) {
                            NavKind.MAP_POINT -> app.fieldtick.geosearch.LocationLinks.decimal(target.lat, target.lon) // the name already says "point on the map"; the subtitle gives the coordinates
                            NavKind.WAYPOINT -> stringResource(R.string.ft_nav_sub_waypoint)
                            NavKind.FIND -> stringResource(R.string.ft_nav_sub_find)
                            NavKind.MEMBER -> stringResource(R.string.ft_nav_sub_member)
                            NavKind.REVISIT_SPOT -> target.spotWallMs?.let {
                                stringResource(R.string.ft_nav_sub_revisit_spot, android.text.format.DateFormat.getTimeFormat(LocalContext.current).format(java.util.Date(it)))
                            } ?: stringResource(R.string.ft_nav_sub_revisit_spot_untimed)
                            NavKind.PEAK -> stringResource(R.string.ft_nav_sub_peak)
                            else -> null
                        },
                        actionLabel = if (target.kind == NavKind.PEAK && peakPin != null) stringResource(R.string.ft_peak_mark_find) else null,
                        onAction = {
                            peakScope.launch {
                                val id = runCatchingCancellable { locateContext.app.graph.commands.markPeakFind() }.getOrNull()
                                android.widget.Toast.makeText(
                                    locateContext,
                                    if (id != null) R.string.ft_peak_find_marked else R.string.ft_live_find_not_saved,
                                    android.widget.Toast.LENGTH_SHORT,
                                ).show()
                                if (id != null) onCloseFocus()
                            }
                        },
                        voiceGuidance = coverage?.ui?.navVoice,
                        onVoiceGuidance = { on -> coverage?.setNavVoice(on) },
                        onClose = onCloseFocus,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            if (wide) {
                // Sheets on the start side, controls on the end side: they never meet.
                controls(Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = 16.dp + belowHinge).semantics { testTag = "map_controls" }, false)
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
                ) {
                    AnimatedVisibility(
                        visible = !sheetOpen && !searching,
                        enter = fadeIn() + slideInVertically { it / 4 },
                        exit = fadeOut() + slideOutVertically { it / 4 },
                        modifier = Modifier.align(Alignment.End),
                    ) {
                        // Only the height between the top stack and the bottom cards is free: a column that does not fit there
                        // turns compact instead of running over the group strip or the chips.
                        val density = androidx.compose.ui.platform.LocalDensity.current
                        val free = with(density) {
                            if (topStackBottomPx <= 0f) null
                            else MapControlsSpace.free(boxHeight.toPx(), topStackBottomPx, bottomCardsPx, (8 + 16 + 8).dp.toPx() + sheetBottomPadding.toPx()).toDp()
                        }
                        // The 8 dp gap above the bottom cards exists only while there are cards: an empty cards column must not lift the
                        // controls above the legend pill's 16 dp baseline (the Near me button and the pill share one bottom edge).
                        val cardsGap = if (bottomCardsPx > 0f) 8.dp else 0.dp
                        FitControls(free, Modifier.padding(end = 16.dp, bottom = 16.dp + cardsGap).semantics { testTag = "map_controls" }) { compact -> controls(Modifier, compact) }
                    }
                    Column(
                        Modifier.padding(horizontal = 4.dp).widthIn(max = 560.dp).fillMaxWidth()
                            .onSizeChanged { bottomCardsPx = it.height.toFloat() },
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) { bottomContent() }
                }
            }
            // The legend of what is on the map: a small pill at the bottom start that opens one card; it yields to sheets and bottom cards.
            val legendKinds = LegendRules.kinds(snapshot)
            val coverageUi = coverage?.ui
            val bottomBusy = sheetOpen || selectedFind != null || customPoint != null || (geologyOn && geologyId.state != GeologyCardState.Hidden) || groupSelection != null || target != null ||
                (coverageUi != null && DeclinedProposalsEntry.showOnMap(coverageUi)) ||
                state.indexingCustomLayers.isNotEmpty() ||
                (coverageUi != null && (coverageUi.mode != CoverageMode.Idle || coverageUi.sweep != null || coverageUi.plan != null || coverageUi.areasOpen || coverageUi.proposal != null || coverageUi.undoPlanId != null || coverageUi.line != null))
            if (LegendRules.pillVisible(legendKinds, bottomBusy) && !searching) {
                MapLegend(
                    kinds = legendKinds,
                    open = legendOpen,
                    onOpen = { v -> legendOpen = v; onLayerPrefs { it.copy(legendOpen = v) } },
                    coverageFootprint = stringResource(R.string.ft_cov_meters, formatMeters((coverageUi?.footprintM ?: 3f).toDouble())),
                    communityNames = community.enabledLayers.map { it.info.displayName },
                    onCommunityDetails = { communityActions.onPanel(Panel.LEGEND) },
                    heat = { m ->
                        HeatLegendContent(heat.stat, heatStatus, state.colorScale, state.settings.display.doseRateUnit, m)
                    },
                    // Same bottom edge as the Near me / locate row at the bottom end (measured: bottom cards, the hinge or a compact
                    // column can lift it); the pill has the same height, so both share one centre line.
                    modifier = Modifier.align(Alignment.BottomStart).padding(
                        start = 16.dp,
                        bottom = fabRowLiftPx?.let { with(androidx.compose.ui.platform.LocalDensity.current) { it.toDp() } }
                            ?: (16.dp + if (wide) belowHinge else 0.dp),
                    ),
                )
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
    buttons: LayerButtons,
    onOpenOfflineMaps: () -> Unit,
    onImportGpx: () -> Unit,
    onMapData: () -> Unit,
    onSearchOpen: () -> Unit,
) {
    val glove = LocalGloveMode.current
    val height = if (glove) 64.dp else 56.dp
    val barColor = MaterialTheme.colorScheme.surfaceContainerHigh
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        run {
            Surface(shape = CircleShape, color = barColor, shadowElevation = 6.dp, modifier = Modifier.weight(1f).heightIn(min = height)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val label = stringResource(R.string.ms_open)
                    Row(
                        Modifier
                            .weight(1f)
                            .heightIn(min = height)
                            .clickable(onClickLabel = label, role = Role.Button, onClick = onSearchOpen)
                            .padding(start = 18.dp, end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.Search, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.width(12.dp))
                        Text(
                            stringResource(R.string.ms_hint),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            // Two lines: at large font sizes the hint wraps instead of being cut ("Hledat místa a n...").
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    MapBarActions(buttons, onOpenOfflineMaps, onImportGpx, onMapData, Modifier.padding(end = 4.dp))
                }
            }
        }
    }
}

/** The layers button (badge = overlays on; highlighted while its sheet is open) and the overflow menu. */
@Composable
private fun MapBarActions(
    buttons: LayerButtons,
    onOpenOfflineMaps: () -> Unit,
    onImportGpx: () -> Unit,
    onMapData: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val size = if (LocalGloveMode.current) 56.dp else 48.dp
    var menu by remember { mutableStateOf(false) }
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        LayersPillButton(buttons, size)
        Box {
            FtIconButton(
                icon = Icons.Rounded.MoreVert,
                label = stringResource(R.string.ft_map_more),
                onClick = { menu = true },
                modifier = Modifier.size(size),
            )
            FtMenu(expanded = menu, onDismissRequest = { menu = false }) {
                FtMenuItem(
                    text = { Text(stringResource(R.string.ft_map_import_gpx)) },
                    leadingIcon = { Icon(Icons.Rounded.UploadFile, null) },
                    onClick = { menu = false; onImportGpx() },
                )
                FtMenuItem(
                    text = { Text(stringResource(R.string.ft_map_offline)) },
                    leadingIcon = { Icon(Icons.Rounded.DownloadForOffline, null) },
                    onClick = { menu = false; onOpenOfflineMaps() },
                )
                FtMenuItem(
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
    /** Only compass, Near me and locate: the full column does not fit between the top stack and the bottom cards. */
    compact: Boolean = false,
    controller: SurveyMapController,
    follow: Boolean,
    hasPosition: Boolean,
    hasTrack: Boolean,
    onShowTrack: () -> Unit,
    onFollowChange: (Boolean) -> Unit,
    orientation: MapOrientation,
    onOrientationChange: (MapOrientation) -> Unit,
    community: CommunityUiState,
    actions: CommunityActions,
    glove: Boolean,
    onLocateUnavailable: () -> Unit,
    /** The tilted 3D view's Tilt / Reset buttons (drawn only while that view is on). */
    terrain3d: Terrain3dController? = null,
    /** On the bottom row (Near me + locate): the caller measures where it sits to line the legend pill up with it. */
    fabRowModifier: Modifier = Modifier,
    modifier: Modifier = Modifier,
) {
    val m = MapControlMetrics.of(glove)
    Column(modifier, horizontalAlignment = Alignment.End) {
        MapCompassButton(controller, orientation, onOrientationChange, glove, Modifier.padding(bottom = m.groupGap))
        if (terrain3d != null && !compact) Terrain3dButtons(terrain3d, glove, Modifier.padding(bottom = m.groupGap))
        if (!compact) {
            MapZoomGroup(controller, glove)
            Spacer(Modifier.size(m.groupGap))
        }
        if (hasTrack && !compact) {
            app.fieldtick.map.ui.MapTrackButton(onShowTrack, glove)
            Spacer(Modifier.size(m.groupGap))
        }
        Row(fabRowModifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(m.groupGap)) {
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
                    // At large font sizes the labelled button would run into the legend pill at the bottom start: icon only
                    // there (the name stays as the spoken label).
                    val label = stringResource(CR.string.cm_near_me)
                    if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.3f) {
                        Icon(Icons.Rounded.NearMe, contentDescription = label)
                    } else {
                        Icon(Icons.Rounded.NearMe, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                    }
                }
            }
            MapLocateButton(follow, hasPosition, onFollowChange, orientation, onOrientationChange, glove, onUnavailableClick = onLocateUnavailable)
        }
    }
}

/** "0.24 µSv/h ●REC" bubble in the level colour while surveying. */
@Composable
internal fun LiveValuePill(state: MapUiState) {
    val v = state.liveDoseRateMicroSvH ?: return
    val unit = state.settings.display.doseRateUnit
    val color = levelColor(state.liveLevel)
    // The dot carries the level by colour only: speak it ("0.38 μSv/h, normal") so it is not colour-only.
    val levelWord = stringResource(app.fieldtick.live.levelText(state.liveLevel))
    val spoken = LiveFormat.doseRateText(v, unit) + ", " + levelWord + if (state.recording) ", " + stringResource(R.string.ft_map_recording) else ""
    Surface(
        shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh, shadowElevation = 3.dp,
        modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = spoken },
    ) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Surface(shape = CircleShape, color = color, modifier = Modifier.size(12.dp)) {}
            Spacer(Modifier.size(8.dp))
            Text(
                LiveFormat.doseRateText(v, unit),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            if (state.recording) {
                Spacer(Modifier.size(10.dp))
                // Decorative: the chip's own description already ends with "recording" (merged descendants read it twice otherwise).
                Icon(
                    Icons.Rounded.FiberManualRecord,
                    contentDescription = null,
                    tint = levelColor(AlarmLevel.DANGER),
                    modifier = Modifier.size(14.dp),
                )
            }
        }
    }
}

@Composable
private fun AddFindDialog(at: LatLon, onConfirm: (String) -> Unit, onDismiss: () -> Unit, onNavigate: () -> Unit = {}, onShare: (() -> Unit)? = null) {
    var note by rememberSaveable { mutableStateOf("") }
    FtAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.ft_map_add_find_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    stringResource(R.string.ft_map_add_find_body, LiveFormat.latLon(at.lat, at.lon)),
                    style = MaterialTheme.typography.bodyMedium,
                )
                FtTextField(
                    value = note,
                    onValueChange = { note = it.take(200) },
                    label = { Text(stringResource(R.string.ft_map_add_find_note)) },
                    singleLine = true,
                )
                FtSecondaryButton(onClick = onNavigate) { Text(stringResource(R.string.ft_nav_here)) }
                if (onShare != null) FtSecondaryButton(onClick = onShare) { Text(stringResource(R.string.geo_share_title)) }
            }
        },
        confirmButton = { FtDialogConfirmButton(onClick = { onConfirm(note.trim()) }) { Text(stringResource(R.string.ft_map_add_find_confirm)) } },
        dismissButton = { FtDialogDismissButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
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
    val layerPrefs = context.app.graph.uiPrefs.prefs.collectAsStateWithLifecycle(initialValue = UiPrefs()).value.mapLayerPrefs()
    // The map engine is native; if it can't load (unsupported ABI, tests) say so instead of crashing.
    val manager = remember { runCatching { OfflineMapManager.get(context.applicationContext) }.getOrNull() }
    if (manager == null) {
        Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.ft_map_offline_unavailable), style = MaterialTheme.typography.bodyLarge)
                FtTonalButton(onClick = onBack) { Text(stringResource(R.string.ft_action_back)) }
            }
        }
        return
    }
    // What the Map shows: the Satellite style carries the Sentinel-2 raster stack (so it is downloaded with it), the rest are the saved switches.
    val selection = MapLayerSelection(
        lidar = lidarState.enabled || layerPrefs.lidar,
        satellite = BaseMapChoice(state.settings.map.style, layerPrefs.tourist).satelliteOverlay,
        terrain = terrainState.enabled || layerPrefs.terrain,
        tourist = touristState.enabled || layerPrefs.tourist,
    )
    var showPacks by rememberSaveable { mutableStateOf(false) }
    if (showPacks) {
        androidx.activity.compose.BackHandler { showPacks = false }
        app.fieldtick.ui.offlinepack.OfflinePacksRoute(
            manager = manager,
            baseMap = state.baseMap,
            viewport = viewport,
            layerSelection = selection,
            onBack = { showPacks = false },
            onShowOnMap = onShowOnMap,
        )
        return
    }
    OfflineRegionsRoute(
        manager = manager,
        baseMap = state.baseMap,
        visibleViewport = viewport,
        onBack = onBack,
        onShowOnMap = onShowOnMap,
        lidarEnabled = lidarState.enabled || layerPrefs.lidar,
        layerSelection = selection,
        topContent = {
            app.fieldtick.designsystem.FtNavRow(
                title = stringResource(R.string.offline_pack_open),
                summary = stringResource(R.string.offline_pack_open_desc),
                onClick = { showPacks = true },
            )
        },
    )
}

/** Connects the unified search to the Map tab's data and turns a picked result into the navigate-to card. */
@Composable
private fun MapSearchHost(
    state: MapUiState,
    community: CommunityUiState,
    communityActions: CommunityActions,
    coverage: CoverageSweepController?,
    group: app.fieldtick.map.GroupMapState,
    center: LatLon?,
    sheetMax: androidx.compose.ui.unit.Dp,
    onPick: (MapFocus) -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val graph = context.app.graph
    val prefs by graph.uiPrefs.prefs.collectAsStateWithLifecycle(initialValue = UiPrefs())
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val finds by androidx.compose.runtime.produceState(emptyList<app.fieldtick.geosearch.LocalItem>()) {
        graph.dataAsync().finds.observeFinds(app.fieldtick.data.FindSort.NEWEST).collect { value = MapSearchSources.finds(it) }
    }
    // Waypoint details are parsed (HTML descriptions, extension fields) off the main thread, once per layer set.
    val waypointItems by androidx.compose.runtime.produceState(emptyList<app.fieldtick.geosearch.LocalItem>(), state.customLayers) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { MapSearchSources.waypoints(state.customLayers) }
    }
    val local = remember(finds, waypointItems, coverage?.ui?.areas, group) {
        finds + waypointItems + MapSearchSources.areas(coverage?.ui?.areas.orEmpty()) + MapSearchSources.members(group)
    }
    val near = (center ?: state.position?.let { LatLon(it.lat, it.lon) })?.let { app.fieldtick.model.coverage.GeoPoint(it.lat, it.lon) }
    UnifiedMapSearch(
        local = local,
        indexed = state.indexedCustomLayers,
        community = community,
        communityActions = communityActions,
        near = near,
        onlineBias = center?.let { app.fieldtick.model.coverage.GeoPoint(it.lat, it.lon) },
        onlineEnabled = prefs.mapOnlineSearch,
        onOnlineEnabled = { on -> scope.launch { runCatchingCancellable { graph.uiPrefs.update { it.copy(mapOnlineSearch = on) } } } },
        onPick = { r ->
            onPick(
                when (r.kind) {
                    app.fieldtick.geosearch.ResultKind.FIND -> NavTargets.find(r.lat, r.lon, r.title)
                    app.fieldtick.geosearch.ResultKind.WAYPOINT -> MapFocus.Waypoint(r.ref, r.lat, r.lon, r.title)
                    app.fieldtick.geosearch.ResultKind.MEMBER -> NavTargets.member(r.ref.orEmpty(), r.title, LatLon(r.lat, r.lon))
                    // A sweep area flies to its whole outline, not to the mean of its vertices.
                    app.fieldtick.geosearch.ResultKind.AREA ->
                        coverage?.ui?.areas?.firstOrNull { it.id.toString() == r.ref }?.bounds?.let { MapFocus.Area(it) }
                            ?: MapFocus.Target(r.lat, r.lon, r.title, kind = NavKind.PLACE)
                    app.fieldtick.geosearch.ResultKind.COORDINATES -> NavTargets.mapPoint(LatLon(r.lat, r.lon), r.title)
                    else -> MapFocus.Target(r.lat, r.lon, r.title, kind = NavKind.PLACE)
                },
            )
        },
        onClose = onClose,
        maxResultsHeight = sheetMax,
    )
}

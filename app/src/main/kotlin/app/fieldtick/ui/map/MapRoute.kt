package app.fieldtick.ui.map

import androidx.activity.ComponentActivity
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
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import app.fieldtick.map.GeoBounds
import app.fieldtick.map.LatLon
import app.fieldtick.map.MapOrientation
import app.fieldtick.map.MapViewport
import app.fieldtick.map.OfflineMapManager
import app.fieldtick.map.ui.NavigateToFindCard
import app.fieldtick.map.ui.OfflineRegionsRoute
import app.fieldtick.map.ui.SurveyMap
import app.fieldtick.map.ui.SurveyMapController
import app.fieldtick.map.ui.rememberHeatCells
import app.fieldtick.map.ui.rememberSurveyMapController

/** Something the map should show when it opens. */
sealed interface MapFocus {
    /** Guide to a point (find, detector) with the navigate-to card. */
    data class Target(val lat: Double, val lon: Double, val name: String, val isDetector: Boolean = false) : MapFocus

    /** Show an area (offline region). */
    data class Area(val bounds: GeoBounds) : MapFocus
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
)

/** The map renderer. Tests replace it (MapLibre needs a GL surface that Robolectric doesn't have). */
val LocalMapSurface = staticCompositionLocalOf<@Composable (MapSurfaceParams, Modifier) -> Unit> {
    { p, m -> SurveyMapSurface(p, m) }
}

@Composable
private fun SurveyMapSurface(p: MapSurfaceParams, modifier: Modifier) {
    val s = p.state
    val heat = rememberHeatCells(s.track, s.heatCellMeters)
    val target = (s.focus as? MapFocus.Target)?.let { LatLon(it.lat, it.lon) }
    SurveyMap(
        baseMap = s.baseMap,
        track = s.track,
        heatCells = heat,
        finds = s.finds,
        position = s.position,
        modifier = modifier,
        detectorLastKnown = s.detectorLastKnown,
        navigationTarget = target,
        colorScale = s.colorScale,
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
fun MapRoute(onOpenFind: (Long) -> Unit, onOpenOfflineMaps: () -> Unit, onOpenZhava: () -> Unit = {}) {
    val vm = mapViewModel()
    val state by vm.state.collectAsStateWithLifecycle()
    val pending by vm.pendingFind.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val res = androidx.compose.ui.platform.LocalResources.current
    val openFind by rememberUpdatedState(onOpenFind)
    LaunchedEffect(vm) {
        vm.messages.collect { m ->
            when (m) {
                is MapMessage.FindSaved -> {
                    val r = snackbar.showSnackbar(
                        res.getString(R.string.ft_map_find_saved),
                        actionLabel = res.getString(R.string.ft_action_open),
                        duration = SnackbarDuration.Short,
                    )
                    if (r == SnackbarResult.ActionPerformed) openFind(m.findId)
                }
                MapMessage.FindNotSaved -> snackbar.showSnackbar(res.getString(R.string.ft_map_find_not_saved), withDismissAction = true)
            }
        }
    }
    MapContent(
        state = state,
        onFindClick = { id -> id.toLongOrNull()?.let(onOpenFind) },
        onLongPress = vm::onLongPress,
        onViewport = vm::onViewport,
        onCloseFocus = vm::clearFocus,
        onOpenOfflineMaps = onOpenOfflineMaps,
        snackbar = snackbar,
        onOpenZhava = onOpenZhava,
    )
    pending?.let { at ->
        AddFindDialog(at, onConfirm = vm::confirmPendingFind, onDismiss = vm::cancelPendingFind)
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
    snackbar: SnackbarHostState = remember { SnackbarHostState() },
    onOpenZhava: () -> Unit = {},
) {
    val controller = rememberSurveyMapController()
    var follow by rememberSaveable { mutableStateOf(true) }
    var orientation by rememberSaveable { mutableStateOf(MapOrientation.NORTH_UP) }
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
            null -> Unit
        }
    }
    val surface = LocalMapSurface.current
    val glove = LocalGloveMode.current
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
                onViewportChange = onViewport,
                gloveMode = glove,
            ),
            Modifier.fillMaxSize(),
        )
        // Top overlay: live value + offline maps.
        Row(
            Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            LiveValuePill(state)
            Spacer(Modifier.weight(1f))
            // Žhavá místa community map (feature:zhava).
            FilledTonalIconButton(onClick = onOpenZhava, modifier = Modifier.size(if (glove) 56.dp else 48.dp)) {
                Icon(Icons.Rounded.TravelExplore, contentDescription = stringResource(app.fieldtick.zhava.R.string.zm_open_viewer))
            }
            FilledTonalIconButton(onClick = onOpenOfflineMaps, modifier = Modifier.size(if (glove) 56.dp else 48.dp)) {
                Icon(Icons.Rounded.DownloadForOffline, contentDescription = stringResource(R.string.ft_map_offline))
            }
        }
        val target = focus as? MapFocus.Target
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(start = 12.dp, end = 12.dp, bottom = 40.dp)
                .widthIn(max = 560.dp)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SnackbarHost(snackbar)
            if (target != null) {
                NavigateToFindCard(
                    targetName = target.name,
                    target = LatLon(target.lat, target.lon),
                    position = state.position,
                    accentColor = if (target.isDetector) LevelColors.lost else MaterialTheme.colorScheme.primary,
                    onClose = onCloseFocus,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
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
    )
}

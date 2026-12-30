package app.fieldtick.map.ui

import app.fieldtick.designsystem.FtAlertDialog
import app.fieldtick.designsystem.FtSnackbarHost
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.fieldtick.designsystem.StaticChip
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.map.BaseMap
import app.fieldtick.map.GeoBounds
import app.fieldtick.map.MapViewport
import app.fieldtick.map.MapLayerSelection
import app.fieldtick.map.OfflineMapManager
import app.fieldtick.map.OfflinePlanner
import app.fieldtick.map.OfflineRegionUi
import app.fieldtick.map.OfflineRegionsUiState
import app.fieldtick.map.OfflineRequest
import app.fieldtick.map.RegionState
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.fieldtick.map.OfflineTexts
import app.fieldtick.map.R
import java.text.NumberFormat
import java.util.Locale
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt
import app.fieldtick.designsystem.FtDialogConfirmButton
import app.fieldtick.designsystem.FtDialogDismissButton

/**
 * Stateful entry point: wires [OfflineRegionsScreen] to the app-wide [OfflineMapManager].
 *
 * @param visibleViewport the survey map's last idle viewport ([SurveyMapController.viewport]).
 */
@Composable
fun OfflineRegionsRoute(
    manager: OfflineMapManager,
    baseMap: BaseMap,
    visibleViewport: MapViewport?,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    onShowOnMap: (GeoBounds) -> Unit = {},
    lidarEnabled: Boolean = false,
    layerSelection: MapLayerSelection = MapLayerSelection(),
    topContent: (@Composable () -> Unit)? = null,
) {
    val state by manager.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val selection = layerSelection.copy(lidar = layerSelection.lidar || lidarEnabled)
    LaunchedEffect(baseMap, visibleViewport, selection) {
        manager.setVisibleArea(baseMap, visibleViewport?.bounds, visibleViewport?.zoom ?: 0.0, lidarEnabled, selection)
    }
    LaunchedEffect(Unit) { manager.refreshDatabaseSizeNow() }
    OfflineRegionsScreen(
        state = state,
        baseMap = baseMap,
        modifier = modifier,
        onBack = onBack,
        onDownload = { req -> scope.launch { manager.download(req) } },
        onPause = manager::pause,
        onResume = manager::resume,
        onDelete = manager::delete,
        onShowOnMap = onShowOnMap,
        onClearCache = manager::clearAmbientCache,
        onMessageShown = manager::consumeMessage,
        lidarEnabled = lidarEnabled,
        layerSelection = selection,
        topContent = topContent,
    )
}

/** Offline areas: download the visible area, list/pause/resume/delete, storage usage. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OfflineRegionsScreen(
    state: OfflineRegionsUiState,
    baseMap: BaseMap,
    onDownload: (OfflineRequest) -> Unit,
    onPause: (Long) -> Unit,
    onResume: (Long) -> Unit,
    onDelete: (Long) -> Unit,
    modifier: Modifier = Modifier,
    onShowOnMap: (GeoBounds) -> Unit = {},
    onClearCache: () -> Unit = {},
    onMessageShown: () -> Unit = {},
    onBack: (() -> Unit)? = null,
    lidarEnabled: Boolean = false,
    layerSelection: MapLayerSelection = MapLayerSelection(),
    /** Optional entry point shown above the download card (the app adds "Offline packs" here). */
    topContent: (@Composable () -> Unit)? = null,
) {
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(state.message) {
        val m = state.message ?: return@LaunchedEffect
        snackbar.showSnackbar(m)
        onMessageShown()
    }
    var confirmDelete by remember { mutableStateOf<OfflineRegionUi?>(null) }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.offline_title)) },
                navigationIcon = {
                    if (onBack != null) {
                        IconButton(onClick = onBack, modifier = Modifier.size(56.dp)) { Icon(MapIcons.Close, contentDescription = stringResource(R.string.map_close)) }
                    }
                },
            )
        },
        snackbarHost = { FtSnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = padding.calculateTopPadding() + 8.dp, bottom = padding.calculateBottomPadding() + 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            if (topContent != null) item(key = "top") { topContent() }
            item(key = "download") { DownloadCard(state, baseMap, onDownload, lidarEnabled, layerSelection) }
            item(key = "storage") { StorageRow(state, onClearCache) }
            if (state.regions.isEmpty() && !state.busy) {
                item(key = "empty") {
                    Text(
                        stringResource(R.string.offline_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(8.dp),
                    )
                }
            }
            items(state.regions, key = { it.id }) { r ->
                RegionCard(r, onPause, onResume, { confirmDelete = r }, onShowOnMap)
            }
        }
    }

    confirmDelete?.let { r ->
        FtAlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text(stringResource(R.string.offline_delete_title, r.name)) },
            text = { Text(stringResource(R.string.offline_delete_text, bytes(r.completedBytes))) },
            confirmButton = { FtDialogConfirmButton(onClick = { onDelete(r.id); confirmDelete = null }, destructive = true) { Text(stringResource(R.string.offline_delete)) } },
            dismissButton = { FtDialogDismissButton(onClick = { confirmDelete = null }) { Text(stringResource(R.string.offline_cancel)) } },
        )
    }
}

@Composable
private fun DownloadCard(
    state: OfflineRegionsUiState,
    baseMap: BaseMap,
    onDownload: (OfflineRequest) -> Unit,
    lidarEnabled: Boolean,
    layerSelection: MapLayerSelection,
) {
    val selection = layerSelection.copy(lidar = layerSelection.lidar || lidarEnabled)
    Card(shape = MaterialTheme.shapes.extraLarge, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.offline_download_title), style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.offline_style_note, stringResource(baseMap.title), stringResource(baseMap.offlineNote)), style = MaterialTheme.typography.bodyMedium)
            if (selection.lidar) {
                Text(stringResource(R.string.offline_lidar_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (selection.tourist) {
                Text(stringResource(R.string.offline_tourist_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            val base = state.visibleAreaEstimate
            if (!baseMap.offlineAllowed) {
                Text(stringResource(R.string.offline_style_unavailable), color = MaterialTheme.colorScheme.error)
                return@Column
            }
            if (base == null) {
                Text(stringResource(R.string.offline_open_map_first), style = MaterialTheme.typography.bodyMedium)
                return@Column
            }
            val bounds = base.request.bounds
            var minZ by rememberSaveable(bounds, baseMap, selection) { mutableIntStateOf(base.request.minZoom) }
            var maxZ by rememberSaveable(bounds, baseMap, selection) { mutableIntStateOf(base.request.maxZoom) }
            var name by rememberSaveable(bounds) { mutableStateOf("") }
            val req = OfflineRequest(name, baseMap, bounds, minZ, maxZ, lidarEnabled, selection)
            val est = remember(req) { OfflinePlanner.estimate(req) }

            Text(
                stringResource(R.string.offline_area_size, formatKm(bounds.widthMeters), formatKm(bounds.heightMeters)),
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(stringResource(R.string.offline_zoom_detail, minZ, maxZ), style = MaterialTheme.typography.labelLarge)
            val zoomRangeCd = stringResource(R.string.offline_zoom_range_cd, minZ, maxZ)
            RangeSlider(
                value = minZ.toFloat()..maxZ.toFloat(),
                onValueChange = { r ->
                    minZ = r.start.roundToInt().coerceIn(MIN_Z, baseMap.maxUsefulZoom)
                    maxZ = r.endInclusive.roundToInt().coerceIn(minZ, baseMap.maxUsefulZoom)
                },
                valueRange = MIN_Z.toFloat()..baseMap.maxUsefulZoom.toFloat(),
                steps = (baseMap.maxUsefulZoom - MIN_Z - 1).coerceAtLeast(0),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .semantics { contentDescription = zoomRangeCd },
            )
            Text(
                stringResource(R.string.offline_estimate, NumberFormat.getIntegerInstance(locale()).format(est.files), OfflinePlanner.formatBytesRange(est.bytesRange, locale())),
                style = MaterialTheme.typography.titleMedium,
            )
            est.blocked?.let { Text(OfflineTexts.blocked(LocalContext.current.resources, it), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(80) },
                label = { Text(stringResource(R.string.offline_name_hint)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                onClick = { onDownload(req) },
                enabled = est.allowed,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp),
            ) {
                Icon(MapIcons.Download, contentDescription = null)
                Spacer(Modifier.size(8.dp))
                Text(stringResource(R.string.offline_download))
            }
        }
    }
}

@Composable
private fun StorageRow(state: OfflineRegionsUiState, onClearCache: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        Column {
            Text(stringResource(R.string.offline_storage), style = MaterialTheme.typography.titleMedium)
            Text(
                stringResource(R.string.offline_storage_regions, bytes(state.regionBytes)).let { regions ->
                    state.databaseBytes?.let { stringResource(R.string.offline_storage_database, regions, bytes(it)) } ?: regions
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        // A pill button, not link-style text: it deletes data, so it must look like an action.
        OutlinedButton(onClick = onClearCache, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.offline_clear_cache)) }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun RegionCard(
    r: OfflineRegionUi,
    onPause: (Long) -> Unit,
    onResume: (Long) -> Unit,
    onDelete: () -> Unit,
    onShowOnMap: (GeoBounds) -> Unit,
) {
    Card(shape = MaterialTheme.shapes.large) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(r.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        listOfNotNull(
                            stringResource(r.baseMap?.title ?: R.string.offline_unknown_style),
                            stringResource(R.string.offline_zoom_short, r.minZoom, r.maxZoom),
                            r.createdWallMs.takeIf { it > 0 }?.let { DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(it)) },
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                StaticChip(stateLabel(r))
            }
            when (r.state) {
                RegionState.DOWNLOADING -> {
                    val p = r.progress
                    if (p == null || !r.requiredPrecise) LinearWavyProgressIndicator(Modifier.fillMaxWidth())
                    else LinearWavyProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
                }
                RegionState.PAUSED, RegionState.LIMIT_REACHED -> r.progress?.let { p ->
                    LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
                }
                RegionState.COMPLETE -> Unit
            }
            Text(
                if (r.state != RegionState.COMPLETE && r.requiredResources > 0) {
                    val items = "${r.completedResources} / ${r.requiredResources}" + if (!r.requiredPrecise) "+" else ""
                    stringResource(R.string.offline_items, bytes(r.completedBytes), items)
                } else {
                    bytes(r.completedBytes)
                },
                style = MaterialTheme.typography.bodySmall,
            )
            r.lastError?.takeIf { r.state != RegionState.COMPLETE }?.let {
                Text(stringResource(R.string.offline_last_problem, it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            if (r.state == RegionState.LIMIT_REACHED) {
                Text(
                    stringResource(R.string.offline_limit_stopped),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when (r.state) {
                    RegionState.DOWNLOADING -> RegionAction(MapIcons.Pause, stringResource(R.string.offline_pause)) { onPause(r.id) }
                    RegionState.PAUSED -> RegionAction(MapIcons.Play, stringResource(R.string.offline_resume)) { onResume(r.id) }
                    RegionState.COMPLETE, RegionState.LIMIT_REACHED -> Unit
                }
                r.bounds?.let { b -> RegionAction(MapIcons.MyLocation, stringResource(R.string.offline_show_on_map)) { onShowOnMap(b) } }
                Spacer(Modifier.weight(1f))
                RegionAction(MapIcons.Delete, stringResource(R.string.offline_delete), onDelete)
            }
        }
    }
}

@Composable
private fun RegionAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    FilledTonalIconButton(onClick = onClick, modifier = Modifier.size(56.dp)) { Icon(icon, contentDescription = label) }
}

@Composable
private fun stateLabel(r: OfflineRegionUi): String = when (r.state) {
    RegionState.DOWNLOADING -> r.progress?.takeIf { r.requiredPrecise }?.let { "${(it * 100).roundToInt()}\u00A0%" }
        ?: stringResource(R.string.offline_state_downloading)
    RegionState.PAUSED -> stringResource(R.string.offline_state_paused)
    RegionState.COMPLETE -> stringResource(R.string.offline_state_complete)
    RegionState.LIMIT_REACHED -> stringResource(R.string.offline_state_limit)
}

@Composable
@ReadOnlyComposable
private fun locale(): Locale = LocalConfiguration.current.locales[0]

@Composable
@ReadOnlyComposable
private fun bytes(b: Long): String = OfflinePlanner.formatBytes(b, locale())

@Composable
@ReadOnlyComposable
private fun formatKm(m: Double): String =
    if (m < 1000) "${m.roundToInt()}\u00A0m" else String.format(locale(), "%.1f\u00A0km", m / 1000)

private const val MIN_Z = 5

// --- Previews ----------------------------------------------------------------------------------

private val previewBounds = GeoBounds(50.36, 12.88, 50.42, 12.98)

@Preview(heightDp = 900)
@Composable
private fun OfflineRegionsScreenPreview() {
    FieldTickTheme {
        OfflineRegionsScreen(
            state = OfflineRegionsUiState(
                regions = listOf(
                    OfflineRegionUi(1, "Jáchymov dumps", BaseMap.TOPO, previewBounds, 9, 16, 1_766_000_000_000, RegionState.DOWNLOADING, 12_400_000, 410, 900, true, 18_000_000),
                    OfflineRegionUi(2, "Příbram – Bytíz", BaseMap.TOPO, previewBounds, 9, 16, 1_765_000_000_000, RegionState.COMPLETE, 21_000_000, 1300, 1300, true, 20_000_000),
                    OfflineRegionUi(3, "Aerial Jáchymov", BaseMap.SATELLITE, previewBounds, 12, 18, 1_764_000_000_000, RegionState.PAUSED, 3_000_000, 120, 2900, false, 60_000_000, "Connection: timeout"),
                ),
                databaseBytes = 61_000_000,
                visibleAreaEstimate = OfflinePlanner.estimate(OfflineRequest("", BaseMap.TOPO, previewBounds, 9, 16)),
            ),
            baseMap = BaseMap.TOPO,
            onDownload = {}, onPause = {}, onResume = {}, onDelete = {},
        )
    }
}

@Preview
@Composable
private fun OfflineRegionsEmptyPreview() {
    FieldTickTheme {
        OfflineRegionsScreen(OfflineRegionsUiState(), BaseMap.SATELLITE, {}, {}, {}, {})
    }
}

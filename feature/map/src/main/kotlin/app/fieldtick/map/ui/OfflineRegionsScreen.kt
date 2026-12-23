package app.fieldtick.map.ui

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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.map.BaseMap
import app.fieldtick.map.GeoBounds
import app.fieldtick.map.MapViewport
import app.fieldtick.map.OfflineMapManager
import app.fieldtick.map.OfflinePlanner
import app.fieldtick.map.OfflineRegionUi
import app.fieldtick.map.OfflineRegionsUiState
import app.fieldtick.map.OfflineRequest
import app.fieldtick.map.RegionState
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt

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
) {
    val state by manager.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    LaunchedEffect(baseMap, visibleViewport) {
        manager.setVisibleArea(baseMap, visibleViewport?.bounds, visibleViewport?.zoom ?: 0.0)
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
        onUpdate = { id -> scope.launch { manager.update(id) } },
        onDelete = manager::delete,
        onShowOnMap = onShowOnMap,
        onClearCache = manager::clearAmbientCache,
        onMessageShown = manager::consumeMessage,
    )
}

/** Offline areas: download the visible area, list/pause/resume/update/delete, storage usage. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OfflineRegionsScreen(
    state: OfflineRegionsUiState,
    baseMap: BaseMap,
    onDownload: (OfflineRequest) -> Unit,
    onPause: (Long) -> Unit,
    onResume: (Long) -> Unit,
    onUpdate: (Long) -> Unit,
    onDelete: (Long) -> Unit,
    modifier: Modifier = Modifier,
    onShowOnMap: (GeoBounds) -> Unit = {},
    onClearCache: () -> Unit = {},
    onMessageShown: () -> Unit = {},
    onBack: (() -> Unit)? = null,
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
                title = { Text("Offline maps") },
                navigationIcon = {
                    if (onBack != null) {
                        IconButton(onClick = onBack, modifier = Modifier.size(56.dp)) { Icon(MapIcons.Close, contentDescription = "Close") }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = padding.calculateTopPadding() + 8.dp, bottom = padding.calculateBottomPadding() + 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            item(key = "download") { DownloadCard(state, baseMap, onDownload) }
            item(key = "storage") { StorageRow(state, onClearCache) }
            if (state.regions.isEmpty() && !state.busy) {
                item(key = "empty") {
                    Text(
                        "No offline areas yet. Pan the map to where you will prospect, then download it here while you still have signal.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(8.dp),
                    )
                }
            }
            items(state.regions, key = { it.id }) { r ->
                RegionCard(r, onPause, onResume, onUpdate, { confirmDelete = r }, onShowOnMap)
            }
        }
    }

    confirmDelete?.let { r ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Delete “${r.name}”?") },
            text = { Text("The downloaded map data (${OfflinePlanner.formatBytes(r.completedBytes)}) is removed. Tiles shared with other areas are kept.") },
            confirmButton = { TextButton(onClick = { onDelete(r.id); confirmDelete = null }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun DownloadCard(state: OfflineRegionsUiState, baseMap: BaseMap, onDownload: (OfflineRequest) -> Unit) {
    Card(shape = MaterialTheme.shapes.extraLarge, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Download visible area", style = MaterialTheme.typography.titleLarge)
            Text("${baseMap.title}. ${baseMap.offlineNote}", style = MaterialTheme.typography.bodyMedium)
            val base = state.visibleAreaEstimate
            if (!baseMap.offlineAllowed) {
                Text("Offline download is not available for this map style.", color = MaterialTheme.colorScheme.error)
                return@Column
            }
            if (base == null) {
                Text("Open the map and move it to the area you need first.", style = MaterialTheme.typography.bodyMedium)
                return@Column
            }
            val bounds = base.request.bounds
            var minZ by rememberSaveable(bounds, baseMap) { mutableIntStateOf(base.request.minZoom) }
            var maxZ by rememberSaveable(bounds, baseMap) { mutableIntStateOf(base.request.maxZoom) }
            var name by rememberSaveable(bounds) { mutableStateOf("") }
            val req = OfflineRequest(name, baseMap, bounds, minZ, maxZ)
            val est = remember(req) { OfflinePlanner.estimate(req) }

            Text(
                "Area ≈ ${formatKm(bounds.widthMeters)} × ${formatKm(bounds.heightMeters)}",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text("Detail: zoom $minZ – $maxZ", style = MaterialTheme.typography.labelLarge)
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
                    .semantics { contentDescription = "Zoom range from $minZ to $maxZ" },
            )
            Text(
                "≈ ${est.tiles} tiles · ≈ ${OfflinePlanner.formatBytes(est.bytes)}",
                style = MaterialTheme.typography.titleMedium,
            )
            est.blockedReason?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(80) },
                label = { Text("Name (optional)") },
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
                Text("Download")
            }
        }
    }
}

@Composable
private fun StorageRow(state: OfflineRegionsUiState, onClearCache: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.weight(1f)) {
            Text("Storage", style = MaterialTheme.typography.titleMedium)
            Text(
                buildString {
                    append("Offline areas: ").append(OfflinePlanner.formatBytes(state.regionBytes))
                    state.databaseBytes?.let { append(" · map database: ").append(OfflinePlanner.formatBytes(it)) }
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        TextButton(onClick = onClearCache, modifier = Modifier.heightIn(min = 48.dp)) { Text("Clear browsing cache") }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun RegionCard(
    r: OfflineRegionUi,
    onPause: (Long) -> Unit,
    onResume: (Long) -> Unit,
    onUpdate: (Long) -> Unit,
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
                            r.baseMap?.title ?: "Unknown style",
                            "zoom ${r.minZoom}–${r.maxZoom}",
                            r.createdWallMs.takeIf { it > 0 }?.let { DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(it)) },
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                AssistChip(onClick = {}, label = { Text(stateLabel(r)) })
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
                buildString {
                    append(OfflinePlanner.formatBytes(r.completedBytes))
                    if (r.state != RegionState.COMPLETE && r.requiredResources > 0) {
                        append(" · ").append(r.completedResources).append(" / ").append(r.requiredResources)
                        if (!r.requiredPrecise) append("+")
                        append(" items")
                    }
                },
                style = MaterialTheme.typography.bodySmall,
            )
            r.lastError?.takeIf { r.state != RegionState.COMPLETE }?.let {
                Text("Last problem: $it (retrying automatically)", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            if (r.state == RegionState.LIMIT_REACHED) {
                Text(
                    "Stopped at the provider's per-download limit. Delete it and download a smaller area or fewer zoom levels.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when (r.state) {
                    RegionState.DOWNLOADING -> RegionAction(MapIcons.Pause, "Pause") { onPause(r.id) }
                    RegionState.PAUSED -> RegionAction(MapIcons.Play, "Resume") { onResume(r.id) }
                    RegionState.COMPLETE -> RegionAction(MapIcons.Refresh, "Update") { onUpdate(r.id) }
                    RegionState.LIMIT_REACHED -> Unit
                }
                r.bounds?.let { b -> RegionAction(MapIcons.MyLocation, "Show on map") { onShowOnMap(b) } }
                Spacer(Modifier.weight(1f))
                RegionAction(MapIcons.Delete, "Delete", onDelete)
            }
        }
    }
}

@Composable
private fun RegionAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    FilledTonalIconButton(onClick = onClick, modifier = Modifier.size(56.dp)) { Icon(icon, contentDescription = label) }
}

private fun stateLabel(r: OfflineRegionUi): String = when (r.state) {
    RegionState.DOWNLOADING -> r.progress?.takeIf { r.requiredPrecise }?.let { "${(it * 100).roundToInt()} %" } ?: "Downloading"
    RegionState.PAUSED -> "Paused"
    RegionState.COMPLETE -> "Ready offline"
    RegionState.LIMIT_REACHED -> "Limit reached"
}

private fun formatKm(m: Double): String =
    if (m < 1000) "${m.roundToInt()} m" else String.format(java.util.Locale.ROOT, "%.1f km", m / 1000)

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
            onDownload = {}, onPause = {}, onResume = {}, onUpdate = {}, onDelete = {},
        )
    }
}

@Preview
@Composable
private fun OfflineRegionsEmptyPreview() {
    FieldTickTheme {
        OfflineRegionsScreen(OfflineRegionsUiState(), BaseMap.SATELLITE, {}, {}, {}, {}, {})
    }
}

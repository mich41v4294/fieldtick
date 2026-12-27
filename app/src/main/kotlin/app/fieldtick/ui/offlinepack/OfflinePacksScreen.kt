@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)

package app.fieldtick.ui.offlinepack

import app.fieldtick.designsystem.FtSnackbarHost
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardOptions
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.fieldtick.R
import app.fieldtick.data.FindSort
import app.fieldtick.designsystem.FtAction
import app.fieldtick.designsystem.FtBanner
import app.fieldtick.designsystem.FtButtonKind
import app.fieldtick.designsystem.FtButtonRow
import app.fieldtick.designsystem.FtEmptyState
import app.fieldtick.designsystem.FtProgressBar
import app.fieldtick.designsystem.FtRadioRow
import app.fieldtick.designsystem.FtRowGroup
import app.fieldtick.designsystem.FtScreenScaffold
import app.fieldtick.designsystem.FtSection
import app.fieldtick.designsystem.FtSliderRow
import app.fieldtick.designsystem.FtSpacing
import app.fieldtick.designsystem.FtStatusChip
import app.fieldtick.designsystem.FtSwitchRow
import app.fieldtick.designsystem.FtTone
import app.fieldtick.map.BaseMap
import app.fieldtick.map.GeoBounds
import app.fieldtick.map.MapLayerSelection
import app.fieldtick.map.MapViewport
import app.fieldtick.map.OfflineMapManager
import app.fieldtick.map.OfflinePlanner
import app.fieldtick.map.OfflineTexts
import app.fieldtick.map.RegionState
import app.fieldtick.map.pack.ExcludedProvider
import app.fieldtick.map.pack.Freshness
import app.fieldtick.map.pack.OfflinePack
import app.fieldtick.map.pack.PackItemKind
import app.fieldtick.map.pack.PackPlan
import app.fieldtick.map.pack.PackRequest
import app.fieldtick.map.pack.SkipReason
import app.fieldtick.map.pack.StepState
import app.fieldtick.model.coverage.PolygonCodec
import app.fieldtick.app
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt
import app.fieldtick.designsystem.FtDialogConfirmButton
import app.fieldtick.designsystem.FtDialogDismissButton

private enum class AreaMode { VIEW, SAVED, FIND }

private val RADII_KM = listOf(1, 2, 5)

/** Offline packs: choose an area, see what is included and what it costs, download; manage stored packs. */
@Composable
fun OfflinePacksRoute(
    manager: OfflineMapManager,
    baseMap: BaseMap,
    viewport: MapViewport?,
    layerSelection: MapLayerSelection,
    onBack: () -> Unit,
    onShowOnMap: (GeoBounds) -> Unit,
) {
    val context = LocalContext.current
    val controller = remember { OfflinePacks.controller(context) }
    val packs by controller.packs.collectAsStateWithLifecycle()
    val running by controller.running.collectAsStateWithLifecycle()
    val message by controller.message.collectAsStateWithLifecycle()
    val regions by manager.state.collectAsStateWithLifecycle()
    val graph = context.app.graph
    val areas by produceState(emptyList<SavedArea>()) {
        graph.dataAsync().coverage.observeAreas().collect { list ->
            value = list.mapNotNull { a ->
                val poly = PolygonCodec.decode(a.polygon)?.takeIf { it.outer.size >= 3 } ?: return@mapNotNull null
                val b = GeoBounds(poly.outer.minOf { it.lat }, poly.outer.minOf { it.lon }, poly.outer.maxOf { it.lat }, poly.outer.maxOf { it.lon })
                SavedArea(a.id, a.name, b.expandedBy(AREA_MARGIN_M))
            }
        }
    }
    val finds by produceState(emptyList<FindSpot>()) {
        graph.dataAsync().finds.observeFinds(FindSort.NEWEST).collect { list ->
            value = list.mapNotNull { f ->
                val lat = f.find.lat ?: return@mapNotNull null
                val lon = f.find.lon ?: return@mapNotNull null
                FindSpot(f.find.id, f.find.name.ifBlank { "#${f.find.id}" }, lat, lon)
            }.take(MAX_FINDS)
        }
    }
    val snackbar = remember { SnackbarHostState() }
    val msg = message?.let { stringResource(it) }
    LaunchedEffect(msg) {
        if (msg != null) { snackbar.showSnackbar(msg); controller.consumeMessage() }
    }
    var delete by remember { mutableStateOf<OfflinePack?>(null) }
    val now = System.currentTimeMillis()

    FtScreenScaffold(
        title = stringResource(R.string.offline_pack_title),
        onBack = onBack,
        snackbarHost = { FtSnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(
            contentPadding = PaddingValues(
                start = FtSpacing.l, end = FtSpacing.l,
                top = padding.calculateTopPadding() + FtSpacing.s, bottom = padding.calculateBottomPadding() + FtSpacing.xl,
            ),
            verticalArrangement = Arrangement.spacedBy(FtSpacing.xl),
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (packs.any { it.complete && it.freshness(now) != Freshness.FRESH }) {
                item(key = "due") { FtBanner(stringResource(R.string.offline_pack_due_banner), tone = FtTone.Warn) }
            }
            item(key = "new") {
                NewPack(controller, baseMap, viewport, layerSelection, areas, finds)
            }
            item(key = "list-header") {
                Column(verticalArrangement = Arrangement.spacedBy(FtSpacing.xs)) {
                    Text(stringResource(R.string.offline_pack_list), style = MaterialTheme.typography.titleMediumEmphasized)
                    if (packs.isNotEmpty()) {
                        Text(
                            stringResource(R.string.offline_pack_storage, OfflinePlanner.formatBytes(packs.sumOf { it.storedBytes }, androidx.compose.ui.platform.LocalConfiguration.current.locales[0])),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            if (packs.isEmpty()) {
                item(key = "empty") {
                    FtEmptyState(stringResource(R.string.offline_pack_empty_title), message = stringResource(R.string.offline_pack_empty_message))
                }
            }
            items(packs, key = { it.id }) { p ->
                val regionUi = regions.regions.firstOrNull { it.id == p.regionId }
                PackCard(
                    p, p.id in running, regionUi?.takeIf { it.state == RegionState.DOWNLOADING }?.progress, now,
                    onPause = { controller.pause(p.id) }, onResume = { controller.start(p.id) },
                    onUpdate = { controller.refresh(p.id) }, onDelete = { delete = p }, onShow = { onShowOnMap(p.bounds) },
                )
            }
        }
    }

    delete?.let { p ->
        AlertDialog(
            onDismissRequest = { delete = null },
            title = { Text(stringResource(R.string.offline_pack_delete_title, p.name)) },
            text = { Text(stringResource(R.string.offline_pack_delete_text, OfflinePlanner.formatBytes(p.storedBytes, androidx.compose.ui.platform.LocalConfiguration.current.locales[0]))) },
            confirmButton = { FtDialogConfirmButton(onClick = { controller.delete(p.id); delete = null }, destructive = true) { Text(stringResource(R.string.offline_pack_delete)) } },
            dismissButton = { FtDialogDismissButton(onClick = { delete = null }) { Text(stringResource(R.string.offline_pack_cancel)) } },
        )
    }
}

private data class SavedArea(val id: Long, val name: String, val bounds: GeoBounds)
private data class FindSpot(val id: Long, val name: String, val lat: Double, val lon: Double)

private const val AREA_MARGIN_M = 200.0
private const val MAX_FINDS = 30
private const val PACK_MIN_ZOOM = 8

@Composable
private fun NewPack(
    controller: OfflinePackController,
    baseMap: BaseMap,
    viewport: MapViewport?,
    layerSelection: MapLayerSelection,
    areas: List<SavedArea>,
    finds: List<FindSpot>,
) {
    val ctx = LocalContext.current
    val resources = androidx.compose.ui.platform.LocalResources.current
    var mode by remember { mutableStateOf(AreaMode.VIEW) }
    var savedId by remember { mutableStateOf<Long?>(null) }
    var findId by remember { mutableStateOf<Long?>(null) }
    var radiusKm by remember { mutableIntStateOf(2) }
    var name by remember { mutableStateOf("") }
    var lidar by remember { mutableStateOf(true) }
    var dem by remember { mutableStateOf(true) }
    var community by remember { mutableStateOf(true) }
    var detail by remember { mutableStateOf<Int?>(null) }

    val saved = areas.firstOrNull { it.id == (savedId ?: areas.firstOrNull()?.id) }
    val find = finds.firstOrNull { it.id == (findId ?: finds.firstOrNull()?.id) }
    val bounds: GeoBounds? = when (mode) {
        AreaMode.VIEW -> viewport?.bounds
        AreaMode.SAVED -> saved?.bounds
        AreaMode.FIND -> find?.let { GeoBounds(it.lat, it.lon, it.lat, it.lon).expandedBy(radiusKm * 1000.0) }
    }?.takeIf { it.isValid }
    val defaultName = when (mode) {
        AreaMode.VIEW -> stringResource(R.string.offline_pack_area_view)
        AreaMode.SAVED -> saved?.name.orEmpty()
        AreaMode.FIND -> find?.name.orEmpty()
    }
    val layers = layerSelection.copy(lidar = lidar)
    val suggested = remember(baseMap, bounds, layers) { bounds?.let { OfflinePlanner.suggestMaxZoom(baseMap, it, PACK_MIN_ZOOM, layers = layers) } }
    val maxZoom = (detail ?: suggested ?: PACK_MIN_ZOOM).coerceIn(PACK_MIN_ZOOM, baseMap.maxUsefulZoom)
    val request = bounds?.let {
        PackRequest(
            name = name.ifBlank { defaultName }.take(60), bounds = it, minZoom = PACK_MIN_ZOOM, maxZoom = maxZoom, baseMap = baseMap, layers = layers,
            includeDem = dem, includeCommunity = community, savedAreaId = if (mode == AreaMode.SAVED) saved?.id else null,
        )
    }
    val plan = remember(request) { request?.let { controller.plan(it) } }

    Column(verticalArrangement = Arrangement.spacedBy(FtSpacing.l)) {
        FtRowGroup(header = stringResource(R.string.offline_pack_area)) {
            row { s -> FtRadioRow(stringResource(R.string.offline_pack_area_view), mode == AreaMode.VIEW, { mode = AreaMode.VIEW }, shapes = s) }
            row { s -> FtRadioRow(stringResource(R.string.offline_pack_area_saved), mode == AreaMode.SAVED, { mode = AreaMode.SAVED }, shapes = s) }
            row { s -> FtRadioRow(stringResource(R.string.offline_pack_area_find), mode == AreaMode.FIND, { mode = AreaMode.FIND }, shapes = s) }
        }
        when (mode) {
            AreaMode.VIEW -> if (viewport == null) Text(stringResource(R.string.offline_pack_area_no_view), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            AreaMode.SAVED -> if (areas.isEmpty()) {
                Text(stringResource(R.string.offline_pack_area_none_saved), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else FtRowGroup {
                areas.forEach { a -> row { s -> FtRadioRow(a.name.ifBlank { "#${a.id}" }, a.id == saved?.id, { savedId = a.id }, shapes = s) } }
            }
            AreaMode.FIND -> if (finds.isEmpty()) {
                Text(stringResource(R.string.offline_pack_area_none_finds), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                FtRowGroup {
                    finds.forEach { f -> row { s -> FtRadioRow(f.name, f.id == find?.id, { findId = f.id }, shapes = s) } }
                }
                FtRowGroup(header = stringResource(R.string.offline_pack_radius)) {
                    RADII_KM.forEach { km -> row { s -> FtRadioRow("$km\u00A0km", km == radiusKm, { radiusKm = km }, shapes = s) } }
                }
            }
        }
        OutlinedTextField(
            value = name, onValueChange = { name = it.take(60) }, singleLine = true,
            label = { Text(stringResource(R.string.offline_pack_name)) }, placeholder = { Text(defaultName) },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), modifier = Modifier.fillMaxWidth(),
        )
        FtRowGroup {
            row { s ->
                FtSliderRow(
                    title = stringResource(R.string.offline_pack_detail), value = maxZoom.toFloat(),
                    valueRange = PACK_MIN_ZOOM.toFloat()..baseMap.maxUsefulZoom.toFloat(), steps = (baseMap.maxUsefulZoom - PACK_MIN_ZOOM - 1).coerceAtLeast(0),
                    onValueChangeFinished = { detail = it.roundToInt() }, valueLabel = { resources.getString(R.string.offline_pack_detail_value, it.roundToInt()) }, shapes = s,
                )
            }
            row { s -> FtSwitchRow(stringResource(R.string.offline_pack_inc_lidar), lidar, { lidar = it }, shapes = s, summary = stringResource(R.string.offline_pack_inc_lidar_desc)) }
            row { s -> FtSwitchRow(stringResource(R.string.offline_pack_inc_dem), dem, { dem = it }, shapes = s) }
            row { s -> FtSwitchRow(stringResource(R.string.offline_pack_inc_community), community, { community = it }, shapes = s, summary = stringResource(R.string.offline_pack_inc_community_desc)) }
        }
        if (plan != null && request != null) {
            PlanCard(plan, onStart = { controller.create(request) })
        }
    }
}

@Composable
internal fun PlanCard(plan: PackPlan, onStart: () -> Unit) {
    val res = LocalContext.current.resources
    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
    val nf = java.text.NumberFormat.getIntegerInstance(locale)
    val req = plan.request
    FtSection(header = stringResource(R.string.offline_pack_plan)) {
        val map = plan.item(PackItemKind.MAP_TILES)
        PlanLine(
            if (map.included) stringResource(R.string.offline_pack_plan_map, nf.format(plan.tiles.tiles), OfflinePlanner.formatBytes(plan.tiles.bytes, locale), req.minZoom, req.maxZoom)
            else stringResource(R.string.offline_pack_plan_map_none),
        )
        plan.excluded.forEach { PlanLine(excludedText(it), warn = true) }
        val dem = plan.item(PackItemKind.DEM)
        PlanLine(
            when {
                dem.included -> stringResource(R.string.offline_pack_plan_dem, OfflinePlanner.formatBytes(dem.estimatedBytes, locale))
                dem.skip == SkipReason.AREA_TOO_LARGE -> stringResource(R.string.offline_pack_plan_dem_large)
                else -> stringResource(R.string.offline_pack_plan_dem_off)
            },
        )
        PlanLine(
            if (plan.item(PackItemKind.PLACES).detail == "covered") stringResource(R.string.offline_pack_plan_places)
            else stringResource(R.string.offline_pack_plan_places_far),
        )
        val com = plan.item(PackItemKind.COMMUNITY)
        PlanLine(
            if (com.included) stringResource(R.string.offline_pack_plan_community, com.detail.orEmpty(), OfflinePlanner.formatBytes(com.estimatedBytes, locale))
            else stringResource(R.string.offline_pack_plan_community_none),
        )
        PlanLine(stringResource(R.string.offline_pack_plan_user))
        Text(stringResource(R.string.offline_pack_total, OfflinePlanner.formatBytes(plan.totalBytes, locale)), style = MaterialTheme.typography.titleSmallEmphasized)
        plan.blocked?.let { FtBanner(OfflineTexts.blocked(res, it), tone = FtTone.Error) }
        Text(stringResource(R.string.offline_pack_privacy), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FtButtonRow(listOf(FtAction(stringResource(R.string.offline_pack_start), onStart, FtButtonKind.Filled, enabled = plan.allowed)))
    }
}

@Composable
private fun excludedText(e: ExcludedProvider): String {
    val why = stringResource(if (e.reason == SkipReason.TERMS_PROHIBIT) R.string.offline_pack_why_prohibit else R.string.offline_pack_why_unverified)
    return stringResource(R.string.offline_pack_plan_excluded, e.terms.provider.displayName, why)
}

@Composable
private fun PlanLine(text: String, warn: Boolean = false) {
    Text(
        text, style = MaterialTheme.typography.bodyMedium,
        color = if (warn) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
    )
}

@Composable
internal fun PackCard(
    p: OfflinePack,
    isRunning: Boolean,
    tileProgress: Float?,
    now: Long,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onUpdate: () -> Unit,
    onDelete: () -> Unit,
    onShow: () -> Unit,
) {
    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
    val date = DateFormat.getDateInstance(DateFormat.MEDIUM, locale)
    val fresh = p.freshness(now)
    FtSection(header = p.name) {
        Row2 {
            val (label, tone) = when {
                isRunning -> stringResource(R.string.offline_pack_state_downloading) to FtTone.Syncing
                p.complete -> stringResource(R.string.offline_pack_state_ready) to FtTone.Ok
                p.failed -> stringResource(R.string.offline_pack_state_failed) to FtTone.Warn
                else -> stringResource(R.string.offline_pack_state_paused) to FtTone.Neutral
            }
            FtStatusChip(label, tone)
            when (fresh) {
                Freshness.DUE -> FtStatusChip(stringResource(R.string.offline_pack_due), FtTone.Warn)
                Freshness.DUE_SOON -> p.refreshDueMs?.let { FtStatusChip(stringResource(R.string.offline_pack_due_soon, date.format(Date(it))), FtTone.Neutral) }
                Freshness.FRESH -> Unit
            }
        }
        Text(
            stringResource(R.string.offline_pack_meta, OfflinePlanner.formatBytes(p.storedBytes, locale), p.minZoom, p.maxZoom),
            style = MaterialTheme.typography.bodyMedium,
        )
        p.completedMs?.let { Text(stringResource(R.string.offline_pack_updated, date.format(Date(it))), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if (isRunning) FtProgressBar(progress = tileProgress?.let { v -> { v } })
        listOf(PackItemKind.MAP_TILES to R.string.offline_pack_step_map, PackItemKind.DEM to R.string.offline_pack_step_dem, PackItemKind.COMMUNITY to R.string.offline_pack_step_community).forEach { (kind, title) ->
            val step = p.step(kind) ?: return@forEach
            val t = stringResource(title)
            val line = when (step.state) {
                StepState.DONE -> stringResource(R.string.offline_pack_step_done, t, listOfNotNull(step.detail, step.bytes.takeIf { it > 0 }?.let { OfflinePlanner.formatBytes(it, locale) }).joinToString(", ").ifBlank { "0" })
                StepState.RUNNING -> stringResource(R.string.offline_pack_step_running, t)
                StepState.PENDING -> stringResource(R.string.offline_pack_step_pending, t)
                StepState.FAILED -> stringResource(R.string.offline_pack_step_failed, t, step.error.orEmpty())
                StepState.SKIPPED -> stringResource(R.string.offline_pack_step_skipped, t)
            }
            Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val actions = buildList {
            if (isRunning) add(FtAction(stringResource(R.string.offline_pack_pause), onPause, FtButtonKind.Tonal))
            else if (!p.complete) add(FtAction(stringResource(R.string.offline_pack_resume), onResume, FtButtonKind.Filled))
            else add(FtAction(stringResource(R.string.offline_pack_update), onUpdate, if (fresh == Freshness.FRESH) FtButtonKind.Tonal else FtButtonKind.Filled))
            add(FtAction(stringResource(R.string.offline_pack_show), onShow, FtButtonKind.Outlined))
            add(FtAction(stringResource(R.string.offline_pack_delete), onDelete, FtButtonKind.Text))
        }
        FtButtonRow(actions)
    }
}

@Composable
private fun Row2(content: @Composable () -> Unit) {
    androidx.compose.foundation.layout.FlowRow(
        horizontalArrangement = Arrangement.spacedBy(FtSpacing.s), verticalArrangement = Arrangement.spacedBy(FtSpacing.s),
    ) { content() }
}

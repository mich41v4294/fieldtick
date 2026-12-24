package app.fieldtick.ui.records

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.fieldtick.R
import app.fieldtick.map.BaseMap
import app.fieldtick.map.DoseColorScale
import app.fieldtick.map.GeoBounds
import app.fieldtick.map.HeatCell
import app.fieldtick.map.LatLon
import app.fieldtick.map.MapFind
import app.fieldtick.map.MapTrackPoint
import app.fieldtick.map.ui.SurveyMap
import app.fieldtick.map.ui.rememberSurveyMapController
import app.fieldtick.model.DoseRateUnit
import app.fieldtick.model.MapStyle
import app.fieldtick.sessions.format.SessionFormat
import app.fieldtick.sessions.ui.LocalSessionChartSelection
import app.fieldtick.sessions.ui.SessionChartSelection
import app.fieldtick.sessions.ui.common.currentLocale
import app.fieldtick.sessions.ui.theme.LocalDisplayZone
import kotlinx.coroutines.delay
import kotlin.math.abs

/**
 * False = draw the schematic (Canvas) map instead of MapLibre. MapLibre cannot render under Robolectric,
 * so tests provide `false`; production leaves the default.
 */
val LocalRecordsMapEnabled = staticCompositionLocalOf { true }

private const val CHART_SELECTION_FIND_ID = "chart-selection"

/**
 * A survey map used by records. Find previews stay touch-swallowing; session walks pass
 * [interactive] to get MapLibre gestures, zoom controls and a fullscreen view. The chart selection is
 * supplied by [SessionDetailScreen] through [LocalSessionChartSelection].
 */
@Composable
internal fun RecordsMapPreview(
    style: MapStyle,
    track: List<MapTrackPoint>,
    heat: List<HeatCell>,
    finds: List<MapFind>,
    colorScale: DoseColorScale,
    description: String,
    modifier: Modifier = Modifier,
    interactive: Boolean = false,
    doseUnit: DoseRateUnit = DoseRateUnit.MICRO_SV_H,
) {
    val selection = if (interactive) LocalSessionChartSelection.current else null
    val selectedPoint = selection?.let { nearestTrackPoint(track, it.timeMs) }
    RecordsMapPreviewContent(
        style = style,
        track = track,
        heat = heat,
        finds = finds,
        colorScale = colorScale,
        description = description,
        modifier = modifier,
        interactive = interactive,
        doseUnit = doseUnit,
        selection = selection,
        selectedPoint = selectedPoint,
        allowFullscreen = true,
    )
}

@Composable
private fun RecordsMapPreviewContent(
    style: MapStyle,
    track: List<MapTrackPoint>,
    heat: List<HeatCell>,
    finds: List<MapFind>,
    colorScale: DoseColorScale,
    description: String,
    modifier: Modifier,
    interactive: Boolean,
    doseUnit: DoseRateUnit,
    selection: SessionChartSelection?,
    selectedPoint: MapTrackPoint?,
    allowFullscreen: Boolean,
) {
    val bounds = remember(track, finds) { boundsOf(track, finds) } ?: return
    val controller = rememberSurveyMapController()
    val schematic = !LocalRecordsMapEnabled.current || LocalInspectionMode.current
    var fullscreenOpen by remember { mutableStateOf(false) }
    val locale = currentLocale()
    val zone = LocalDisplayZone.current
    val mapDescription = if (selection != null && selectedPoint != null) {
        stringResource(
            R.string.rec_map_session_selection_cd,
            SessionFormat.time(selection.timeMs, locale, zone),
            SessionFormat.latLon(selectedPoint.lat, selectedPoint.lon),
            SessionFormat.doseRateWithUnit(selection.doseRateMicroSvH, locale, doseUnit),
        )
    } else {
        description
    }
    val selectedFind = selectedPoint?.let { p ->
        val s = selection ?: return@let null
        MapFind(
            id = CHART_SELECTION_FIND_ID,
            lat = p.lat,
            lon = p.lon,
            title = SessionFormat.time(s.timeMs, locale, zone),
            doseRateMicroSvH = s.doseRateMicroSvH,
        )
    }
    val renderedFinds = remember(finds, selectedFind) {
        if (selectedFind == null) finds else finds + selectedFind
    }
    val mapSemantics = if (interactive) {
        Modifier.semantics {
            contentDescription = mapDescription
            testTag = if (allowFullscreen) "session_map" else "session_map_fullscreen"
        }
    } else {
        Modifier.clearAndSetSemantics { contentDescription = description }
    }

    Box(modifier.then(mapSemantics)) {
        CompositionLocalProvider(LocalInspectionMode provides (schematic || LocalInspectionMode.current)) {
            SurveyMap(
                baseMap = BaseMap.forStyle(style),
                track = track,
                heatCells = heat,
                finds = renderedFinds,
                selectedFindId = selectedFind?.id,
                position = null,
                modifier = Modifier.matchParentSize(),
                colorScale = colorScale,
                followPosition = false,
                showControls = interactive,
                initialCenter = bounds.center,
                initialZoom = if (finds.size == 1 && track.isEmpty()) 16.0 else 15.0,
                controller = controller,
            )
        }
        // Keep the old preview behaviour for find details: the parent column keeps scrolling.
        if (!interactive) {
            Box(Modifier.matchParentSize().pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } })
        }
        if (interactive && allowFullscreen) {
            IconButton(
                onClick = { fullscreenOpen = true },
                modifier = Modifier.align(Alignment.TopEnd).padding(8.dp).semantics { testTag = "session_map_fullscreen_button" },
            ) {
                Icon(
                    Icons.Rounded.Fullscreen,
                    contentDescription = stringResource(R.string.rec_map_fullscreen),
                )
            }
        }
    }

    if (!schematic && (track.isNotEmpty() || finds.size > 1)) {
        LaunchedEffect(bounds) {
            // The MapLibre map attaches asynchronously; retry until the camera can be moved.
            repeat(40) {
                if (controller.fitBounds(bounds, paddingPx = 64)) return@LaunchedEffect
                delay(150)
            }
        }
        // A chart scrub brings the corresponding sample into view, including in the fullscreen map.
        LaunchedEffect(selectedPoint, controller.isReady) {
            val p = selectedPoint ?: return@LaunchedEffect
            repeat(40) {
                if (controller.flyTo(LatLon(p.lat, p.lon), maxOf(controller.zoom, 16.0))) return@LaunchedEffect
                delay(150)
            }
        }
    }

    if (fullscreenOpen) {
        Dialog(
            onDismissRequest = { fullscreenOpen = false },
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.scrim)) {
                RecordsMapPreviewContent(
                    style = style,
                    track = track,
                    heat = heat,
                    finds = finds,
                    colorScale = colorScale,
                    description = description,
                    modifier = Modifier.fillMaxSize(),
                    interactive = true,
                    doseUnit = doseUnit,
                    selection = selection,
                    selectedPoint = selectedPoint,
                    allowFullscreen = false,
                )
                IconButton(
                    onClick = { fullscreenOpen = false },
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .windowInsetsPadding(WindowInsets.safeDrawing)
                        .padding(8.dp),
                ) {
                    Icon(
                        Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.rec_map_close_fullscreen),
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}

/** Nearest GPS sample to a chart timestamp; samples without a wall time are not eligible. */
internal fun nearestTrackPoint(track: List<MapTrackPoint>, timeMs: Long): MapTrackPoint? =
    track.filter { it.wallMs != null }.minByOrNull { p ->
        val delta = p.wallMs!! - timeMs
        if (delta == Long.MIN_VALUE) Long.MAX_VALUE else abs(delta)
    }

internal fun boundsOf(track: List<MapTrackPoint>, finds: List<MapFind>): GeoBounds? {
    val pts = track.asSequence().map { LatLon(it.lat, it.lon) } + finds.asSequence().map { LatLon(it.lat, it.lon) }
    var b: GeoBounds? = null
    for (p in pts) {
        if (!p.isValid) continue
        b = b?.include(p) ?: GeoBounds(p.lat, p.lon, p.lat, p.lon)
    }
    // A single spot (or a tiny walk) still gets a sensible frame.
    return b?.let { if (it.widthMeters < 80 && it.heightMeters < 80) it.expandedBy(60.0) else it }
}

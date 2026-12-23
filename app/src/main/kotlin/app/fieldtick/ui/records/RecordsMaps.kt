package app.fieldtick.ui.records

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import app.fieldtick.map.BaseMap
import app.fieldtick.map.DoseColorScale
import app.fieldtick.map.GeoBounds
import app.fieldtick.map.HeatCell
import app.fieldtick.map.LatLon
import app.fieldtick.map.MapFind
import app.fieldtick.map.MapTrackPoint
import app.fieldtick.map.ui.SurveyMap
import app.fieldtick.map.ui.rememberSurveyMapController
import app.fieldtick.model.MapStyle
import kotlinx.coroutines.delay

/**
 * False = draw the schematic (Canvas) map instead of MapLibre. MapLibre cannot render under Robolectric,
 * so tests provide `false`; production leaves the default.
 */
val LocalRecordsMapEnabled = staticCompositionLocalOf { true }

/**
 * A non-interactive survey map: the track / heat cells / finds framed to fit. Touches are swallowed by
 * an overlay (the parent column keeps scrolling); no controls, no follow mode.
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
) {
    val bounds = remember(track, finds) { boundsOf(track, finds) } ?: return
    val controller = rememberSurveyMapController()
    val schematic = !LocalRecordsMapEnabled.current || LocalInspectionMode.current
    Box(modifier.clearAndSetSemantics { contentDescription = description }) {
        CompositionLocalProvider(LocalInspectionMode provides (schematic || LocalInspectionMode.current)) {
            SurveyMap(
                baseMap = BaseMap.forStyle(style),
                track = track,
                heatCells = heat,
                finds = finds,
                position = null,
                modifier = Modifier.matchParentSize(),
                colorScale = colorScale,
                followPosition = false,
                showControls = false,
                initialCenter = bounds.center,
                initialZoom = if (finds.size == 1 && track.isEmpty()) 16.0 else 15.0,
                controller = controller,
            )
        }
        // Swallow touches so the map neither pans nor steals the parent's scroll gestures.
        Box(Modifier.matchParentSize().pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } })
    }
    if (!schematic && (track.isNotEmpty() || finds.size > 1)) {
        LaunchedEffect(bounds) {
            // The MapLibre map attaches asynchronously; retry until the camera can be moved.
            repeat(40) {
                if (controller.fitBounds(bounds, paddingPx = 64)) return@LaunchedEffect
                delay(150)
            }
        }
    }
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

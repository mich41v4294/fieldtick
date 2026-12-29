package app.fieldtick.ui.records

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.fieldtick.R
import app.fieldtick.map.BaseMap
import app.fieldtick.map.DoseColorScale
import app.fieldtick.map.GeoBounds
import app.fieldtick.map.GroupMapMember
import app.fieldtick.map.GroupMapState
import app.fieldtick.model.UnitFormat
import app.fieldtick.ui.map.rememberGroupPlugin
import app.fieldtick.map.HeatCell
import app.fieldtick.map.LatLon
import app.fieldtick.map.MapFind
import app.fieldtick.map.MapPosition
import app.fieldtick.map.MapTrackPoint
import app.fieldtick.map.ui.FollowInsets
import app.fieldtick.map.ui.SurveyMap
import app.fieldtick.map.ui.rememberSurveyMapController
import app.fieldtick.model.DoseRateUnit
import app.fieldtick.model.MapStyle
import app.fieldtick.sessions.format.SessionFormat
import app.fieldtick.sessions.playback.LocalSessionPlayback
import app.fieldtick.sessions.spectra.LocalSessionTrackColouring
import app.fieldtick.sessions.spectra.TrackColour
import app.fieldtick.sessions.playback.PlaybackMapBar
import app.fieldtick.sessions.ui.LocalSessionChartSelection
import app.fieldtick.sessions.ui.LocalSessionChartSelectionSink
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
 * A survey map used by records. Find previews stay touch-swallowing. Session walks pass [interactive]
 * for a static inline preview — no map gestures, no controls — which opens the full-screen map (with
 * zoom controls and a tappable track) on tap. The chart selection is supplied by [SessionDetailScreen]
 * through [LocalSessionChartSelection].
 */
/**
 * The map of the share sheets' "Trim start and end" control: the kept part of the walks as the usual dose-coloured track, the
 * left-out start and end dashed grey with the real ends as hollow dots, and the new start and end marked where the shared track
 * begins and ends. A still preview framed on the whole walk (it does not move while the handles are dragged).
 */
@Composable
internal fun TrimMapPreview(style: MapStyle, walks: List<app.fieldtick.sessions.model.TrimMapWalk>, colorScale: DoseColorScale, modifier: Modifier = Modifier) {
    fun mp(p: app.fieldtick.sessions.model.TrimMapPoint) = MapTrackPoint(p.lat, p.lon, p.doseRate, wallMs = p.wallMs)
    fun ll(p: app.fieldtick.sessions.model.TrimMapPoint) = LatLon(p.lat, p.lon)
    val all = remember(walks.map { it.all }) { walks.flatMap { w -> w.all.map(::mp) } }
    val kept = walks.flatMap { w -> w.kept.map(::mp) }
    val plugin = remember { app.fieldtick.map.ui.TrimMapPlugin() }
    val trimState = app.fieldtick.map.ui.TrimMapPlugin.State(
        cut = walks.flatMap { w -> listOf(w.cutStart.map(::ll), w.cutEnd.map(::ll)) }.filter { it.size >= 2 },
        newStarts = walks.mapNotNull { it.newStart?.let(::ll) },
        newEnds = walks.mapNotNull { it.newEnd?.let(::ll) },
        realEnds = walks.flatMap { w -> listOfNotNull(w.realStart, w.realEnd).map(::ll) },
    )
    // Updated while composing (not in an effect): the schematic map of previews and tests reads the plugin in this same pass.
    remember(trimState) { plugin.update(trimState); trimState }
    RecordsMapPreviewContent(
        style = style, track = kept, heat = emptyList(), finds = emptyList(), colorScale = colorScale,
        description = "", modifier = modifier, interactive = false, doseUnit = app.fieldtick.model.DoseRateUnit.MICRO_SV_H,
        selection = null, selectedPoint = null, allowFullscreen = false, extraPlugins = listOf(plugin), fitTo = all, compactFit = true,
    )
}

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
    /** Other members' tracks of the group outing, drawn in their colours with their initial at the end. */
    friendTracks: List<GroupMapMember> = emptyList(),
) {
    // The timeline playback feeds the map ~5 times a second while playing; without one the chart's selection is used.
    val playback = LocalSessionPlayback.current?.takeIf { it.data.isUsable }
    val chartSelection = LocalSessionChartSelection.current
    val selection = if (interactive) (if (playback != null) playback.mapSelection else chartSelection) else null
    val selectedPoint = selection?.let { nearestTrackPoint(track, it.timeMs) }
    // "Track colour: U / Th / K" of the session screen: the walk's own line recoloured by its spectra (the dose colours stay below it).
    val colouring = LocalSessionTrackColouring.current
    val chainPlugin = remember { app.fieldtick.map.ui.ChainTrackPlugin() }
    val chainSegments = remember(colouring) {
        if (colouring?.mode != TrackColour.CHAIN) emptyList() else colouring.stretches.map { st ->
            app.fieldtick.map.ui.ChainTrackPlugin.Segment(List(st.lat.size) { LatLon(st.lat[it], st.lon[it]) }, st.argb)
        }
    }
    SideEffect { chainPlugin.update(chainSegments) }
    // The peak locator's estimates of this session: dashed circle and pin, as on the live map.
    val peaks = app.fieldtick.sessions.ui.LocalSessionPeaks.current
    val peakPlugin = remember { app.fieldtick.map.ui.PeakMapPlugin() }
    SideEffect { peakPlugin.updateAll(peaks.map { app.fieldtick.map.ui.PeakPin(it.lat, it.lon, it.radiusM) }) }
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
        friendTracks = friendTracks,
        extraPlugins = listOf(chainPlugin, peakPlugin),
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
    friendTracks: List<GroupMapMember> = emptyList(),
    /** Full-screen only: a tap on the track reports the sample, shown in a bottom sheet. */
    onTrackPointClick: (MapTrackPoint) -> Unit = {},
    /** More overlays (the trim control's cut parts and ends). */
    extraPlugins: List<app.fieldtick.map.ui.MapOverlayPlugin> = emptyList(),
    /** Frame these points instead of [track] (the trim map frames the whole walk while only the kept part is the track). */
    fitTo: List<MapTrackPoint>? = null,
    /** Small previews (the 200 dp trim map) keep markers clear of the attribution band only; the default suits big maps. */
    compactFit: Boolean = false,
) {
    val framed = fitTo ?: track
    val bounds = remember(framed, finds, friendTracks) { boundsOf(framed, finds, friendTracks) } ?: return
    // The friends' tracks of a group outing: the group overlay of the Map tab, with nobody "live" (faded end markers).
    val friendPlugin = if (friendTracks.isNotEmpty()) {
        rememberGroupPlugin(GroupMapState(members = friendTracks, hideAfterMin = 0), visible = true, onSelect = {})
    } else {
        null
    }
    val controller = rememberSurveyMapController()
    val schematic = !LocalRecordsMapEnabled.current || LocalInspectionMode.current
    var fullscreenOpen by remember { mutableStateOf(false) }
    var trackPoint by remember { mutableStateOf<MapTrackPoint?>(null) }
    val chartSelectionSink = LocalSessionChartSelectionSink.current
    val playback = LocalSessionPlayback.current?.takeIf { it.data.isUsable }
    // Full-screen map of a session with a timeline: the camera follows the marker until the user pans; the locate button follows again.
    val followMarker = playback != null && !allowFullscreen && selectedPoint != null
    // Constant, so the camera does not re-frame as bars change: close button on top, the transport bar and attribution below.
    val playbackInsets = with(LocalDensity.current) {
        FollowInsets(left = 24.dp.roundToPx(), top = 72.dp.roundToPx(), right = 24.dp.roundToPx(), bottom = 200.dp.roundToPx())
    }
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
    // The inline session map is a static preview: it handles no gestures, and a tap on it opens the
    // full-screen map, where the controls and the tappable track live.
    val inlinePreview = interactive && allowFullscreen
    val openFullscreenLabel = stringResource(R.string.rec_map_fullscreen)

    Box(modifier.then(mapSemantics)) {
        CompositionLocalProvider(LocalInspectionMode provides (schematic || LocalInspectionMode.current)) {
            SurveyMap(
                baseMap = BaseMap.forStyle(style),
                track = track,
                heatCells = heat,
                finds = renderedFinds,
                selectedFindId = selectedFind?.id,
                position = if (followMarker) selectedPoint?.let { MapPosition(it.lat, it.lon, accuracyM = 0f) } else null,
                modifier = Modifier.matchParentSize(),
                colorScale = colorScale,
                followPosition = followMarker && playback?.followMap == true,
                onFollowPositionChange = { playback?.followMap = it },
                playbackInsets = if (followMarker) playbackInsets else null,
                showControls = interactive && !allowFullscreen,
                gesturesEnabled = !inlinePreview,
                onTrackClick = if (interactive && !allowFullscreen) onTrackPointClick else null,
                initialCenter = bounds.center,
                initialZoom = if (finds.size == 1 && track.isEmpty()) 16.0 else 15.0,
                controller = controller,
                plugins = listOfNotNull(friendPlugin) + extraPlugins,
            )
        }
        // Keep the old preview behaviour for find details: the parent column keeps scrolling.
        if (!interactive) {
            Box(Modifier.matchParentSize().pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } })
        }
        if (inlinePreview) {
            // On top of the map (the Map tab's overlay pattern): takes the tap before the map below
            // can handle it and opens the full-screen map.
            Box(
                Modifier.matchParentSize()
                    .clickable(onClickLabel = openFullscreenLabel, role = Role.Button) { fullscreenOpen = true }
                    .semantics { testTag = "session_map_open_fullscreen" },
            )
        }
    }

    val density = LocalDensity.current
    if (!schematic && (framed.isNotEmpty() || finds.size > 1 || friendTracks.isNotEmpty())) {
        // The attribution band (bottom) and the fullscreen map's close button / bars cover the map's edges:
        // keep the track ends and find markers clear of them (a marker's pin extends above its point).
        val side = with(density) { (if (compactFit) 28.dp else 48.dp).roundToPx() }
        val top = with(density) { (if (compactFit) 28.dp else if (allowFullscreen) 56.dp else 88.dp).roundToPx() }
        val bottom = with(density) { (if (compactFit) 36.dp else if (allowFullscreen) 72.dp else if (playback != null) 200.dp else 128.dp).roundToPx() }
        LaunchedEffect(bounds, side, top, bottom) {
            // The MapLibre map attaches asynchronously; retry until the camera can be moved.
            repeat(40) {
                if (controller.fitBounds(bounds, side, top, side, bottom)) return@LaunchedEffect
                delay(150)
            }
        }
        // A chart scrub brings the corresponding sample into view, including in the fullscreen map.
        LaunchedEffect(selectedPoint, controller.isReady) {
            // With a timeline the map frames the whole walk (inline) or follows the marker (full screen, respecting a pan):
            // flying to every replayed sample at 16+ zoom made the inline map zoom in and out and the camera restart.
            if (playback != null) return@LaunchedEffect
            val p = selectedPoint ?: return@LaunchedEffect
            repeat(40) {
                if (controller.flyTo(LatLon(p.lat, p.lon), maxOf(controller.zoom, 16.0))) return@LaunchedEffect
                delay(150)
            }
        }
    }

    if (fullscreenOpen) {
        Dialog(
            onDismissRequest = { fullscreenOpen = false; trackPoint = null },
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
                    friendTracks = friendTracks,
                    onTrackPointClick = {
                        trackPoint = it
                        // Tapping the track also highlights that position on the session's profile and dose charts.
                        it.wallMs?.let { t -> chartSelectionSink(SessionChartSelection(t, it.doseRateMicroSvH, it.doseRateMicroSvH)) }
                    },
                )
                // Tonal container: a bare icon vanished over the map and the track.
                FilledTonalIconButton(
                    onClick = { fullscreenOpen = false; trackPoint = null },
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .windowInsetsPadding(WindowInsets.safeDrawing)
                        .padding(8.dp),
                ) {
                    Icon(
                        Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.rec_map_close_fullscreen),
                    )
                }
                // With a timeline the transport bar shows the tapped sample's reading and keeps the map free;
                // otherwise a tapped track sample's time, dose rate and position come in a bottom sheet.
                val bar = LocalSessionPlayback.current?.takeIf { it.data.isUsable }
                if (bar != null) {
                    PlaybackMapBar(
                        bar, doseUnit,
                        // Above the attribution band (40 dp) and left of the map's zoom / locate controls.
                        Modifier.align(Alignment.BottomStart).windowInsetsPadding(WindowInsets.safeDrawing).padding(start = 12.dp, end = 84.dp, bottom = 48.dp),
                    )
                } else {
                    trackPoint?.let { p -> TrackPointSheet(point = p, doseUnit = doseUnit, onDismiss = { trackPoint = null }) }
                }
            }
        }
    }
}

/** Info about a tapped track sample of the full-screen session map (bottom sheet). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TrackPointSheet(point: MapTrackPoint, doseUnit: DoseRateUnit, onDismiss: () -> Unit) {
    val locale = currentLocale()
    val zone = LocalDisplayZone.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 32.dp)) {
            Text(stringResource(R.string.rec_map_track_point_title), style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.size(12.dp))
            TrackPointRow(
                stringResource(R.string.rec_map_track_point_time),
                point.wallMs?.let { SessionFormat.time(it, locale, zone) } ?: UnitFormat.DASH,
            )
            TrackPointRow(
                stringResource(R.string.rec_map_track_point_dose),
                SessionFormat.doseRateWithUnit(point.doseRateMicroSvH, locale, doseUnit),
            )
            TrackPointRow(stringResource(R.string.rec_map_track_point_location), SessionFormat.latLon(point.lat, point.lon))
            if (point.wallMs == null && point.elapsedMs > 0) {
                TrackPointRow(stringResource(R.string.rec_map_track_point_elapsed), SessionFormat.duration(point.elapsedMs))
            }
        }
    }
}

@Composable
private fun TrackPointRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(96.dp),
        )
        Text(value, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
    }
}

/** Nearest GPS sample to a chart timestamp; samples without a wall time are not eligible. */
internal fun nearestTrackPoint(track: List<MapTrackPoint>, timeMs: Long): MapTrackPoint? {
    // A plain loop: this runs on every cursor move of the timeline, so it must not allocate.
    var best: MapTrackPoint? = null
    var bestDelta = Long.MAX_VALUE
    for (i in track.indices) {
        val p = track[i]
        val w = p.wallMs ?: continue
        val delta = w - timeMs
        val d = if (delta == Long.MIN_VALUE) Long.MAX_VALUE else abs(delta)
        if (d < bestDelta) { bestDelta = d; best = p }
    }
    return best
}

internal fun boundsOf(track: List<MapTrackPoint>, finds: List<MapFind>, friendTracks: List<GroupMapMember> = emptyList()): GeoBounds? {
    val pts = track.asSequence().map { LatLon(it.lat, it.lon) } + finds.asSequence().map { LatLon(it.lat, it.lon) } +
        friendTracks.asSequence().flatMap { it.track.asSequence() }
    var b: GeoBounds? = null
    for (p in pts) {
        if (!p.isValid) continue
        b = b?.include(p) ?: GeoBounds(p.lat, p.lon, p.lat, p.lon)
    }
    // A single spot (or a tiny walk) still gets a sensible frame.
    return b?.let { if (it.widthMeters < 80 && it.heightMeters < 80) it.expandedBy(60.0) else it }
}

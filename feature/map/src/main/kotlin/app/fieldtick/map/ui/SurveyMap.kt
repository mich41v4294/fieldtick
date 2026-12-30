package app.fieldtick.map.ui

import app.fieldtick.map.R
import androidx.compose.ui.res.stringResource
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.graphics.RectF
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.luminance
import app.fieldtick.map.Attribution
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.fieldtick.map.BaseMap
import app.fieldtick.map.DetectorLastKnown
import app.fieldtick.map.DoseColorScale
import app.fieldtick.map.FieldTickMaps
import app.fieldtick.map.GeoBounds
import app.fieldtick.map.GeoMath
import app.fieldtick.map.HeatCell
import app.fieldtick.map.LatLon
import app.fieldtick.map.MapFind
import app.fieldtick.map.MapLayerSelection
import app.fieldtick.map.MapOrientation
import app.fieldtick.map.MapPosition
import app.fieldtick.map.MapStartFraming
import app.fieldtick.map.MapTrackPoint
import app.fieldtick.map.MapViewport
import app.fieldtick.map.OverlayGeoJson
import app.fieldtick.map.TrackLineBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.withContext
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import kotlin.math.abs

/**
 * The survey map: base map + heat grid + dose-coloured track + finds + position + "where the
 * detector was last heard" + optional guide line to a navigation target, with glove-sized controls
 * and always-visible attribution.
 *
 * All state is hoisted: the caller owns follow / orientation flags and receives callbacks.
 * Designed for ~1 Hz updates with sessions of 30 k+ points: the track is rendered incrementally
 * ([TrackLineBuilder]); heavy GeoJSON is built off the main thread and pushed with `setGeoJson`
 * (layers are created once per style).
 *
 * @param heatCells e.g. from [rememberHeatCells].
 * @param colorScale keep it stable between ticks (e.g. `remember(background, alarmConfig)`, with the
 *   background quantised to the captured value): any change re-colours and re-sends the whole track.
 * @param onLongPress long-press on the map (add a find here). Haptic feedback is played.
 * @param onViewportChange camera idle; use it for "download visible area".
 * @param onTrackClick a tap on the dose-rate track reports the recorded sample closest to the tap
 *   (the full-screen session map); null keeps the track a pure drawing.
 * @param gesturesEnabled false turns the map into a static preview (the session detail's inline
 *   map): pan / zoom / rotate gestures are ignored, the camera still follows API moves.
 */
@Composable
fun SurveyMap(
    baseMap: BaseMap,
    track: List<MapTrackPoint>,
    heatCells: List<HeatCell>,
    finds: List<MapFind>,
    position: MapPosition?,
    modifier: Modifier = Modifier,
    selectedFindId: String? = null,
    detectorLastKnown: DetectorLastKnown? = null,
    navigationTarget: LatLon? = null,
    colorScale: DoseColorScale = DoseColorScale(),
    showTrack: Boolean = true,
    showHeat: Boolean = true,
    followPosition: Boolean = true,
    onFollowPositionChange: (Boolean) -> Unit = {},
    /** Non-null: [position] is a replayed marker; the camera follows it with [PlaybackFollow] (no zoom change, dead zone). */
    playbackInsets: FollowInsets? = null,
    orientation: MapOrientation = MapOrientation.NORTH_UP,
    onOrientationChange: (MapOrientation) -> Unit = {},
    onLongPress: (LatLon) -> Unit = {},
    onFindClick: (String) -> Unit = {},
    onDetectorClick: () -> Unit = {},
    onViewportChange: (MapViewport) -> Unit = {},
    controller: SurveyMapController = rememberSurveyMapController(),
    gloveMode: Boolean = false,
    initialCenter: LatLon? = null,
    initialZoom: Double = 16.0,
    /** Camera bearing the map starts with (a restored camera keeps its rotation). */
    initialBearing: Double = 0.0,
    showControls: Boolean = true,
    /** Off when the host lays out the attribution itself (with [AttributionBar]) around its own overlays. */
    showAttribution: Boolean = true,
    /** Include the optional national LIDAR sources in the loaded style. */
    lidarEnabled: Boolean = false,
    plugins: List<MapOverlayPlugin> = emptyList(),
    onMapClick: (LatLon) -> Unit = {},
    /** A tap on the dose-rate track reports the recorded sample closest to the tap; null = the track is not a tap target. */
    onTrackClick: ((MapTrackPoint) -> Unit)? = null,
    /** False = static preview: the map ignores pan / zoom / rotate gestures (the session detail's inline map). */
    gesturesEnabled: Boolean = true,
    extraAttributions: List<Attribution> = emptyList(),
    nightMode: Boolean = MaterialTheme.colorScheme.surface.luminance() < 0.4f,
    layerSelection: MapLayerSelection = MapLayerSelection(),
) {
    val selection = layerSelection.copy(lidar = layerSelection.lidar || lidarEnabled)
    Box(modifier) {
        if (LocalInspectionMode.current) {
            SchematicMap(
                track, heatCells, finds, position, selectedFindId, detectorLastKnown, colorScale, Modifier.fillMaxSize(),
                plugins = plugins.map { it.schematic() },
                onTrackClick = onTrackClick,
            )
        } else {
            MapLibreSurface(
                baseMap, track, heatCells, finds, position, selectedFindId, detectorLastKnown, navigationTarget, colorScale,
                showTrack, showHeat, followPosition, onFollowPositionChange, orientation, onLongPress, onFindClick,
                onDetectorClick, onViewportChange, controller, initialCenter ?: position?.let { LatLon(it.lat, it.lon) }, initialZoom, initialBearing,
                plugins, onMapClick, nightMode, selection, onTrackClick, gesturesEnabled, playbackInsets,
            )
        }
        val band = attributionBand(gloveMode)
        if (showControls) {
            MapControls(
                controller = controller,
                followPosition = followPosition,
                hasPosition = position != null,
                onFollowPositionChange = onFollowPositionChange,
                orientation = orientation,
                onOrientationChange = onOrientationChange,
                gloveMode = gloveMode,
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = if (showAttribution) band + 8.dp else 16.dp),
            )
        }
        if (showAttribution) {
            AttributionBar(
                baseMap,
                Modifier.align(Alignment.BottomStart).padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                extra = extraAttributions,
                gloveMode = gloveMode,
            )
        }
    }
}

/** Default view when nothing is known yet: the centre of Czechia + Slovakia. */
private val DEFAULT_CENTER = LatLon(49.3, 17.0)
private const val DEFAULT_ZOOM = 6.5

/** Brings the installed set in line with [desired]: plugins that left the list are removed, new ones installed. */
internal fun syncPlugins(
    installed: MutableSet<MapOverlayPlugin>,
    desired: List<MapOverlayPlugin>,
    install: (MapOverlayPlugin) -> Unit,
    remove: (MapOverlayPlugin) -> Unit,
) {
    for (p in installed.filter { it !in desired }) {
        remove(p)
        installed -= p
    }
    for (p in desired) if (p !in installed) {
        install(p)
        installed += p
    }
}

private class MapHolder {
    var map: MapLibreMap? = null
    val overlays = MapOverlays()
    var styleUrl: String? = null
    var installedPlugins: MutableSet<MapOverlayPlugin> = HashSet()
    var style: Style? = null
    var lastOrientation: MapOrientation? = null
    var lastFollow: Boolean? = null

    /** Uptime until which a playback pan of ours is running (not restarted while the marker is still well in view). */
    var panUntilMs: Long = 0
    var reloadTick: Int = 0

    /** Ids of the base style's data layers (before any overlay or night veil), to tell a blank map from a drawn one. */
    var baseLayerIds: Array<String> = emptyArray()
}

@OptIn(ExperimentalCoroutinesApi::class)
private val overlayWorker = Dispatchers.Default.limitedParallelism(1)

@Composable
private fun MapLibreSurface(
    baseMap: BaseMap,
    track: List<MapTrackPoint>,
    heatCells: List<HeatCell>,
    finds: List<MapFind>,
    position: MapPosition?,
    selectedFindId: String?,
    detector: DetectorLastKnown?,
    navigationTarget: LatLon?,
    colorScale: DoseColorScale,
    showTrack: Boolean,
    showHeat: Boolean,
    followPosition: Boolean,
    onFollowPositionChange: (Boolean) -> Unit,
    orientation: MapOrientation,
    onLongPress: (LatLon) -> Unit,
    onFindClick: (String) -> Unit,
    onDetectorClick: () -> Unit,
    onViewportChange: (MapViewport) -> Unit,
    controller: SurveyMapController,
    initialCenter: LatLon?,
    initialZoom: Double,
    initialBearing: Double,
    plugins: List<MapOverlayPlugin>,
    onEmptyClick: (LatLon) -> Unit,
    nightMode: Boolean,
    layerSelection: MapLayerSelection,
    onTrackClick: ((MapTrackPoint) -> Unit)?,
    gesturesEnabled: Boolean,
    playbackInsets: FollowInsets?,
) {
    val context = LocalContext.current
    val density = LocalDensity.current.density
    val haptics = LocalHapticFeedback.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val engineError = remember { runCatching { FieldTickMaps.ensure(context) }.exceptionOrNull() }
    if (engineError != null) {
        // Map engine unavailable (should not happen on supported phones): degrade gracefully.
        SchematicMap(track, heatCells, finds, position, selectedFindId, detector, colorScale, Modifier.fillMaxSize(), note = stringResource(R.string.map_engine_unavailable, engineError.message ?: ""))
        return
    }


    val follow by rememberUpdatedState(followPosition)
    val onFollowChange by rememberUpdatedState(onFollowPositionChange)
    val longPress by rememberUpdatedState(onLongPress)
    val findClick by rememberUpdatedState(onFindClick)
    val detectorClick by rememberUpdatedState(onDetectorClick)
    val viewportChange by rememberUpdatedState(onViewportChange)
    val ctrl by rememberUpdatedState(controller)
    val currentPlugins by rememberUpdatedState(plugins)
    val emptyClick by rememberUpdatedState(onEmptyClick)
    val trackClick by rememberUpdatedState(onTrackClick)
    val trackPoints by rememberUpdatedState(track)

    val mapView = remember(context, lifecycleOwner) {
        val start = initialCenter?.takeIf { it.isValid }
        val options = MapLibreMapOptions.createFromAttributes(context)
            .logoEnabled(false)
            .attributionEnabled(false) // our own, always-visible AttributionBar
            .compassEnabled(false) // our own compass/orientation button
            .tiltGesturesEnabled(false)
            // Dark theme: the empty map (style or tiles not loaded yet) is the dark style's colour, not the light default.
            .apply { if (nightMode) foregroundLoadColor(0xFF15181C.toInt()) }
            .camera(
                CameraPosition.Builder()
                    .target(LatLng((start ?: DEFAULT_CENTER).lat, (start ?: DEFAULT_CENTER).lon))
                    .zoom(if (start != null) initialZoom else DEFAULT_ZOOM)
                    .bearing(if (start != null) initialBearing else 0.0)
                    .build(),
            )
        // A MapView can only be created on the main thread and its native engine opens its cache database there: unavoidable, once per
        // map, so StrictMode must not flag it (same as FieldTickMaps.init; QA pass 1 counted 15 reports at this line).
        val policy = android.os.StrictMode.getThreadPolicy()
        android.os.StrictMode.setThreadPolicy(android.os.StrictMode.ThreadPolicy.Builder(policy).permitDiskReads().permitDiskWrites().build())
        try {
            MapView(context, options).apply { onCreate(null) }
        } finally {
            android.os.StrictMode.setThreadPolicy(policy)
        }
    }
    MapViewLifecycle(mapView, lifecycleOwner.lifecycle, context)
    // Everything below is per-MapView: a new MapView starts with fresh overlays and builders.
    // A camera that starts where the user left it (or on their position) is not a world view to zoom in from.
    val holder = remember(mapView) { MapHolder().also { if (initialCenter?.isValid == true) it.lastFollow = true } }
    var mapReady by remember(mapView) { mutableStateOf<MapLibreMap?>(null) }
    val trackBuilder = remember(mapView) { TrackLineBuilder() }

    // Blank-map detection: the style failed, or the render finished with tiles missing (typically offline).
    var styleFailed by remember(mapView) { mutableStateOf(false) }
    var renderedFully by remember(mapView) { mutableStateOf(true) }
    // Offline the map is blank unless a pack or the cache covers the view: until a frame finished completely since the
    // connection dropped, that counts as a problem (no query needed).
    // Per style: the old style's frame must not count once the base map was switched (an uncached style stays blank).
    var renderedSinceOffline by remember(mapView) { mutableStateOf<String?>(null) }
    var loadedStyleKey by remember(mapView) { mutableStateOf<String?>(null) }
    val styleKey = baseMap.styleUrl(layerSelection) + if (nightMode) "#night" else ""
    val connectivity = remember(context) { org.maplibre.android.net.ConnectivityReceiver.instance(context.applicationContext) }
    var online by remember(connectivity) { mutableStateOf(connectivity.isConnected) }
    DisposableEffect(mapView, connectivity) {
        val failed = MapView.OnDidFailLoadingMapListener { styleFailed = true }
        val styled = MapView.OnDidFinishLoadingStyleListener { styleFailed = false; loadedStyleKey = holder.styleUrl }
        val rendered = MapView.OnDidFinishRenderingMapListener { fully ->
            renderedFully = fully
            if (fully && loadedStyleKey != null && loadedStyleKey == holder.styleUrl) renderedSinceOffline = loadedStyleKey
        }
        val net = org.maplibre.android.net.ConnectivityListener { online = it }
        mapView.addOnDidFailLoadingMapListener(failed)
        mapView.addOnDidFinishLoadingStyleListener(styled)
        mapView.addOnDidFinishRenderingMapListener(rendered)
        connectivity.addListener(net)
        ctrl.connectivity = connectivity
        onDispose {
            mapView.removeOnDidFailLoadingMapListener(failed)
            mapView.removeOnDidFinishLoadingStyleListener(styled)
            mapView.removeOnDidFinishRenderingMapListener(rendered)
            connectivity.removeListener(net)
            // Never leave the process-wide "offline" override behind when the map goes away.
            connectivity.setConnected(null)
            ctrl.forcedOffline = false
            ctrl.deviceOffline = false
            ctrl.loadProblem = false
            ctrl.connectivity = null
        }
    }
    // The device's own connectivity (the engine's receiver reads ConnectivityManager): offline = the banner says so directly.
    LaunchedEffect(online) { ctrl.deviceOffline = !online; if (!online) renderedSinceOffline = null }
    // Recovery check, only while a problem is shown and the device is online: one small centre-region query after the
    // camera / style / connectivity settles, repeated for a bounded window, stopping as soon as base tiles are drawn.
    // queryRenderedFeatures runs on the main thread and waits for the render thread, so it never polls a healthy map and
    // is skipped offline (the style / render events alone decide there): see [BlankMapProbe].
    val problem = BlankMapProbe.problem(styleFailed, renderedFully, BlankMapProbe.offlineUnrendered(online, renderedSinceOffline, styleKey))
    LaunchedEffect(mapReady, problem, online, ctrl.viewport) {
        if (mapReady == null || !problem || !online) return@LaunchedEffect
        var probes = 0
        while (probes < BlankMapProbe.MAX_PROBES) {
            kotlinx.coroutines.delay(if (probes == 0) BlankMapProbe.SETTLE_MS else BlankMapProbe.RECOVERY_POLL_MS)
            probes++
            val map = holder.map
            val ids = holder.baseLayerIds
            val drawn = if (map != null && ids.isNotEmpty() && mapView.width > 0) {
                runCatching {
                    val b = BlankMapProbe.centreBox(mapView.width.toFloat(), mapView.height.toFloat())
                    map.queryRenderedFeatures(RectF(b[0], b[1], b[2], b[3]), *ids).isNotEmpty()
                }.getOrNull()
            } else null
            // Recovery is decided here, not only by the style/render events (which may not fire again once the network is
            // back and the map is idle): style loaded and base tiles drawn = the banner goes away.
            if (drawn != null && baseMapRecovered(styleLoaded = runCatching { map?.style?.isFullyLoaded == true }.getOrDefault(false), tilesDrawn = drawn)) {
                styleFailed = false
                renderedFully = true
                break
            }
        }
    }
    LaunchedEffect(problem) {
        if (problem) {
            kotlinx.coroutines.delay(2500)
            ctrl.loadProblem = true
        } else {
            ctrl.loadProblem = false
        }
    }

    DisposableEffect(mapView) {
        mapView.getMapAsync { map ->
            holder.map = map
            map.setMaxZoomPreference(20.0)
            map.addOnCameraMoveStartedListener { reason ->
                if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE && follow) onFollowChange(false)
            }
            map.addOnCameraMoveListener {
                val cp = map.cameraPosition
                ctrl.bearingDeg = cp.bearing
                ctrl.zoom = cp.zoom
            }
            map.addOnCameraIdleListener {
                ctrl.targetZoom = null
                val cp = map.cameraPosition
                ctrl.bearingDeg = cp.bearing
                ctrl.zoom = cp.zoom
                val vr = map.projection.visibleRegion.latLngBounds
                val target = cp.target ?: return@addOnCameraIdleListener
                val vp = MapViewport(
                    GeoBounds(vr.latitudeSouth, vr.longitudeWest, vr.latitudeNorth, vr.longitudeEast),
                    cp.zoom, LatLon(target.latitude, target.longitude), cp.bearing,
                )
                ctrl.viewport = vp
                viewportChange(vp)
            }
            map.addOnMapClickListener { latLng ->
                val pt = map.projection.toScreenLocation(latLng)
                val r = 24f * density
                val box = RectF(pt.x - r, pt.y - r, pt.x + r, pt.y + r)
                val hits = map.queryRenderedFeatures(box, *MapOverlays.TAPPABLE)
                val find = hits.firstOrNull { it.hasProperty(OverlayGeoJson.P_ID) }
                val at = LatLon(latLng.latitude, latLng.longitude)
                when {
                    find != null -> { findClick(find.getStringProperty(OverlayGeoJson.P_ID)); true }
                    hits.any { it.hasProperty(OverlayGeoJson.P_KIND) } -> { detectorClick(); true }
                    // The dose-rate track is a tap target where the host asked for one: report the
                    // sample closest to the tap. Above the plugins' layers, below finds and detector.
                    trackClick != null && trackPoints.isNotEmpty() &&
                        map.queryRenderedFeatures(box, *MapOverlays.TRACK_LAYERS).isNotEmpty() -> {
                        nearestTrackPoint(trackPoints, at)?.let { trackClick?.invoke(it) }
                        true
                    }
                    // Topmost plugin first: later plugins' layers are installed above earlier ones.
                    currentPlugins.asReversed().any { p -> runCatching { p.onMapClick(map, latLng, density) }.getOrDefault(false) } -> true
                    else -> { emptyClick(at); false }
                }
            }
            map.addOnMapLongClickListener { latLng ->
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                longPress(LatLon(latLng.latitude, latLng.longitude))
                true
            }
            mapReady = map
        }
        onDispose {
            holder.overlays.detach()
            holder.installedPlugins.forEach { it.detach() }
            holder.installedPlugins.clear()
            holder.style = null
            holder.map = null
        }
    }
    // Gesture policy (a static preview map ignores pan / zoom / rotate); re-applied when it changes.
    val gestures by rememberUpdatedState(gesturesEnabled)
    LaunchedEffect(mapReady, gestures) {
        val map = mapReady ?: return@LaunchedEffect
        map.uiSettings.isRotateGesturesEnabled = gestures
        map.uiSettings.isScrollGesturesEnabled = gestures
        map.uiSettings.isZoomGesturesEnabled = gestures
    }
    // Bind whichever controller is current to the map (survives a controller swap).
    DisposableEffect(controller, mapReady) {
        val m = mapReady
        controller.map = m
        onDispose { if (controller.map === m) controller.map = null }
    }

    // Base style (and re-style on change). Overlays are re-installed with their last payloads.
    // The key includes the night flag: switching theme reloads the style, then re-applies the treatment.
    val reloadTick = controller.reloadTick
    LaunchedEffect(mapReady, styleKey, reloadTick) {
        val map = mapReady ?: return@LaunchedEffect
        if (holder.styleUrl == styleKey && holder.reloadTick == reloadTick) return@LaunchedEffect
        holder.styleUrl = styleKey
        holder.reloadTick = reloadTick
        holder.overlays.detach()
        holder.installedPlugins.forEach { it.detach() }
        holder.installedPlugins.clear()
        holder.style = null
        map.setStyle(Style.Builder().fromUri(baseMap.styleUrl(layerSelection))) { style ->
            if (holder.map == null || holder.styleUrl != styleKey) return@setStyle
            holder.baseLayerIds = runCatching {
                // Only layers fed by vector tiles (they name a source layer); GeoJSON overlays are always "there".
                style.layers.filter {
                    when (it) {
                        is org.maplibre.android.style.layers.FillLayer -> it.sourceLayer.isNotEmpty()
                        is org.maplibre.android.style.layers.LineLayer -> it.sourceLayer.isNotEmpty()
                        is org.maplibre.android.style.layers.SymbolLayer -> it.sourceLayer.isNotEmpty()
                        else -> false
                    }
                }.map { it.id }.toTypedArray()
            }.getOrDefault(emptyArray())
            if (nightMode) runCatching { MapNight.apply(style, satellite = baseMap == BaseMap.SATELLITE) }
            holder.overlays.install(style, density)
            holder.style = style
            for (p in currentPlugins) {
                runCatching { p.install(map, style, SurveyMapLayers.BELOW_OWN_CONTENT) }
                holder.installedPlugins += p
            }
        }
    }
    // Plugins added or removed after the style loaded (a removed plugin takes its sources and layers with it).
    LaunchedEffect(mapReady, plugins) {
        val map = mapReady ?: return@LaunchedEffect
        val style = holder.style ?: return@LaunchedEffect
        if (!style.isFullyLoaded) return@LaunchedEffect
        syncPlugins(
            holder.installedPlugins, plugins,
            install = { p -> runCatching { p.install(map, style, SurveyMapLayers.BELOW_OWN_CONTENT) } },
            remove = { p -> runCatching { p.uninstall(style) }; runCatching { p.detach() } },
        )
    }

    LaunchedEffect(holder, showHeat, showTrack) {
        holder.overlays.heatVisible = showHeat
        holder.overlays.trackVisible = showTrack
    }

    // Track: incremental; heavy work confined to one background thread.
    LaunchedEffect(holder, track, colorScale) {
        val (frozen, tail) = withContext(overlayWorker) {
            trackBuilder.update(track, colorScale)
            trackBuilder.frozenGeoJson() to trackBuilder.tailGeoJson()
        }
        // Always hand both over: if a previous run was cancelled after updating the builder, its
        // change is applied here. `set` de-duplicates (unchanged = same String instance, O(1)).
        holder.overlays.set(MapOverlays.Src.TRACK_FROZEN, frozen)
        holder.overlays.set(MapOverlays.Src.TRACK_TAIL, tail)
    }

    LaunchedEffect(holder, heatCells, colorScale) {
        val json = withContext(overlayWorker) { OverlayGeoJson.heatCells(heatCells, colorScale) }
        holder.overlays.set(MapOverlays.Src.HEAT, json)
    }

    LaunchedEffect(holder, finds, selectedFindId, colorScale) {
        holder.overlays.set(MapOverlays.Src.FINDS, OverlayGeoJson.finds(finds, selectedFindId, colorScale))
    }

    LaunchedEffect(holder, position) {
        val (acc, pt) = OverlayGeoJson.position(position)
        holder.overlays.set(MapOverlays.Src.ACCURACY, acc)
        holder.overlays.set(MapOverlays.Src.POSITION, pt)
    }

    LaunchedEffect(holder, detector) { holder.overlays.set(MapOverlays.Src.DETECTOR, OverlayGeoJson.detector(detector)) }

    LaunchedEffect(holder, position, navigationTarget) { holder.overlays.set(MapOverlays.Src.GUIDE, OverlayGeoJson.guide(position, navigationTarget)) }

    // Camera: follow the position, keep heading-up when asked.
    LaunchedEffect(mapReady, position, followPosition, orientation) {
        val map = mapReady ?: return@LaunchedEffect
        if (playbackInsets != null) {
            followPlayback(map, holder, position, followPosition, playbackInsets)
            return@LaunchedEffect
        }
        val cur = map.cameraPosition
        val heading = position?.headingDeg?.toDouble()?.takeIf { it.isFinite() }
        val orientationChanged = holder.lastOrientation != orientation
        holder.lastOrientation = orientation
        val followJustEnabled = followPosition && holder.lastFollow != true
        // Only count follow as "applied" once a fix exists, so the first fix after opening the
        // map (follow is on by default) still zooms in from a world view.
        holder.lastFollow = followPosition && position != null
        val bearing = when (orientation) {
            // North-up: snap to north while following or right after switching; otherwise respect
            // a manual rotation gesture.
            MapOrientation.NORTH_UP -> if (followPosition || orientationChanged) 0.0 else cur.bearing
            MapOrientation.HEADING_UP -> heading ?: cur.bearing
        }
        val target = position?.takeIf { followPosition && LatLon(it.lat, it.lon).isValid }
        val moveTarget = target != null && GeoMath.distanceMeters(cur.target?.latitude ?: 0.0, cur.target?.longitude ?: 0.0, target.lat, target.lon) > 0.3
        val rotate = abs(GeoMath.relativeDeg(bearing, cur.bearing)) > 2.0
        if (!moveTarget && !rotate) return@LaunchedEffect
        // Keep the zoom the user chose (including a button zoom still animating); only when
        // follow is switched on from far out do we jump in to a walking-scale zoom.
        // The jump is remembered as the pending zoom: position (and compass heading) updates arrive faster than the
        // 600 ms glide, and each would otherwise restart it from the half-way zoom and strand the camera far out.
        val zoom = when {
            followJustEnabled && target != null && cur.zoom < 14.0 -> MapStartFraming.FIX_ZOOM.also { controller.targetZoom = it }
            else -> controller.targetZoom ?: cur.zoom
        }
        // Keep the tilt of the 3D view: a fresh builder would flatten the map on every follow update.
        val b = CameraPosition.Builder().bearing(bearing).zoom(zoom).tilt(cur.tilt)
        if (target != null) b.target(LatLng(target.lat, target.lon)) else cur.target?.let { b.target(it) }
        map.animateCameraOrJump(CameraUpdateFactory.newCameraPosition(b.build()), 600)
    }

    // A freshly created MapView must be (re)attached: key the AndroidView on it.
    key(mapView) {
        AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize())
    }
}

/**
 * Camera of a replayed walk: keeps zoom, bearing and tilt, and moves only by what [PlaybackFollow] decides (a dead zone
 * instead of an eased animation per position update). The padding is constant, so the marker is never hidden behind the
 * transport bar.
 */
private fun followPlayback(map: MapLibreMap, holder: MapHolder, position: MapPosition?, follow: Boolean, insets: FollowInsets) {
    val target = position?.takeIf { LatLon(it.lat, it.lon).isValid }
    val recenter = follow && target != null && holder.lastFollow != true
    holder.lastFollow = follow && target != null
    if (target == null) return
    val w = map.width.toInt()
    val h = map.height.toInt()
    val proj = map.projection
    val at = proj.toScreenLocation(LatLng(target.lat, target.lon))
    val now = android.os.SystemClock.uptimeMillis()
    val action = PlaybackFollow.decide(
        followEnabled = follow, pointX = at.x, pointY = at.y, viewWidth = w, viewHeight = h, insets = insets,
        recenter = recenter, panInFlight = now < holder.panUntilMs,
    )
    if (action == FollowAction.Hold) return
    // The camera centre that puts the marker in the middle of the free area (screen offsets follow the bearing).
    val (tx, ty) = PlaybackFollow.targetScreen(w, h, insets)
    val centre = proj.fromScreenLocation(android.graphics.PointF(w / 2f + (at.x - tx), h / 2f + (at.y - ty))) ?: return
    val update = CameraUpdateFactory.newLatLng(centre) // zoom, bearing and tilt are kept by construction
    when (action) {
        is FollowAction.Pan -> {
            holder.panUntilMs = now + action.durationMs
            map.animateCameraOrJump(update, action.durationMs)
        }
        FollowAction.Jump -> { holder.panUntilMs = 0; map.moveCamera(update) }
        FollowAction.Hold -> Unit
    }
}

/** Forwards lifecycle events to the MapView exactly once each; destroys it on dispose. */
@Composable
internal fun MapViewLifecycle(mapView: MapView, lifecycle: Lifecycle, context: Context) {
    DisposableEffect(mapView, lifecycle) {
        var started = false
        var resumed = false
        var destroyed = false
        val observer = LifecycleEventObserver { _, event ->
            if (destroyed) return@LifecycleEventObserver
            when (event) {
                Lifecycle.Event.ON_START -> if (!started) { mapView.onStart(); started = true }
                Lifecycle.Event.ON_RESUME -> if (!resumed) { mapView.onResume(); resumed = true }
                Lifecycle.Event.ON_PAUSE -> if (resumed) { mapView.onPause(); resumed = false }
                Lifecycle.Event.ON_STOP -> if (started) { mapView.onStop(); started = false }
                else -> Unit
            }
        }
        val memory = object : ComponentCallbacks2 {
            override fun onTrimMemory(level: Int) {
                @Suppress("DEPRECATION")
                if (!destroyed && level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) mapView.onLowMemory()
            }

            override fun onConfigurationChanged(newConfig: Configuration) = Unit

            @Deprecated("Deprecated in Java")
            override fun onLowMemory() {
                if (!destroyed) mapView.onLowMemory()
            }
        }
        lifecycle.addObserver(observer) // replays ON_START/ON_RESUME up to the current state
        context.registerComponentCallbacks(memory)
        onDispose {
            lifecycle.removeObserver(observer)
            context.unregisterComponentCallbacks(memory)
            if (resumed) mapView.onPause()
            if (started) mapView.onStop()
            destroyed = true
            mapView.onDestroy()
        }
    }
}

/** The recorded sample closest to [at] (great-circle distance); null for an empty track. */
internal fun nearestTrackPoint(track: List<MapTrackPoint>, at: LatLon): MapTrackPoint? =
    track.minByOrNull { GeoMath.distanceMeters(it.lat, it.lon, at.lat, at.lon) }

/** The base map is healthy again: its style finished loading and at least one base-layer feature is drawn in the view. */
internal fun baseMapRecovered(styleLoaded: Boolean, tilesDrawn: Boolean): Boolean = styleLoaded && tilesDrawn

/**
 * Schedule and shape of the blank-map probe. Each probe is a synchronous `queryRenderedFeatures` on the main thread that
 * waits for the render thread, so it only runs while a problem is shown and the device is online: the first [SETTLE_MS]
 * after the camera / style / connectivity settles, then every [RECOVERY_POLL_MS], at most [MAX_PROBES] times, and never
 * on the whole view. A new camera / style / connectivity event starts a new window.
 */
internal object BlankMapProbe {
    const val SETTLE_MS = 1_500L
    const val RECOVERY_POLL_MS = 3_000L
    const val MAX_PROBES = 4

    /** The base map is not drawn: its style failed, the last frame was missing tiles, or offline with no complete frame yet. */
    fun problem(styleFailed: Boolean, renderedFully: Boolean, offlineUnrendered: Boolean = false): Boolean =
        styleFailed || !renderedFully || offlineUnrendered

    /** Offline, the base map is only drawn once a frame finished completely for the style on screen (not an earlier style). */
    fun offlineUnrendered(online: Boolean, renderedStyleKey: String?, currentStyleKey: String): Boolean =
        !online && renderedStyleKey != currentStyleKey

    /** The query box `[left, top, right, bottom]` for a view of [width] x [height] px: its middle ninth. */
    fun centreBox(width: Float, height: Float): FloatArray =
        floatArrayOf(width / 3f, height / 3f, width * 2f / 3f, height * 2f / 3f)
}

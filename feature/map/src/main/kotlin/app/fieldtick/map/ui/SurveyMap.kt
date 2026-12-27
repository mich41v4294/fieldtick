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
                plugins, onMapClick, nightMode, selection, onTrackClick, gesturesEnabled,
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

private class MapHolder {
    var map: MapLibreMap? = null
    val overlays = MapOverlays()
    var styleUrl: String? = null
    var installedPlugins: MutableSet<MapOverlayPlugin> = HashSet()
    var style: Style? = null
    var lastOrientation: MapOrientation? = null
    var lastFollow: Boolean? = null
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
        MapView(context, options).apply { onCreate(null) }
    }
    MapViewLifecycle(mapView, lifecycleOwner.lifecycle, context)
    // Everything below is per-MapView: a new MapView starts with fresh overlays and builders.
    // A camera that starts where the user left it (or on their position) is not a world view to zoom in from.
    val holder = remember(mapView) { MapHolder().also { if (initialCenter?.isValid == true) it.lastFollow = true } }
    var mapReady by remember(mapView) { mutableStateOf<MapLibreMap?>(null) }
    val trackBuilder = remember(mapView) { TrackLineBuilder() }

    // Blank-map detection: the style failed, or the device is offline and the last frame was missing tiles.
    var styleFailed by remember(mapView) { mutableStateOf(false) }
    var renderedFully by remember(mapView) { mutableStateOf(true) }
    var tilesBlank by remember(mapView) { mutableStateOf(false) }
    val connectivity = remember(context) { org.maplibre.android.net.ConnectivityReceiver.instance(context.applicationContext) }
    var online by remember(connectivity) { mutableStateOf(connectivity.isConnected) }
    DisposableEffect(mapView, connectivity) {
        val failed = MapView.OnDidFailLoadingMapListener { styleFailed = true }
        val styled = MapView.OnDidFinishLoadingStyleListener { styleFailed = false }
        val rendered = MapView.OnDidFinishRenderingMapListener { fully -> renderedFully = fully }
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
            ctrl.loadProblem = false
            ctrl.connectivity = null
        }
    }
    // Blank check: none of the base style's vector layers is drawn anywhere in the view = no tile data (offline, uncached area).
    LaunchedEffect(mapReady) {
        while (mapReady != null) {
            kotlinx.coroutines.delay(1500)
            val map = holder.map
            val ids = holder.baseLayerIds
            val drawn = if (map != null && ids.isNotEmpty() && mapView.width > 0) {
                runCatching { map.queryRenderedFeatures(RectF(0f, 0f, mapView.width.toFloat(), mapView.height.toFloat()), *ids).isNotEmpty() }.getOrNull()
            } else null
            tilesBlank = drawn == false
            // Recovery is decided here too, not only by the style/render events (which may not fire again once the
            // network is back and the map is idle): style loaded and base tiles drawn = the banner goes away.
            if (drawn != null && baseMapRecovered(styleLoaded = runCatching { map?.style?.isFullyLoaded == true }.getOrDefault(false), tilesDrawn = drawn)) {
                styleFailed = false
                renderedFully = true
            }
        }
    }
    LaunchedEffect(styleFailed, renderedFully, tilesBlank) {
        if (styleFailed || !renderedFully || tilesBlank) {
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
    val styleKey = baseMap.styleUrl(layerSelection) + if (nightMode) "#night" else ""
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
    // Plugins added after the style loaded (the list is expected to be stable; hide content instead of removing).
    LaunchedEffect(mapReady, plugins) {
        val map = mapReady ?: return@LaunchedEffect
        val style = holder.style ?: return@LaunchedEffect
        for (p in plugins) if (p !in holder.installedPlugins && style.isFullyLoaded) {
            runCatching { p.install(map, style, SurveyMapLayers.BELOW_OWN_CONTENT) }
            holder.installedPlugins += p
        }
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

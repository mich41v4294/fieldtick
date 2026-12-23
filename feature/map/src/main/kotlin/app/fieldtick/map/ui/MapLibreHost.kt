package app.fieldtick.map.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.fieldtick.map.BaseMap
import app.fieldtick.map.FieldTickMaps
import app.fieldtick.map.GeoBounds
import app.fieldtick.map.LatLon
import app.fieldtick.map.MapViewport
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style

/**
 * A bare MapLibre map with one of the app's [BaseMap] styles, for screens that draw their own
 * layers (e.g. the Žhavá místa viewer). Shares the engine setup, lifecycle handling, camera
 * controller and attribution with [SurveyMap], but adds no overlays of its own.
 *
 * [onStyleLoaded] runs on the main thread after **every** style load (first load and each base-map
 * switch): sources/layers must be (re-)added there, since a new style starts empty.
 * [onMapClick] gets the map so it can `queryRenderedFeatures`; return true when consumed.
 *
 * The attribution of the base map is drawn by the caller (use [AttributionBar]) so it can be
 * combined with the overlay's own credits.
 */
@Composable
fun MapLibreHost(
    baseMap: BaseMap,
    modifier: Modifier = Modifier,
    controller: SurveyMapController = rememberSurveyMapController(),
    initialCenter: LatLon = LatLon(49.3, 17.0),
    initialZoom: Double = 6.5,
    onStyleLoaded: (MapLibreMap, Style) -> Unit = { _, _ -> },
    onViewportChange: (MapViewport) -> Unit = {},
    onMapClick: (MapLibreMap, LatLng) -> Boolean = { _, _ -> false },
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val engineError = remember { runCatching { FieldTickMaps.ensure(context) }.exceptionOrNull() }
    if (engineError != null) {
        Box(modifier, contentAlignment = Alignment.Center) {
            Text(
                "Map engine unavailable: ${engineError.message}",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(24.dp),
            )
        }
        return
    }
    val styleLoaded by rememberUpdatedState(onStyleLoaded)
    val viewportChange by rememberUpdatedState(onViewportChange)
    val click by rememberUpdatedState(onMapClick)
    val ctrl by rememberUpdatedState(controller)

    val mapView = remember(context, lifecycleOwner) {
        val start = initialCenter.takeIf { it.isValid } ?: LatLon(49.3, 17.0)
        val options = MapLibreMapOptions.createFromAttributes(context)
            .logoEnabled(false)
            .attributionEnabled(false)
            .compassEnabled(false)
            .tiltGesturesEnabled(false)
            .camera(CameraPosition.Builder().target(LatLng(start.lat, start.lon)).zoom(initialZoom).build())
        MapView(context, options).apply { onCreate(null) }
    }
    MapViewLifecycle(mapView, lifecycleOwner.lifecycle, context)
    var mapReady by remember(mapView) { mutableStateOf<MapLibreMap?>(null) }
    var loadedStyleUrl by remember(mapView) { mutableStateOf<String?>(null) }

    DisposableEffect(mapView) {
        var alive = true
        mapView.getMapAsync { map ->
            if (!alive) return@getMapAsync
            map.uiSettings.isRotateGesturesEnabled = true
            map.setMaxZoomPreference(20.0)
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
            map.addOnMapClickListener { latLng -> click(map, latLng) }
            mapReady = map
        }
        onDispose { alive = false }
    }
    DisposableEffect(controller, mapReady) {
        val m = mapReady
        controller.map = m
        onDispose { if (controller.map === m) controller.map = null }
    }
    LaunchedEffect(mapReady, baseMap) {
        val map = mapReady ?: return@LaunchedEffect
        if (loadedStyleUrl == baseMap.styleUrl) return@LaunchedEffect
        loadedStyleUrl = baseMap.styleUrl
        val url = baseMap.styleUrl
        map.setStyle(Style.Builder().fromUri(url)) { style ->
            if (loadedStyleUrl != url || !style.isFullyLoaded) return@setStyle
            styleLoaded(map, style)
        }
    }
    key(mapView) {
        AndroidView(factory = { mapView }, modifier = modifier.then(Modifier.fillMaxSize()))
    }
}

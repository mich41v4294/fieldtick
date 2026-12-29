package app.fieldtick.map.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import app.fieldtick.map.GeoBounds
import app.fieldtick.map.LatLon
import app.fieldtick.map.MapViewport
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap

/**
 * Imperative handle for [SurveyMap] (zoom, fly-to, fit) plus observable camera state.
 * Commands issued before the map is ready are ignored (returns false).
 */
@Stable
class SurveyMapController {
    /** Snapshot state, so effects keyed on [isReady] re-run when the map arrives. */
    internal var map: MapLibreMap? by mutableStateOf(null)

    /** Last idle viewport (null until the map has settled once). */
    var viewport: MapViewport? by mutableStateOf(null)
        internal set

    /** Live camera bearing, degrees (updates during gestures; drives the compass button). */
    var bearingDeg: Double by mutableDoubleStateOf(0.0)
        internal set

    /** Live camera zoom. */
    var zoom: Double by mutableDoubleStateOf(0.0)
        internal set

    val isReady: Boolean get() = map != null

    /** The base map could not be drawn (style failed to load, or offline with tiles missing) for a few seconds. */
    var loadProblem: Boolean by mutableStateOf(false)
        internal set

    /** [useOfflineData] is in effect: the engine serves only downloaded packs and its cache. */
    var forcedOffline: Boolean by mutableStateOf(false)
        internal set

    /** The device has no network connection (ConnectivityManager, through the engine's receiver): the banner says so at once. */
    var deviceOffline: Boolean by mutableStateOf(false)
        internal set

    /** Bumped by [retryLoad] / [useOfflineData]; the surface reloads the style when it changes. */
    internal var reloadTick: Int by mutableIntStateOf(0)

    internal var connectivity: org.maplibre.android.net.ConnectivityReceiver? = null

    /** Back to automatic connectivity and load the base map again. */
    fun retryLoad() {
        connectivity?.setConnected(null)
        forcedOffline = false
        reloadTick++
    }

    /** Stop asking the network: draw the map from downloaded offline packs and the cache only. */
    fun useOfflineData() {
        connectivity?.setConnected(false)
        forcedOffline = true
        reloadTick++
    }

    /**
     * Zoom the buttons asked for and the camera has not reached yet. The follow-me updates use it
     * so a 1 Hz recentre neither undoes nor truncates a button zoom. Cleared on camera idle.
     */
    internal var targetZoom: Double? = null

    fun zoomIn(): Boolean = zoomBy(1.0)

    fun zoomOut(): Boolean = zoomBy(-1.0)

    private fun zoomBy(delta: Double): Boolean {
        val m = map ?: return false
        val z = ((targetZoom ?: m.cameraPosition.zoom) + delta).coerceIn(m.minZoomLevel, m.maxZoomLevel)
        targetZoom = z
        m.animateCameraOrJump(CameraUpdateFactory.zoomTo(z), ZOOM_MS)
        return true
    }

    fun flyTo(target: LatLon, zoom: Double? = null, bearingDeg: Double? = null): Boolean {
        val m = map ?: return false
        if (!target.isValid) return false
        val cur = m.cameraPosition
        val pos = CameraPosition.Builder()
            .target(LatLng(target.lat, target.lon))
            .zoom(zoom ?: cur.zoom)
            .bearing(bearingDeg ?: cur.bearing)
            .tilt(cur.tilt) // the 3D view keeps its tilt when the map flies somewhere
            .build()
        m.animateCameraOrJump(CameraUpdateFactory.newCameraPosition(pos), FLY_MS)
        return true
    }

    fun fitBounds(bounds: GeoBounds, paddingPx: Int = 96): Boolean =
        fitBounds(bounds, paddingPx, paddingPx, paddingPx, paddingPx)

    /** Fits [bounds] inside the map minus per-edge padding, for overlays (attribution, bars) that cover an edge. */
    fun fitBounds(bounds: GeoBounds, leftPx: Int, topPx: Int, rightPx: Int, bottomPx: Int): Boolean {
        val m = map ?: return false
        if (!bounds.isValid) return false
        // Not laid out yet: framing a zero-size map gives a meaningless camera; the caller retries.
        val w = m.width.toInt()
        val h = m.height.toInt()
        if (w <= 0 || h <= 0) return false
        val pad = FitPadding.clampTo(FitPadding(leftPx, topPx, rightPx, bottomPx), w, h)
        val b = if (bounds.north - bounds.south < 1e-5 || bounds.east - bounds.west < 1e-5) bounds.expandedBy(50.0) else bounds
        m.animateCameraOrJump(
            CameraUpdateFactory.newLatLngBounds(LatLngBounds.from(b.north, b.east, b.south, b.west), pad.left, pad.top, pad.right, pad.bottom),
            FLY_MS,
        )
        return true
    }

    /**
     * Pans (keeping zoom and bearing) so [target] sits in the middle of the part of the map that is
     * not covered by UI: [topFraction] / [bottomFraction] of the view height are covered at the top /
     * bottom (search bar, bottom sheet). No-op when it is already comfortably visible there.
     */
    fun reveal(target: LatLon, topFraction: Float, bottomFraction: Float): Boolean {
        val m = map ?: return false
        if (!target.isValid) return false
        val proj = m.projection
        val vr = proj.visibleRegion
        val nearLeft = vr.nearLeft ?: return false
        val farLeft = vr.farLeft ?: return false
        val nearRight = vr.nearRight ?: return false
        val h = proj.toScreenLocation(nearLeft).y - proj.toScreenLocation(farLeft).y
        val w = proj.toScreenLocation(nearRight).x - proj.toScreenLocation(nearLeft).x
        if (h <= 0f || w <= 0f) return false
        val top = h * topFraction.coerceIn(0f, 0.9f)
        val bottom = h * (1f - bottomFraction.coerceIn(0f, 0.9f))
        if (bottom - top < 40f) return false
        val p = proj.toScreenLocation(LatLng(target.lat, target.lon))
        val margin = (bottom - top) * 0.15f
        if (p.y in (top + margin)..(bottom - margin) && p.x in (w * 0.1f)..(w * 0.9f)) return true
        val desiredY = (top + bottom) / 2f
        // Moving the camera centre by (p - desired) moves the target onto the desired spot.
        val newCenter = proj.fromScreenLocation(android.graphics.PointF(w / 2f + (p.x - w / 2f), h / 2f + (p.y - desiredY)))
        m.animateCameraOrJump(CameraUpdateFactory.newLatLng(newCenter), FLY_MS)
        return true
    }

    fun resetNorth(): Boolean = map?.let { it.animateCameraOrJump(CameraUpdateFactory.bearingTo(0.0), ZOOM_MS); true } ?: false

    private companion object {
        const val ZOOM_MS = 250
        const val FLY_MS = 700
    }
}

@Composable
fun rememberSurveyMapController(): SurveyMapController = remember { SurveyMapController() }

/**
 * Camera moves are animated, except when the system has animations switched off ("Remove animations",
 * animator duration scale 0): MapLibre runs its own animator and would otherwise keep gliding regardless.
 */
internal fun MapLibreMap.animateCameraOrJump(update: org.maplibre.android.camera.CameraUpdate, durationMs: Int) {
    if (android.animation.ValueAnimator.areAnimatorsEnabled()) animateCamera(update, durationMs) else moveCamera(update)
}

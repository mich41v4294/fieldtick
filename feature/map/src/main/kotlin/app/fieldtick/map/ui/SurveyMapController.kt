package app.fieldtick.map.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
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
    internal var map: MapLibreMap? = null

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
        m.animateCamera(CameraUpdateFactory.zoomTo(z), ZOOM_MS)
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
            .tilt(0.0)
            .build()
        m.animateCamera(CameraUpdateFactory.newCameraPosition(pos), FLY_MS)
        return true
    }

    fun fitBounds(bounds: GeoBounds, paddingPx: Int = 96): Boolean {
        val m = map ?: return false
        if (!bounds.isValid) return false
        val b = if (bounds.north - bounds.south < 1e-5 || bounds.east - bounds.west < 1e-5) bounds.expandedBy(50.0) else bounds
        m.animateCamera(
            CameraUpdateFactory.newLatLngBounds(LatLngBounds.from(b.north, b.east, b.south, b.west), paddingPx),
            FLY_MS,
        )
        return true
    }

    fun resetNorth(): Boolean = map?.let { it.animateCamera(CameraUpdateFactory.bearingTo(0.0), ZOOM_MS); true } ?: false

    private companion object {
        const val ZOOM_MS = 250
        const val FLY_MS = 700
    }
}

@Composable
fun rememberSurveyMapController(): SurveyMapController = remember { SurveyMapController() }

package app.fieldtick.map.ui.terrain3d

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.fieldtick.map.StyleComposer
import app.fieldtick.map.terrain3d.DeviceFacts
import app.fieldtick.map.terrain3d.FrameTimeMonitor
import app.fieldtick.map.terrain3d.Terrain3d
import app.fieldtick.map.terrain3d.Terrain3dAvailability
import app.fieldtick.map.terrain3d.Terrain3dGate
import app.fieldtick.map.terrain3d.Terrain3dLayerSpec
import app.fieldtick.map.terrain3d.hillshadeAnchor
import app.fieldtick.map.ui.MapOverlayPlugin
import app.fieldtick.map.ui.animateCameraOrJump
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.constants.MapLibreConstants
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.HillshadeLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.RasterDemSource
import org.maplibre.android.style.sources.TileSet

/**
 * State and commands of the tilted 3D view. The host feeds it the user's switch and relief strength ([update]); the
 * controller decides whether the view may be on ([Terrain3dGate]), applies it to the map through [plugin], and exposes the live
 * pitch for the Tilt / Reset buttons and the horizon haze.
 *
 * "Active" means requested and allowed. When it turns off the camera goes back to flat.
 */
@Stable
class Terrain3dController {
    var requested: Boolean by mutableStateOf(false)
        private set
    var exaggeration: Float by mutableFloatStateOf(Terrain3d.DEFAULT_EXAGGERATION)
        private set
    var facts: DeviceFacts by mutableStateOf(DeviceFacts(lowRamDevice = false, powerSave = false, memoryClassMb = 0))
        internal set

    /** Set by the frame-time safeguard; cleared when the user switches the view on again. */
    var tooSlow: Boolean by mutableStateOf(false)
        private set

    /** Live camera pitch in degrees (0 = flat). */
    var pitchDeg: Double by mutableDoubleStateOf(0.0)
        internal set

    val availability: Terrain3dAvailability get() = Terrain3dGate.decide(facts, tooSlow)
    val active: Boolean get() = requested && availability is Terrain3dAvailability.Available
    val tilted: Boolean get() = active && Terrain3d.isTilted(pitchDeg)

    internal val plugin = Terrain3dPlugin(this)

    /** The plugin to put in the map's plugin list (after the other raster plugins, before the user's own content). */
    val mapPlugin: MapOverlayPlugin get() = plugin

    fun update(requested: Boolean, exaggeration: Float) {
        if (requested && !this.requested) tooSlow = false // switching it on again is the retry
        this.requested = requested
        this.exaggeration = Terrain3d.clampExaggeration(exaggeration)
        plugin.apply()
    }

    /** Flat -> 45 -> 60 -> flat. */
    fun tiltStep(): Boolean {
        if (!active) return false
        val m = plugin.map ?: return false
        m.animateCameraOrJump(CameraUpdateFactory.tiltTo(Terrain3d.nextTilt(m.cameraPosition.tilt)), TILT_MS)
        return true
    }

    /** Back to the flat map, keeping the bearing. */
    fun resetTo2D(): Boolean {
        val m = plugin.map ?: return false
        m.animateCameraOrJump(CameraUpdateFactory.tiltTo(0.0), TILT_MS)
        return true
    }

    internal fun markTooSlow() {
        if (tooSlow) return
        tooSlow = true
        plugin.apply()
    }

    private companion object {
        const val TILT_MS = 300
    }
}

/**
 * The map side of [Terrain3dController]: tilt gestures and pitch limit, the DEM hillshade at the chosen strength, the pitch
 * read-back, and the frame-time sampling. Re-applied on every style load, so a base-map switch keeps the view.
 */
internal class Terrain3dPlugin(private val controller: Terrain3dController) : MapOverlayPlugin {
    var map: MapLibreMap? = null
        private set
    private var style: Style? = null
    private var below: String = ""
    private val monitor = FrameTimeMonitor()

    private val onMove = MapLibreMap.OnCameraMoveListener {
        val m = map ?: return@OnCameraMoveListener
        val pitch = m.cameraPosition.tilt
        controller.pitchDeg = pitch
        // Camera updates arrive once per rendered frame while the user or an animation moves the view.
        if (controller.active && Terrain3d.isTilted(pitch) && monitor.onFrame(System.nanoTime())) controller.markTooSlow()
    }

    override fun install(map: MapLibreMap, style: Style, belowLayerId: String) {
        this.map = map
        this.style = style
        this.below = belowLayerId
        monitor.reset()
        map.addOnCameraMoveListener(onMove)
        controller.pitchDeg = map.cameraPosition.tilt
        apply()
    }

    override fun detach() {
        map?.removeOnCameraMoveListener(onMove)
        map = null
        style = null
    }

    fun apply() {
        val map = map ?: return
        val style = style?.takeIf { it.isFullyLoaded } ?: return
        val on = controller.active
        map.uiSettings.isTiltGesturesEnabled = on
        // MapLibre rejects (logs and ignores) any max pitch above its own limit, so never ask for more.
        map.setMaxPitchPreference(if (on) minOf(Terrain3d.MAX_PITCH, MapLibreConstants.MAXIMUM_PITCH.toDouble()) else DEFAULT_MAX_PITCH)
        if (!on) {
            monitor.reset()
            if (Terrain3d.isTilted(map.cameraPosition.tilt)) map.animateCameraOrJump(CameraUpdateFactory.tiltTo(0.0), 300)
        }
        applyRelief(style, on)
    }

    private fun applyRelief(style: Style, on: Boolean) {
        val spec = Terrain3dLayerSpec.forExaggeration(controller.exaggeration)
        // The Topo style ships its own hillshade layer: drive that one instead of stacking a second shading.
        val own = style.getLayer(StyleComposer.HILLSHADE_LAYER_ID) as? HillshadeLayer
        if (own != null) {
            own.setProperties(PropertyFactory.hillshadeExaggeration(if (on) spec.strength else FLAT_STRENGTH))
            return
        }
        var layer = style.getLayer(spec.layerId) as? HillshadeLayer
        if (!on) {
            layer?.setProperties(PropertyFactory.visibility(Property.NONE))
            return
        }
        if (layer == null) {
            if (style.getSource(spec.sourceId) == null) {
                val tiles = TileSet("2.1.0", spec.tilesTemplate).apply { setMaxZoom(spec.maxZoom.toFloat()) }
                style.addSource(RasterDemSource(spec.sourceId, tiles, 256))
            }
            layer = HillshadeLayer(spec.layerId, spec.sourceId).withProperties(
                PropertyFactory.hillshadeShadowColor(arrayOf("#4a4030")),
                PropertyFactory.hillshadeHighlightColor(arrayOf("#ffffff")),
                PropertyFactory.hillshadeAccentColor("#5a5040"),
            )
            val anchor = hillshadeAnchor(style.layers.map { it.id }, style.layers.map { it.javaClass.simpleName.removeSuffix("Layer").lowercase() })
                ?: below.takeIf { style.getLayer(it) != null }
            if (anchor != null) style.addLayerBelow(layer, anchor) else style.addLayer(layer)
        }
        layer.setProperties(PropertyFactory.visibility(Property.VISIBLE), PropertyFactory.hillshadeExaggeration(spec.strength))
    }

    private companion object {
        const val DEFAULT_MAX_PITCH = 60.0
        const val FLAT_STRENGTH = 0.4f
    }
}

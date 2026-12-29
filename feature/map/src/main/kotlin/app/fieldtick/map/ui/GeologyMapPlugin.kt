package app.fieldtick.map.ui

import app.fieldtick.map.MapProxy
import app.fieldtick.map.StyleComposer
import app.fieldtick.map.geology.GeologyTiles
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.RasterLayer
import org.maplibre.android.style.sources.RasterSource
import org.maplibre.android.style.sources.TileSet

/**
 * The geology overlay (Macrostrat bedrock map) and its tap-to-identify. The layer goes below the terrain hillshade and the
 * LiDAR layers when the style has them (so relief still shades the colours) and in any case below FieldTick's own content.
 * Add it **before** the other plugins: later plugins get taps first, so finds, imported points and coverage drawing win.
 * Tiles are requested only while this plugin is installed (the layer is on); [onTap] reports every tap nothing else consumed.
 */
class GeologyMapPlugin : MapOverlayPlugin {
    private var style: Style? = null

    /** 0.2..1; applied live while the slider is dragged. */
    var opacity: Float = DEFAULT_OPACITY
        set(value) {
            val next = value.coerceIn(MIN_OPACITY, 1f)
            if (next == field) return
            field = next
            style?.takeIf { it.isFullyLoaded }?.getLayer(LAYER_ID)?.setProperties(PropertyFactory.rasterOpacity(next))
        }

    /** A tap on the map: position and the camera zoom. The host decides whether to identify (not while a card or sheet is open). */
    var onTap: (lat: Double, lon: Double, zoom: Double) -> Unit = { _, _, _ -> }

    override fun install(map: MapLibreMap, style: Style, belowLayerId: String) {
        this.style = style
        if (!style.isFullyLoaded) return
        if (style.getSource(SOURCE_ID) == null) {
            val tiles = TileSet("2.1.0", "${MapProxy.BASE_URL}/geology/macrostrat/{z}/{x}/{y}.png").apply {
                attribution = "<a href=\"https://macrostrat.org\">Macrostrat</a> (CC BY 4.0)"
                setMinZoom(GeologyTiles.MIN_ZOOM.toFloat())
                setMaxZoom(GeologyTiles.MAX_ZOOM.toFloat())
            }
            style.addSource(RasterSource(SOURCE_ID, tiles, 256))
        }
        if (style.getLayer(LAYER_ID) == null) {
            val layer = RasterLayer(LAYER_ID, SOURCE_ID).withProperties(PropertyFactory.rasterOpacity(opacity))
            val relief = style.layers.map { it.id }.firstOrNull { it == StyleComposer.HILLSHADE_LAYER_ID || it == "${StyleComposer.DEM_SOURCE_ID}-layer" || it.startsWith("fieldtick-lidar") }
            val anchor = relief ?: belowLayerId.takeIf { style.getLayer(it) != null }
            if (anchor != null) style.addLayerBelow(layer, anchor) else style.addLayer(layer)
        }
    }

    override fun uninstall(style: Style) {
        if (!style.isFullyLoaded) return
        if (style.getLayer(LAYER_ID) != null) style.removeLayer(LAYER_ID)
        if (style.getSource(SOURCE_ID) != null) style.removeSource(SOURCE_ID)
    }

    override fun detach() {
        style = null
    }

    /** Never consumes the tap: the host's empty-map handling (closing callouts) still runs. */
    override fun onMapClick(map: MapLibreMap, latLng: LatLng, density: Float): Boolean {
        onTap(latLng.latitude, latLng.longitude, map.cameraPosition.zoom)
        return false
    }

    companion object {
        const val SOURCE_ID = "fieldtick-geology"
        const val LAYER_ID = "fieldtick-geology-layer"
        const val DEFAULT_OPACITY = 0.6f
        const val MIN_OPACITY = 0.2f
    }
}

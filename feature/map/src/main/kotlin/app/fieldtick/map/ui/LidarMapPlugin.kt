package app.fieldtick.map.ui

import app.fieldtick.map.LidarLayerController
import app.fieldtick.map.LidarProvider
import app.fieldtick.map.LidarSources
import app.fieldtick.map.MapProxy
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.RasterLayer
import org.maplibre.android.style.sources.RasterSource
import org.maplibre.android.style.sources.TileSet

/**
 * Installs the optional national LIDAR raster layers below FieldTick's own track and markers.
 * The style variant normally supplies the sources; the fallbacks here also make the plugin safe
 * to use with a plain base style. No network data is fabricated when a provider is unavailable.
 */
class LidarMapPlugin(private val controller: LidarLayerController) : MapOverlayPlugin {
    private var style: Style? = null

    /**
     * Layer opacity, 0.2..1. Set live while the layers sheet's slider is dragged: it is written to the layers the style already
     * holds (the composed style supplies them with the default), not only to layers added here.
     */
    var opacity: Float = DEFAULT_OPACITY
        set(value) {
            val next = value.coerceIn(MIN_OPACITY, 1f)
            if (next == field) return
            field = next
            applyOpacity()
        }

    override fun install(map: MapLibreMap, style: Style, belowLayerId: String) {
        this.style = style
        MapProxy.lidarController = controller
        if (!style.isFullyLoaded) return
        installMissingLayers(style, belowLayerId)
        applyOpacity()
        applyVisibility()
        controller.onStyleReady()
    }

    override fun detach() {
        style = null
        if (MapProxy.lidarController === controller) MapProxy.lidarController = null
    }

    private fun installMissingLayers(style: Style, belowLayerId: String) {
        val anchor = belowLayerId.takeIf { style.getLayer(it) != null }
        for (provider in LidarSources.ALL) {
            if (style.getSource(provider.sourceId) == null) {
                val tiles = TileSet("2.1.0", provider.tileTemplate(MapProxy.BASE_URL)).apply {
                    attribution = provider.attributionHtml
                    setMinZoom(provider.minZoom.toFloat())
                    setMaxZoom(provider.maxZoom.toFloat())
                    setBounds(
                        provider.coverage.west.toFloat(), provider.coverage.south.toFloat(),
                        provider.coverage.east.toFloat(), provider.coverage.north.toFloat(),
                    )
                }
                style.addSource(RasterSource(provider.sourceId, tiles, 256))
            }
            if (style.getLayer(provider.layerId) == null) {
                val layer = RasterLayer(provider.layerId, provider.sourceId)
                    .withProperties(PropertyFactory.rasterOpacity(opacity))
                if (anchor != null) style.addLayerBelow(layer, anchor) else style.addLayer(layer)
            }
        }
    }

    private fun applyOpacity() {
        val style = style ?: return
        if (!style.isFullyLoaded) return
        for (provider in LidarProvider.entries) {
            style.getLayer(provider.layerId)?.setProperties(PropertyFactory.rasterOpacity(opacity))
        }
    }

    private fun applyVisibility() {
        val style = style ?: return
        if (!style.isFullyLoaded) return
        val visibility = if (controller.state.value.enabled) Property.VISIBLE else Property.NONE
        for (provider in LidarProvider.entries) {
            style.getLayer(provider.layerId)?.setProperties(PropertyFactory.visibility(visibility))
        }
    }

    companion object {
        /** What the composed style paints LIDAR with. */
        const val DEFAULT_OPACITY = 0.65f
        const val MIN_OPACITY = 0.2f
    }
}

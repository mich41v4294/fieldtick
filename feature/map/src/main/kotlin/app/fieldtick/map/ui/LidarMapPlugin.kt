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

/**
 * Installs the optional national LIDAR raster layers below FieldTick's own track and markers.
 * The style variant normally supplies the sources; the fallbacks here also make the plugin safe
 * to use with a plain base style. No network data is fabricated when a provider is unavailable.
 */
class LidarMapPlugin(private val controller: LidarLayerController) : RasterOverlayPlugin() {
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
        super.install(map, style, belowLayerId)
        MapProxy.lidarController = controller
        if (!style.isFullyLoaded) return
        installMissingLayers(style, belowLayerId)
        applyOpacity()
        applyVisibility()
        controller.onStyleReady()
    }

    override fun detach() {
        super.detach()
        if (MapProxy.lidarController === controller) MapProxy.lidarController = null
    }

    private fun installMissingLayers(style: Style, belowLayerId: String) {
        installMissing(style, belowLayerId, LidarSources.ALL) { provider ->
            RasterLayer(provider.layerId, provider.sourceId).withProperties(PropertyFactory.rasterOpacity(opacity))
        }
    }

    private fun applyOpacity() = setProviderProperties(LidarProvider.entries, PropertyFactory.rasterOpacity(opacity))

    private fun applyVisibility() {
        val visibility = if (controller.state.value.enabled) Property.VISIBLE else Property.NONE
        setProviderProperties(LidarProvider.entries, PropertyFactory.visibility(visibility))
    }

    companion object {
        /** What the composed style paints LIDAR with. */
        const val DEFAULT_OPACITY = 0.65f
        const val MIN_OPACITY = 0.2f
    }
}

package app.fieldtick.map.ui

import app.fieldtick.map.MapLayerController
import app.fieldtick.map.MapLayerKind
import app.fieldtick.map.MapLayerProvider
import app.fieldtick.map.MapLayerProviders
import app.fieldtick.map.MapProxy
import app.fieldtick.map.TileSourceType
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.HillshadeLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.RasterLayer

/**
 * Installs the enabled satellite, terrain and tourist raster sources below FieldTick's own content.
 * The composed style normally supplies them; these fallbacks keep the plugin useful with a plain
 * base style too. No synthetic imagery is drawn when a provider is unavailable.
 */
class OptionalMapLayerPlugin(
    private val controllers: Map<MapLayerKind, MapLayerController>,
) : RasterOverlayPlugin() {
    override fun install(map: MapLibreMap, style: Style, belowLayerId: String) {
        super.install(map, style, belowLayerId)
        for ((kind, controller) in controllers) MapProxy.setLayerController(kind, controller)
        if (!style.isFullyLoaded) return
        installMissingLayers(style, belowLayerId)
        applyVisibility()
        for (controller in controllers.values) controller.onStyleReady()
    }

    override fun detach() {
        super.detach()
        for ((kind, controller) in controllers) MapProxy.clearLayerController(kind, controller)
    }

    private fun installMissingLayers(style: Style, belowLayerId: String) {
        for (kind in controllers.keys) {
            installMissing(style, belowLayerId, MapLayerProviders.forKind(kind)) { provider ->
                provider as MapLayerProvider
                if (provider.sourceType == TileSourceType.RASTER_DEM) {
                    HillshadeLayer(provider.layerId, provider.sourceId).withProperties(
                        PropertyFactory.hillshadeExaggeration(0.4f),
                        PropertyFactory.hillshadeShadowColor(arrayOf("#4a4030")),
                        PropertyFactory.hillshadeHighlightColor(arrayOf("#ffffff")),
                        PropertyFactory.hillshadeAccentColor("#5a5040"),
                    )
                } else {
                    RasterLayer(provider.layerId, provider.sourceId).withProperties(PropertyFactory.rasterOpacity(provider.opacity))
                }
            }
        }
    }

    private fun applyVisibility() {
        for ((kind, controller) in controllers) {
            val visibility = if (controller.state.value.enabled) Property.VISIBLE else Property.NONE
            setProviderProperties(MapLayerProviders.forKind(kind), PropertyFactory.visibility(visibility))
        }
    }
}

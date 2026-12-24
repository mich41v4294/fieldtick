package app.fieldtick.map.ui

import app.fieldtick.map.MapLayerController
import app.fieldtick.map.MapLayerKind
import app.fieldtick.map.MapLayerProviders
import app.fieldtick.map.MapProxy
import app.fieldtick.map.TileSourceType
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.HillshadeLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.RasterLayer
import org.maplibre.android.style.sources.RasterDemSource
import org.maplibre.android.style.sources.RasterSource
import org.maplibre.android.style.sources.TileSet

/**
 * Installs the enabled satellite, terrain and tourist raster sources below FieldTick's own content.
 * The composed style normally supplies them; these fallbacks keep the plugin useful with a plain
 * base style too. No synthetic imagery is drawn when a provider is unavailable.
 */
class OptionalMapLayerPlugin(
    private val controllers: Map<MapLayerKind, MapLayerController>,
) : MapOverlayPlugin {
    private var style: Style? = null

    override fun install(map: MapLibreMap, style: Style, belowLayerId: String) {
        this.style = style
        for ((kind, controller) in controllers) MapProxy.setLayerController(kind, controller)
        if (!style.isFullyLoaded) return
        installMissingLayers(style, belowLayerId)
        applyVisibility()
        for (controller in controllers.values) controller.onStyleReady()
    }

    override fun detach() {
        style = null
        for ((kind, controller) in controllers) MapProxy.clearLayerController(kind, controller)
    }

    private fun installMissingLayers(style: Style, belowLayerId: String) {
        val anchor = belowLayerId.takeIf { style.getLayer(it) != null }
        for ((kind, _) in controllers) {
            for (provider in MapLayerProviders.forKind(kind)) {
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
                    if (provider.sourceType == TileSourceType.RASTER_DEM) {
                        style.addSource(RasterDemSource(provider.sourceId, tiles, 256))
                    } else {
                        style.addSource(RasterSource(provider.sourceId, tiles, 256))
                    }
                }
                if (style.getLayer(provider.layerId) == null) {
                    val layer = if (provider.sourceType == TileSourceType.RASTER_DEM) {
                        HillshadeLayer(provider.layerId, provider.sourceId).withProperties(
                            PropertyFactory.hillshadeExaggeration(0.4f),
                            PropertyFactory.hillshadeShadowColor(arrayOf("#4a4030")),
                            PropertyFactory.hillshadeHighlightColor(arrayOf("#ffffff")),
                            PropertyFactory.hillshadeAccentColor("#5a5040"),
                        )
                    } else {
                        RasterLayer(provider.layerId, provider.sourceId)
                            .withProperties(PropertyFactory.rasterOpacity(provider.opacity))
                    }
                    if (anchor != null) style.addLayerBelow(layer, anchor) else style.addLayer(layer)
                }
            }
        }
    }

    private fun applyVisibility() {
        val style = style ?: return
        if (!style.isFullyLoaded) return
        for ((kind, controller) in controllers) {
            val visibility = if (controller.state.value.enabled) Property.VISIBLE else Property.NONE
            for (provider in MapLayerProviders.forKind(kind)) {
                style.getLayer(provider.layerId)?.setProperties(PropertyFactory.visibility(visibility))
            }
        }
    }
}

package app.fieldtick.map.ui

import app.fieldtick.map.reproject.ReprojectedWmtsSource
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.RasterLayer

/**
 * Shows a [ReprojectedWmtsSource] (a map the service publishes only in S-JTSK, warped on the device) as a raster layer below
 * FieldTick's own content and above the base map. Add one to the map's plugin list while the layer is on; change [opacity]
 * live; to switch to another source (a timeline step) remove the plugin and add one for the new source, or call [uninstall]
 * on the old one. Tiles are requested only while the plugin is installed, and only if
 * [app.fieldtick.map.reproject.ReprojectedWmtsCatalogue.enabled] is true (otherwise the proxy answers 404 locally).
 */
class ReprojectedWmtsPlugin(private val source: ReprojectedWmtsSource, opacity: Float = DEFAULT_OPACITY) : RasterOverlayPlugin() {
    /** 0..1; applied live. */
    var opacity: Float = opacity.coerceIn(0f, 1f)
        set(value) {
            val next = value.coerceIn(0f, 1f)
            if (next == field) return
            field = next
            loadedStyle()?.getLayer(source.layerId)?.setProperties(PropertyFactory.rasterOpacity(next))
        }

    override fun install(map: MapLibreMap, style: Style, belowLayerId: String) {
        super.install(map, style, belowLayerId)
        if (!style.isFullyLoaded) return
        installMissing(style, belowLayerId, listOf(source)) {
            RasterLayer(source.layerId, source.sourceId).withProperties(
                PropertyFactory.rasterOpacity(opacity),
                PropertyFactory.rasterFadeDuration(0f),
            )
        }
    }

    override fun uninstall(style: Style) {
        if (!style.isFullyLoaded) return
        if (style.getLayer(source.layerId) != null) style.removeLayer(source.layerId)
        if (style.getSource(source.sourceId) != null) style.removeSource(source.sourceId)
    }

    companion object {
        const val DEFAULT_OPACITY = 0.85f
    }
}

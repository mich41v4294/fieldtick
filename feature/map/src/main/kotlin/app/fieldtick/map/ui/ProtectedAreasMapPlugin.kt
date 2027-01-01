package app.fieldtick.map.ui

import app.fieldtick.map.MapProxy
import app.fieldtick.map.StyleComposer
import app.fieldtick.map.protectedareas.ProtectedAreaSource
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.RasterLayer

/**
 * The Czech protected areas (AOPK ČR): specially protected areas and Natura 2000 in one switch. Like the geology overlay the
 * layers sit below relief shading and FieldTick's own content. Tiles are requested only while this plugin is installed.
 */
class ProtectedAreasMapPlugin : RasterOverlayPlugin() {
    override fun install(map: MapLibreMap, style: Style, belowLayerId: String) {
        super.install(map, style, belowLayerId)
        if (!style.isFullyLoaded) return
        val relief = style.layers.map { it.id }.firstOrNull { it == StyleComposer.HILLSHADE_LAYER_ID || it == "${StyleComposer.DEM_SOURCE_ID}-layer" || it.startsWith("fieldtick-lidar") }
        val anchor = relief ?: belowLayerId.takeIf { style.getLayer(it) != null }
        // Natura 2000 first so the specially protected areas draw above it.
        for (source in listOf(ProtectedAreaSource.NATURA_2000, ProtectedAreaSource.SPECIALLY_PROTECTED)) {
            RasterSourceSpec(
                sourceId = source.sourceId,
                tileTemplate = "${MapProxy.BASE_URL}/${source.virtualPath}/{z}/{x}/{y}.png",
                minZoom = ProtectedAreaSource.MIN_ZOOM,
                maxZoom = ProtectedAreaSource.MAX_ZOOM,
                attributionHtml = "<a href=\"${ProtectedAreaSource.ATTRIBUTION_URL}\">© AOPK ČR</a> (CC BY 4.0)",
                bounds = StyleComposer.CZ_COVERAGE,
            ).installInto(style)
            if (style.getLayer(source.layerId) == null) {
                val layer = RasterLayer(source.layerId, source.sourceId).withProperties(PropertyFactory.rasterOpacity(source.opacity))
                if (anchor != null) style.addLayerBelow(layer, anchor) else style.addLayer(layer)
            }
        }
    }

    override fun uninstall(style: Style) {
        if (!style.isFullyLoaded) return
        for (source in ProtectedAreaSource.entries) {
            if (style.getLayer(source.layerId) != null) style.removeLayer(source.layerId)
            if (style.getSource(source.sourceId) != null) style.removeSource(source.sourceId)
        }
    }
}

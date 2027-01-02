package app.fieldtick.map.ui

import app.fieldtick.map.MapProxy
import app.fieldtick.map.RasterInsertion
import app.fieldtick.map.StyleComposer
import app.fieldtick.map.StyleLayerRef
import app.fieldtick.map.wms.WmsOverlayGroup
import app.fieldtick.map.wms.WmsOverlaySource
import app.fieldtick.map.wms.WmsPlacement
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.RasterLayer
import org.maplibre.android.style.layers.SymbolLayer

/**
 * One Czech WMS overlay group (protected areas, cadastral parcels, contour lines): a raster source and layer per
 * [WmsOverlaySource] of the [group], placed by the group's [WmsPlacement]. The plugin exists only while the group's
 * switch is on, so tiles are requested only then; they come through the proxy route `wms/<id>/{z}/{x}/{y}.png`.
 */
class WmsOverlayMapPlugin(val group: WmsOverlayGroup) : RasterOverlayPlugin() {
    override fun install(map: MapLibreMap, style: Style, belowLayerId: String) {
        super.install(map, style, belowLayerId)
        if (!style.isFullyLoaded) return
        val anchor = when (group.placement) {
            WmsPlacement.BELOW_RELIEF -> reliefAnchor(style, belowLayerId)
            // Above the whole base style and the relief rasters, just below FieldTick's own content.
            WmsPlacement.ABOVE_BASE -> RasterInsertion.anchorFor(
                style.layers.map { StyleLayerRef(it.id, it is SymbolLayer) }, keepBaseRoadsOnTop = false, ownContentLayerId = belowLayerId.takeIf { style.getLayer(it) != null },
            )
        }
        // Sources of a group draw in declaration order (the last one on top).
        for (source in group.sources) {
            RasterSourceSpec(
                sourceId = source.sourceId,
                tileTemplate = "${MapProxy.BASE_URL}/${source.virtualPath}/{z}/{x}/{y}.png",
                minZoom = source.minZoom,
                maxZoom = source.maxZoom,
                attributionHtml = group.attributionHtml,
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
        for (source in group.sources) {
            if (style.getLayer(source.layerId) != null) style.removeLayer(source.layerId)
            if (style.getSource(source.sourceId) != null) style.removeSource(source.sourceId)
        }
    }
}

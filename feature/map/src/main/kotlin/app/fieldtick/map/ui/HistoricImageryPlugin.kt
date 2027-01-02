package app.fieldtick.map.ui

import app.fieldtick.map.HistoricEpoch
import app.fieldtick.map.MapProxy
import app.fieldtick.map.RasterInsertion
import app.fieldtick.map.wms.WmsOverlayGroup
import app.fieldtick.map.StyleLayerRef
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.RasterLayer
import org.maplibre.android.style.layers.SymbolLayer

/**
 * The historic imagery layer: one [epoch] of the catalogue as a raster under the base map's current roads and labels (switchable) and under FieldTick's own content. The plugin is created only while the layer
 * is on, and a new one per epoch: tiles are requested only for the epoch on screen. Tiles come through the map proxy
 * (`historic/<id>/{z}/{x}/{y}`), which pins the upstream URL to the catalogue.
 */
class HistoricImageryPlugin(val epoch: HistoricEpoch, val roadsOnTop: Boolean = true) : RasterOverlayPlugin() {
    /** 0.2..1; applied live while the slider is dragged. */
    var opacity: Float = DEFAULT_OPACITY
        set(value) {
            val next = value.coerceIn(MIN_OPACITY, 1f)
            if (next == field) return
            field = next
            loadedStyle()?.getLayer(layerId)?.setProperties(PropertyFactory.rasterOpacity(next))
        }

    private val sourceId = sourceIdOf(epoch.id)
    private val layerId = layerIdOf(epoch.id)

    override fun install(map: MapLibreMap, style: Style, belowLayerId: String) {
        super.install(map, style, belowLayerId)
        if (!style.isFullyLoaded) return
        RasterSourceSpec(
            sourceId = sourceId,
            tileTemplate = epoch.tileTemplate(MapProxy.BASE_URL),
            minZoom = epoch.source.minZoom,
            maxZoom = epoch.source.maxZoom,
            attributionHtml = epoch.attributionHtml,
            tileSizePx = epoch.source.tileSizePx,
        ).installInto(style)
        if (style.getLayer(layerId) == null) {
            val layer = RasterLayer(layerId, sourceId).withProperties(PropertyFactory.rasterOpacity(opacity))
            // Current roads and labels stay on top of the old map (or the raster goes above the whole base map); see RasterInsertion.
            val refs = style.layers.map { StyleLayerRef(it.id, it is SymbolLayer) }
            val anchor = RasterInsertion.belowOverlays(
                refs,
                RasterInsertion.anchorFor(refs, roadsOnTop, reliefAnchor(style, belowLayerId)),
                OVERLAYS_ABOVE,
            )
            if (anchor != null) style.addLayerBelow(layer, anchor) else style.addLayer(layer)
        }
    }

    override fun uninstall(style: Style) {
        if (!style.isFullyLoaded) return
        if (style.getLayer(layerId) != null) style.removeLayer(layerId)
        if (style.getSource(sourceId) != null) style.removeSource(sourceId)
    }

    override fun detach() {
        style = null
    }

    companion object {
        const val DEFAULT_OPACITY = 0.85f
        const val MIN_OPACITY = 0.2f

        /** Raster overlays that always draw above the historic background (geology and the three WMS overlay groups). */
        internal val OVERLAYS_ABOVE: Set<String> = setOf(GeologyMapPlugin.LAYER_ID) +
            listOf(WmsOverlayGroup.PROTECTED_AREAS, WmsOverlayGroup.CADASTRE, WmsOverlayGroup.CONTOURS).flatMap { g -> g.sources.map { it.layerId } }

        fun sourceIdOf(epochId: String) = "fieldtick-historic-$epochId"
        fun layerIdOf(epochId: String) = "fieldtick-historic-$epochId-layer"
    }
}

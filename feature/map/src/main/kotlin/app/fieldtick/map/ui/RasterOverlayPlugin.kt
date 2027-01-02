package app.fieldtick.map.ui

import app.fieldtick.geo.GeoBounds
import app.fieldtick.map.MapProxy
import app.fieldtick.map.RasterTileProvider
import app.fieldtick.map.StyleComposer
import app.fieldtick.map.TileSourceType
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.PropertyValue
import org.maplibre.android.style.sources.RasterDemSource
import org.maplibre.android.style.sources.RasterSource
import org.maplibre.android.style.sources.TileSet

/** A tiled raster (or raster-DEM) source as MapLibre needs it: the one place a `TileSet` is built. */
class RasterSourceSpec(
    val sourceId: String,
    val tileTemplate: String,
    val minZoom: Int? = null,
    val maxZoom: Int? = null,
    val attributionHtml: String? = null,
    val bounds: GeoBounds? = null,
    val dem: Boolean = false,
    val tileSizePx: Int = 256,
) {
    /** Adds the source when the style does not hold one with this id yet. */
    fun installInto(style: Style) {
        if (style.getSource(sourceId) != null) return
        val minZ = minZoom
        val maxZ = maxZoom
        val html = attributionHtml
        val box = bounds
        val tiles = TileSet(TILEJSON_VERSION, tileTemplate).apply {
            if (html != null) attribution = html
            if (minZ != null) setMinZoom(minZ.toFloat())
            if (maxZ != null) setMaxZoom(maxZ.toFloat())
            if (box != null) setBounds(box.west.toFloat(), box.south.toFloat(), box.east.toFloat(), box.north.toFloat())
        }
        style.addSource(if (dem) RasterDemSource(sourceId, tiles, tileSizePx) else RasterSource(sourceId, tiles, tileSizePx))
    }

    companion object {
        const val TILEJSON_VERSION = "2.1.0"

        /** The source of a registry provider: its proxied template, attribution, zoom range and coverage. */
        fun of(provider: RasterTileProvider): RasterSourceSpec = RasterSourceSpec(
            sourceId = provider.sourceId,
            tileTemplate = provider.tileTemplate(MapProxy.BASE_URL),
            minZoom = provider.minZoom,
            maxZoom = provider.maxZoom,
            attributionHtml = provider.attributionHtml,
            bounds = provider.coverage,
            dem = provider.sourceType == TileSourceType.RASTER_DEM,
        )
    }
}

/**
 * Base of the plugins that put raster sources below FieldTick's own content (LiDAR hillshades, satellite/terrain/tourist
 * layers, geology): it owns the style reference, adds a provider's source and layer when the composed style does not
 * already hold them, and applies properties to layers by provider. Subclasses supply the layer type and their own state.
 */
abstract class RasterOverlayPlugin : MapOverlayPlugin {
    protected var style: Style? = null

    /** The style, only while it is fully loaded (layers cannot be touched before that). */
    protected fun loadedStyle(): Style? = style?.takeIf { it.isFullyLoaded }

    override fun install(map: MapLibreMap, style: Style, belowLayerId: String) {
        this.style = style
    }

    override fun detach() {
        style = null
    }

    /**
     * Where an overlay that should still be shaded by relief goes: below the terrain hillshade / DEM / LiDAR layers when the
     * style has them, else below [belowLayerId] (FieldTick's own content); null = on top of the style.
     */
    protected fun reliefAnchor(style: Style, belowLayerId: String): String? {
        val relief = style.layers.map { it.id }.firstOrNull {
            it == StyleComposer.HILLSHADE_LAYER_ID || it == "${StyleComposer.DEM_SOURCE_ID}-layer" || it.startsWith("fieldtick-lidar")
        }
        return relief ?: belowLayerId.takeIf { style.getLayer(it) != null }
    }

    /**
     * Adds the source and layer of every provider the style lacks. Layers go below [belowLayerId] when the style has that
     * layer, on top otherwise; [newLayer] builds the layer of one provider.
     */
    protected fun installMissing(
        style: Style,
        belowLayerId: String,
        providers: Iterable<RasterTileProvider>,
        newLayer: (RasterTileProvider) -> Layer,
    ) {
        val anchor = belowLayerId.takeIf { style.getLayer(it) != null }
        for (provider in providers) {
            RasterSourceSpec.of(provider).installInto(style)
            if (style.getLayer(provider.layerId) == null) {
                val layer = newLayer(provider)
                if (anchor != null) style.addLayerBelow(layer, anchor) else style.addLayer(layer)
            }
        }
    }

    /** Applies [properties] to the layer of every provider the style holds. */
    protected fun setProviderProperties(providers: Iterable<RasterTileProvider>, vararg properties: PropertyValue<*>) {
        val style = loadedStyle() ?: return
        for (provider in providers) style.getLayer(provider.layerId)?.setProperties(*properties)
    }
}

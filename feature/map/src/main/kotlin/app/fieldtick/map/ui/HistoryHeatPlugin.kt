package app.fieldtick.map.ui

import app.fieldtick.map.DoseColorScale
import app.fieldtick.map.GeoJsonBuilder
import app.fieldtick.map.HeatStat
import app.fieldtick.map.HistoryHeat
import app.fieldtick.map.HistoryHeatGeoJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.expressions.Expression.get
import org.maplibre.android.style.expressions.Expression.literal
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.HillshadeLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.RasterLayer
import org.maplibre.android.style.sources.GeoJsonOptions
import org.maplibre.android.style.sources.GeoJsonSource

/**
 * Renders the all-surveys heat map ([HistoryHeat]) as one fill layer of square Web-Mercator cells.
 * The cells are chosen per viewport by the caller (see `HistoryHeatSource`); this class only turns
 * them into GeoJSON off the main thread and keeps the payload across base-map switches.
 */
class HistoryHeatPlugin : MapOverlayPlugin {
    private var style: Style? = null
    private var payload: String = GeoJsonBuilder.EMPTY
    private var anchorId: String? = null

    var visible: Boolean = true
        set(value) {
            if (field != value) {
                field = value
                applyVisibility()
            }
        }

    /** Whole-layer opacity 0..1 (the slider). */
    var opacity: Float = 0.7f
        set(value) {
            val v = value.coerceIn(0f, 1f)
            if (field != v) {
                field = v
                applyOpacity()
            }
        }

    /** Builds off the main thread, then replaces the retained payload. */
    suspend fun update(heat: HistoryHeat, scale: DoseColorScale, stat: HeatStat) {
        val json = withContext(Dispatchers.Default) { HistoryHeatGeoJson.build(heat.cells, scale, stat) }
        setPayload(json)
    }

    fun clear() = setPayload(GeoJsonBuilder.EMPTY)

    private fun setPayload(json: String) {
        if (payload == json) return
        payload = json
        val st = style ?: return
        if (!st.isFullyLoaded) return
        st.getSourceAs<GeoJsonSource>(SRC)?.setGeoJson(json)
    }

    override fun install(map: MapLibreMap, style: Style, belowLayerId: String) {
        this.style = style
        if (!style.isFullyLoaded || style.getSource(SRC) != null) return
        // Cells tile the plane exactly: no simplification, a small buffer against seams between tiles.
        style.addSource(GeoJsonSource(SRC, payload, GeoJsonOptions().withTolerance(0f).withBuffer(16)))
        anchorId = belowLayerId
        addFillLayer(style)
        applyVisibility()
    }

    /**
     * Puts the heat layer back above the topmost raster layer (satellite, terrain, LIDAR). Those plugins are
     * installed when the user switches them on, i.e. after this one, and would otherwise cover the heat map.
     */
    fun raise() {
        val st = style ?: return
        if (!st.isFullyLoaded || st.getLayer(LAYER) == null) return
        st.removeLayer(LAYER)
        addFillLayer(st)
        applyVisibility()
    }

    private fun addFillLayer(style: Style) {
        val layer = FillLayer(LAYER, SRC).withProperties(
            PropertyFactory.fillColor(Expression.toColor(get(HistoryHeatGeoJson.P_COLOR))),
            PropertyFactory.fillOpacity(opacityExpression()),
            PropertyFactory.fillAntialias(false),
        )
        // Above every raster overlay and below everything else of ours (track, finds, point/line plugins that
        // were installed after the rasters); with no raster overlay, just above the base map.
        val topRaster = style.layers.lastOrNull { it is RasterLayer || it is HillshadeLayer }
        val below = anchorId?.takeIf { style.getLayer(it) != null }
        when {
            topRaster != null -> style.addLayerAbove(layer, topRaster.id)
            style.getLayer(MapOverlays.L_HEAT) != null -> style.addLayerBelow(layer, MapOverlays.L_HEAT)
            below != null -> style.addLayerBelow(layer, below)
            else -> style.addLayer(layer)
        }
    }

    override fun detach() {
        style = null
        anchorId = null
    }

    private fun opacityExpression(): Expression =
        Expression.product(Expression.toNumber(get(HistoryHeatGeoJson.P_CONFIDENCE)), literal(opacity))

    private fun applyOpacity() {
        val st = style ?: return
        if (!st.isFullyLoaded) return
        st.getLayer(LAYER)?.setProperties(PropertyFactory.fillOpacity(opacityExpression()))
    }

    private fun applyVisibility() {
        val st = style ?: return
        if (!st.isFullyLoaded) return
        st.getLayer(LAYER)?.setProperties(PropertyFactory.visibility(if (visible) Property.VISIBLE else Property.NONE))
    }

    companion object {
        const val SRC = "ft-history-heat"
        const val LAYER = "ft-history-heat-fill"
    }
}

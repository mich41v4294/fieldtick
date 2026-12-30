package app.fieldtick.map.ui

import app.fieldtick.map.MapPalette
import app.fieldtick.map.CoverageGeoJson
import app.fieldtick.map.GeoJsonBuilder
import android.graphics.PointF
import android.graphics.RectF
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import app.fieldtick.map.LatLon
import app.fieldtick.model.Argb
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.expressions.Expression.get
import org.maplibre.android.style.expressions.Expression.literal
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.HillshadeLayer
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.RasterLayer
import org.maplibre.android.style.sources.GeoJsonOptions
import org.maplibre.android.style.sources.GeoJsonSource

/**
 * Coverage of the ground, the area of interest, the sweep lines and the area being drawn, as one plugin of [SurveyMap].
 * The app layer builds the GeoJSON ([app.fieldtick.map.CoverageGeoJson]) and pushes it with the `set*` functions;
 * the payloads are kept across base-map switches.
 *
 * Sweep lines are drawn in four styles that differ in width and dash as well as colour: done (thin, solid, muted),
 * next (thick, solid, accent), to-do of mine (medium, dashed), somebody else's (thin, dashed).
 */
class CoverageSweepPlugin : GeoJsonOverlayPlugin() {
    private var map: MapLibreMap? = null
    private val cameraListener = MapLibreMap.OnCameraMoveListener { cameraTick++ }
    private val payloads = HashMap<String, String>()

    /** Bumped on every camera move: composables that draw handles over the map read it to follow the camera. */
    var cameraTick: Int by mutableIntStateOf(0)
        private set

    /** Screen position (pixels, in the map view) of a coordinate, null while the map is not ready. */
    fun toScreen(at: LatLon): PointF? = map?.projection?.toScreenLocation(LatLng(at.lat, at.lon))

    /** The coordinate under a screen position (pixels, in the map view). */
    fun fromScreen(x: Float, y: Float): LatLon? = map?.projection?.fromScreenLocation(PointF(x, y))?.let { LatLon(it.latitude, it.longitude) }

    /** The coordinate in the middle of the map (where a crosshair points). */
    fun centre(): LatLon? = map?.cameraPosition?.target?.let { LatLon(it.latitude, it.longitude) }

    /**
     * A tap on a sweep line (outside the area tools): the line index, with a generous reach (the finger, a glove) of
     * [reachDp]. Return true to consume the tap.
     */
    var onLineTap: ((Int) -> Boolean)? = null

    /** The line whose index is highlighted (the one a claim button is about), null for none. */
    var selectedLine: Int? = null
        set(value) {
            field = value
            val st = style?.takeIf { it.isFullyLoaded } ?: return
            (st.getLayer(L_SW_SEL) as? LineLayer)?.setFilter(selectedFilter())
        }

    private fun selectedFilter() = Expression.eq(get(CoverageGeoJson.P_INDEX), literal(selectedLine ?: -1))

    var coverageVisible: Boolean = false
        set(value) { if (field != value) { field = value; applyVisibility() } }

    /** Whole-layer opacity of the covered cells, 0..1. */
    var coverageOpacity: Float = 0.38f
        set(value) {
            field = value.coerceIn(0f, 1f)
            val st = style?.takeIf { it.isFullyLoaded } ?: return
            (st.getLayer(L_COV) as? FillLayer)?.setProperties(PropertyFactory.fillOpacity(field))
        }

    /** While drawing an area, a tap that no marker consumed adds a vertex (return true = consumed). */
    var onDraftTap: ((LatLon) -> Boolean)? = null
    var drawing: Boolean = false

    fun setCoverage(json: String) = push(SRC_COV, json)
    fun setAreaFill(json: String) = push(SRC_AREA, json)
    fun setAreaOutline(json: String) = push(SRC_AREA_LINE, json)
    fun setSweepLines(json: String) = push(SRC_SWEEP, json)
    fun setSweepEnds(json: String) = push(SRC_SWEEP_PT, json)
    fun setDraft(json: String) = push(SRC_DRAFT, json)

    fun clearAll() {
        for (src in SOURCES) push(src, GeoJsonBuilder.EMPTY)
    }

    private fun push(src: String, json: String) {
        if (payloads[src] == json) return
        payloads[src] = json
        setSourceJson(src, json)
    }

    override val sourceIds = SOURCES
    override val layerIds = LAYERS

    override fun onInstall(map: MapLibreMap, style: Style) {
        // One listener per map: remove-then-add, so a re-install (style reload, re-added plugin) never doubles it.
        this.map?.removeOnCameraMoveListener(cameraListener)
        this.map = map
        map.addOnCameraMoveListener(cameraListener)
    }

    override fun addContent(style: Style, belowLayerId: String) {
        val opts = { GeoJsonOptions().withTolerance(0f).withBuffer(16) }
        for (src in SOURCES) style.addSource(GeoJsonSource(src, payloads[src] ?: GeoJsonBuilder.EMPTY, opts()))
        addLayers(style)
        applyVisibility()
    }

    /** Puts every layer back above the topmost raster overlay (satellite, terrain, LIDAR installed after this plugin). */
    fun raise() {
        val st = style ?: return
        if (!st.isFullyLoaded || st.getLayer(L_COV) == null) return
        for (id in LAYERS) st.removeLayer(id)
        addLayers(st)
        applyVisibility()
    }

    private fun addLayers(st: Style) {
        val color = Expression.toColor(get(CoverageGeoJson.P_COLOR))
        val state = get(CoverageGeoJson.P_STATE)
        place(st, FillLayer(L_COV, SRC_COV).withProperties(
            PropertyFactory.fillColor(color), PropertyFactory.fillOpacity(coverageOpacity), PropertyFactory.fillAntialias(false),
        ))
        place(st, FillLayer(L_AREA, SRC_AREA).withProperties(
            PropertyFactory.fillColor(Argb.hex(MapPalette.COVERAGE)), PropertyFactory.fillOpacity(0.07f),
        ))
        place(st, LineLayer(L_AREA_LINE, SRC_AREA_LINE).withProperties(
            PropertyFactory.lineColor(Argb.hex(MapPalette.COVERAGE)), PropertyFactory.lineWidth(2f), PropertyFactory.lineDasharray(arrayOf(4f, 3f)),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
        ))
        fun lines(id: String, which: String, width: Float, opacity: Float, dash: Array<Float>?): LineLayer =
            LineLayer(id, SRC_SWEEP).withFilter(Expression.eq(state, literal(which))).withProperties(
                PropertyFactory.lineColor(color), PropertyFactory.lineWidth(width), PropertyFactory.lineOpacity(opacity),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            ).also { if (dash != null) it.setProperties(PropertyFactory.lineDasharray(dash)) }
        // A wide translucent halo under the line a claim is about; everything else is filtered out.
        place(st, LineLayer(L_SW_SEL, SRC_SWEEP).withFilter(selectedFilter()).withProperties(
            PropertyFactory.lineColor(color), PropertyFactory.lineWidth(14f), PropertyFactory.lineOpacity(0.35f),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
        ))
        place(st, lines(L_SW_OTHER, "other", 2f, 0.8f, arrayOf(2f, 2f)))
        place(st, lines(L_SW_TODO, "todo", 3f, 0.95f, arrayOf(3f, 2f)))
        place(st, lines(L_SW_DONE, "done", 2f, 0.7f, null))
        place(st, lines(L_SW_NEXT, "next", 6f, 1f, null))
        place(st, CircleLayer(L_SW_PT, SRC_SWEEP_PT).withProperties(
            PropertyFactory.circleColor(color), PropertyFactory.circleRadius(8f),
            PropertyFactory.circleStrokeColor("#FFFFFF"), PropertyFactory.circleStrokeWidth(2.5f),
        ))
        place(st, LineLayer(L_DRAFT_LINE, SRC_DRAFT).withFilter(Expression.has(CoverageGeoJson.P_COLOR)).withProperties(
            PropertyFactory.lineColor(color), PropertyFactory.lineWidth(3f), PropertyFactory.lineDasharray(arrayOf(3f, 2f)),
        ))
        place(st, CircleLayer(L_DRAFT_PT, SRC_DRAFT).withFilter(Expression.has(CoverageGeoJson.P_INDEX)).withProperties(
            PropertyFactory.circleColor("#FFFFFF"), PropertyFactory.circleRadius(
                Expression.switchCase(Expression.eq(state, literal("first")), literal(9f), literal(6f)),
            ),
            PropertyFactory.circleStrokeColor(color), PropertyFactory.circleStrokeWidth(3f),
        ))
    }

    /** Above the topmost raster overlay, else just below the user's own content. */
    private fun place(st: Style, layer: Layer) {
        val topRaster = st.layers.lastOrNull { (it is RasterLayer || it is HillshadeLayer) && it.id !in LAYERS }
        val below = belowId?.takeIf { st.getLayer(it) != null }
        val prev = LAYERS.getOrNull(LAYERS.indexOf(layer.id) - 1)?.takeIf { st.getLayer(it) != null }
        when {
            prev != null -> st.addLayerAbove(layer, prev)
            topRaster != null -> st.addLayerAbove(layer, topRaster.id)
            below != null -> st.addLayerBelow(layer, below)
            else -> st.addLayer(layer)
        }
    }

    override fun onMapClick(map: MapLibreMap, latLng: LatLng, density: Float): Boolean {
        if (drawing) return onDraftTap?.invoke(LatLon(latLng.latitude, latLng.longitude)) == true
        val tap = onLineTap ?: return false
        val st = style?.takeIf { it.isFullyLoaded } ?: return false
        // Lines are 2-6 px wide: look in a square of about 48 dp around the tap and take the nearest line.
        val c = map.projection.toScreenLocation(latLng)
        val reach = 24f * density
        val hits = map.queryRenderedFeatures(RectF(c.x - reach, c.y - reach, c.x + reach, c.y + reach), L_SW_OTHER, L_SW_TODO, L_SW_DONE, L_SW_NEXT)
        val idx = hits.mapNotNull { f -> f.getNumberProperty(CoverageGeoJson.P_INDEX)?.toInt() }.distinct().firstOrNull() ?: return false
        return tap(idx)
    }

    override fun onDetach() {
        map?.removeOnCameraMoveListener(cameraListener)
        map = null
    }

    private fun applyVisibility() {
        val st = style ?: return
        if (!st.isFullyLoaded) return
        st.getLayer(L_COV)?.setProperties(PropertyFactory.visibility(if (coverageVisible) Property.VISIBLE else Property.NONE))
    }

    companion object {
        const val SRC_COV = "ft-cov"
        const val SRC_AREA = "ft-cov-area"
        const val SRC_AREA_LINE = "ft-cov-area-line"
        const val SRC_SWEEP = "ft-cov-sweep"
        const val SRC_SWEEP_PT = "ft-cov-sweep-pt"
        const val SRC_DRAFT = "ft-cov-draft"
        private val SOURCES = listOf(SRC_COV, SRC_AREA, SRC_AREA_LINE, SRC_SWEEP, SRC_SWEEP_PT, SRC_DRAFT)

        const val L_COV = "ft-cov-fill"
        const val L_AREA = "ft-cov-area-fill"
        const val L_AREA_LINE = "ft-cov-area-line"
        const val L_SW_SEL = "ft-cov-sw-sel"
        const val L_SW_OTHER = "ft-cov-sw-other"
        const val L_SW_TODO = "ft-cov-sw-todo"
        const val L_SW_DONE = "ft-cov-sw-done"
        const val L_SW_NEXT = "ft-cov-sw-next"
        const val L_SW_PT = "ft-cov-sw-pt"
        const val L_DRAFT_LINE = "ft-cov-draft-line"
        const val L_DRAFT_PT = "ft-cov-draft-pt"

        /** Bottom to top. */
        private val LAYERS = listOf(L_COV, L_AREA, L_AREA_LINE, L_SW_SEL, L_SW_OTHER, L_SW_TODO, L_SW_DONE, L_SW_NEXT, L_SW_PT, L_DRAFT_LINE, L_DRAFT_PT)
    }
}

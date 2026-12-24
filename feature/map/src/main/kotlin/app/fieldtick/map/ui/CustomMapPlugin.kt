package app.fieldtick.map.ui

import android.graphics.RectF
import app.fieldtick.map.CustomMapGeoJson
import app.fieldtick.map.GeoJsonBuilder
import app.fieldtick.map.LatLon
import app.fieldtick.map.OverlayGeoJson
import app.fieldtick.model.CustomMapLayer
import app.fieldtick.model.CustomMapPoint
import app.fieldtick.model.CustomMapStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.expressions.Expression.get
import org.maplibre.android.style.expressions.Expression.literal
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonOptions
import org.maplibre.android.style.sources.GeoJsonSource

/** Reusable renderer for imported/user-created points, areas, routes and tracks. */
class CustomMapPlugin : MapOverlayPlugin {
    private var style: Style? = null
    private var anchorId: String? = null
    private var payload: String = GeoJsonBuilder.EMPTY
    private var layers: List<CustomMapLayer> = emptyList()

    var visible: Boolean = true
        set(value) {
            if (field != value) {
                field = value
                applyVisibility()
            }
        }

    var onFeatureClick: (featureId: String, layerName: String) -> Unit = { _, _ -> }

    /** Builds off the main thread, then atomically replaces the retained payload. */
    suspend fun update(newLayers: List<CustomMapLayer>) {
        layers = newLayers
        val json = withContext(Dispatchers.Default) { CustomMapGeoJson.layers(newLayers) }
        setPayload(json)
    }

    fun setPayload(json: String) {
        if (payload == json) return
        payload = json
        val st = style ?: return
        if (!st.isFullyLoaded) return
        st.getSourceAs<GeoJsonSource>(SRC)?.setGeoJson(json)
    }

    override fun install(map: MapLibreMap, style: Style, belowLayerId: String) {
        this.style = style
        anchorId = belowLayerId
        if (!style.isFullyLoaded || style.getSource(SRC) != null) return
        style.addSource(GeoJsonSource(SRC, payload, GeoJsonOptions().withTolerance(0.375f).withBuffer(32)))
        val anchor = belowLayerId.takeIf { style.getLayer(it) != null }
        val color = Expression.toColor(get(OverlayGeoJson.P_COLOR))
        val width = Expression.toNumber(get(CustomMapGeoJson.P_WIDTH))
        val opacity = Expression.toNumber(get(OverlayGeoJson.P_OPACITY))
        val fillOpacity = Expression.product(opacity, literal(0.28f))
        val newLayers = ArrayList<Layer>()
        newLayers += FillLayer(L_AREA_FILL, SRC).withProperties(
            PropertyFactory.fillColor(color),
            PropertyFactory.fillOpacity(fillOpacity),
            PropertyFactory.fillAntialias(false),
        ).also { it.setFilter(Expression.eq(Expression.geometryType(), literal("Polygon"))) }
        newLayers += LineLayer(L_AREA_OUTLINE, SRC).withProperties(
            PropertyFactory.lineColor(color),
            PropertyFactory.lineWidth(width),
            PropertyFactory.lineOpacity(opacity),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
        ).also { it.setFilter(Expression.eq(Expression.geometryType(), literal("Polygon"))) }
        newLayers += lineLayer(L_LINE_SOLID, color, width, opacity, "solid", null)
        newLayers += lineLayer(L_LINE_DASHED, color, width, opacity, "dashed", arrayOf(2f, 2f))
        newLayers += lineLayer(L_LINE_DOTTED, color, width, opacity, "dotted", arrayOf(0.1f, 2f))
        newLayers += CircleLayer(L_POINTS, SRC).withProperties(
            PropertyFactory.circleRadius(8f),
            PropertyFactory.circleColor(color),
            PropertyFactory.circleOpacity(opacity),
            PropertyFactory.circleStrokeColor("#ffffff"),
            PropertyFactory.circleStrokeWidth(2.5f),
        ).also { it.setFilter(Expression.eq(Expression.geometryType(), literal("Point"))) }
        for (layer in newLayers) {
            if (anchor != null) style.addLayerBelow(layer, anchor) else style.addLayer(layer)
        }
        applyVisibility()
    }

    private fun lineLayer(id: String, color: Expression, width: Expression, opacity: Expression, styleName: String, dash: Array<Float>?): LineLayer =
        LineLayer(id, SRC).withProperties(
            PropertyFactory.lineColor(color),
            PropertyFactory.lineWidth(width),
            PropertyFactory.lineOpacity(opacity),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            *if (dash != null) arrayOf(PropertyFactory.lineDasharray(dash)) else emptyArray(),
        ).also { it.setFilter(Expression.eq(get(CustomMapGeoJson.P_LINE_STYLE), literal(styleName))) }

    override fun detach() {
        style = null
        anchorId = null
    }

    override fun onMapClick(map: MapLibreMap, latLng: LatLng, density: Float): Boolean {
        if (!visible) return false
        val st = style ?: return false
        val pt = map.projection.toScreenLocation(latLng)
        val r = 22f * density
        val hits = map.queryRenderedFeatures(RectF(pt.x - r, pt.y - r, pt.x + r, pt.y + r), L_POINTS)
        val hit = hits.firstOrNull { it.hasProperty(CustomMapGeoJson.P_ID) } ?: return false
        onFeatureClick(
            hit.getStringProperty(CustomMapGeoJson.P_ID),
            hit.getStringProperty(CustomMapGeoJson.P_LAYER).orEmpty(),
        )
        return true
    }

    override fun schematic(): MapOverlayPlugin.Schematic {
        if (!visible) return MapOverlayPlugin.Schematic.EMPTY
        val marks = ArrayList<MapOverlayPlugin.SchematicMark>()
        val lines = ArrayList<MapOverlayPlugin.SchematicLine>()
        for (layer in layers) {
            if (layer.style.hidden) continue
            for (point in layer.waypoints) {
                if (!point.isValid) continue
                val style = point.style.takeIf { it.color != null } ?: layer.pointGroups[point.type] ?: layer.style
                marks += MapOverlayPlugin.SchematicMark(
                    LatLon(point.lat, point.lon), argb(style, "#d97706"), MapOverlayPlugin.Shape.CIRCLE,
                )
            }
            for (path in layer.routes + layer.tracks) {
                val style = layer.style.let { base -> path.style.copy(color = path.style.color ?: base.color) }
                for (segment in path.segments) {
                    val points = segment.points.filter { it.isValid }
                    if (points.size < 2) continue
                    val color = argb(style, "#1a73e8")
                    lines += MapOverlayPlugin.SchematicLine(
                        points.map { LatLon(it.lat, it.lon) }, List(points.size) { color },
                    )
                }
            }
            for (area in layer.areas) for (ring in area.rings) {
                val points = ring.filter { it.isValid }
                if (points.size < 2) continue
                val color = argb(layer.style.let { base -> area.style.copy(color = area.style.color ?: base.color) }, "#388e3c")
                lines += MapOverlayPlugin.SchematicLine(
                    points.map { LatLon(it.lat, it.lon) }, List(points.size) { color },
                )
            }
        }
        return MapOverlayPlugin.Schematic(marks, lines)
    }

    private fun applyVisibility() {
        val st = style ?: return
        if (!st.isFullyLoaded) return
        val visibility = if (visible) Property.VISIBLE else Property.NONE
        for (id in ALL_LAYERS) st.getLayer(id)?.setProperties(PropertyFactory.visibility(visibility))
    }

    private fun argb(style: CustomMapStyle, fallback: String): Int =
        runCatching { android.graphics.Color.parseColor(CustomMapGeoJson.colorHex(style.color, fallback)) }.getOrDefault(0xff888888.toInt())

    companion object {
        const val SRC = "ft-custom-layer"
        const val L_AREA_FILL = "ft-custom-area-fill"
        const val L_AREA_OUTLINE = "ft-custom-area-outline"
        const val L_LINE_SOLID = "ft-custom-line-solid"
        const val L_LINE_DASHED = "ft-custom-line-dashed"
        const val L_LINE_DOTTED = "ft-custom-line-dotted"
        const val L_POINTS = "ft-custom-points"
        private val ALL_LAYERS = listOf(L_AREA_FILL, L_AREA_OUTLINE, L_LINE_SOLID, L_LINE_DASHED, L_LINE_DOTTED, L_POINTS)
    }
}

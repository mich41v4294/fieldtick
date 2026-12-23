package app.fieldtick.zhava.ui

import android.graphics.PointF
import android.graphics.RectF
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import app.fieldtick.map.BaseMap
import app.fieldtick.map.GeoJsonBuilder
import app.fieldtick.map.LatLon
import app.fieldtick.map.MapPosition
import app.fieldtick.map.MapViewport
import app.fieldtick.map.ui.MapLibreHost
import app.fieldtick.map.ui.SurveyMapController
import app.fieldtick.zhava.data.RouteSample
import app.fieldtick.zhava.data.ZhavaColors
import app.fieldtick.zhava.data.ZhavaGeoJson
import app.fieldtick.zhava.data.ZhavaPoint
import app.fieldtick.zhava.data.ZhavaStation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.expressions.Expression.get
import org.maplibre.android.style.expressions.Expression.has
import org.maplibre.android.style.expressions.Expression.literal
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.HeatmapLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonOptions
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Point

/** Everything the map renderer needs. */
class ZhavaMapParams(
    val baseMap: BaseMap,
    val points: List<ZhavaPoint>,
    val stations: List<ZhavaStation>,
    val heatmap: Boolean,
    val selectedLatLon: LatLon?,
    val routeSamples: List<RouteSample>?,
    val position: MapPosition?,
    val colors: ZhavaColors,
    val controller: SurveyMapController,
    val initialCenter: LatLon,
    val initialZoom: Double,
    val onPointClick: (Long) -> Unit,
    val onStationClick: (Long) -> Unit,
    val onEmptyClick: () -> Unit,
    val onViewport: (MapViewport) -> Unit,
)

/** The renderer (MapLibre in the app; a schematic in tests and previews, where GL is unavailable). */
val LocalZhavaMapSurface = staticCompositionLocalOf<@Composable (ZhavaMapParams, Modifier) -> Unit> {
    { p, m -> DefaultZhavaMapSurface(p, m) }
}

@Composable
private fun DefaultZhavaMapSurface(p: ZhavaMapParams, modifier: Modifier) {
    if (LocalInspectionMode.current) ZhavaSchematicMap(p, modifier) else ZhavaMapLibreSurface(p, modifier)
}

@Composable
private fun ZhavaMapLibreSurface(p: ZhavaMapParams, modifier: Modifier) {
    val density = LocalDensity.current.density
    val layers = remember { ZhavaLayers() }
    val pointClick by rememberUpdatedState(p.onPointClick)
    val stationClick by rememberUpdatedState(p.onStationClick)
    val emptyClick by rememberUpdatedState(p.onEmptyClick)
    var styleGeneration by remember { mutableStateOf(0) }

    MapLibreHost(
        baseMap = p.baseMap,
        modifier = modifier,
        controller = p.controller,
        initialCenter = p.initialCenter,
        initialZoom = p.initialZoom,
        onStyleLoaded = { _, style ->
            layers.install(style, p.colors)
            styleGeneration++
        },
        onViewportChange = p.onViewport,
        onMapClick = { map, latLng -> layers.onClick(map, latLng, density, pointClick, stationClick, emptyClick) },
    )
    LaunchedEffect(styleGeneration, p.colors) { layers.recolor(p.colors) }
    LaunchedEffect(styleGeneration, p.points, p.colors) {
        val json = withContext(Dispatchers.Default) { ZhavaGeoJson.points(p.points, p.colors) }
        layers.set(ZhavaLayers.SRC_POINTS, json)
        layers.set(ZhavaLayers.SRC_HEAT, json)
    }
    LaunchedEffect(styleGeneration, p.stations, p.colors) {
        layers.set(ZhavaLayers.SRC_STATIONS, ZhavaGeoJson.stations(p.stations, p.colors))
    }
    LaunchedEffect(styleGeneration, p.routeSamples, p.colors) {
        val json = p.routeSamples?.let { s -> withContext(Dispatchers.Default) { ZhavaGeoJson.route(s, p.colors) } } ?: GeoJsonBuilder.EMPTY
        layers.set(ZhavaLayers.SRC_ROUTE, json)
    }
    LaunchedEffect(styleGeneration, p.selectedLatLon) {
        val s = p.selectedLatLon
        layers.set(ZhavaLayers.SRC_SELECTED, if (s == null) GeoJsonBuilder.EMPTY else ZhavaGeoJson.single(s.lat, s.lon, "#1a73e8"))
    }
    LaunchedEffect(styleGeneration, p.position) {
        val pos = p.position
        layers.set(ZhavaLayers.SRC_ME, if (pos == null) GeoJsonBuilder.EMPTY else ZhavaGeoJson.single(pos.lat, pos.lon, if (pos.stale) "#80868b" else "#1a73e8"))
    }
    LaunchedEffect(styleGeneration, p.heatmap) { layers.heatmap = p.heatmap }
}

/**
 * Sources and layers of the viewer on top of any base style. Re-installed on each style load with the
 * last payloads (a base-map switch starts from an empty style).
 */
internal class ZhavaLayers {
    private var style: Style? = null
    private val payloads = HashMap<String, String>()
    private var colors: ZhavaColors? = null

    var heatmap: Boolean = false
        set(v) { field = v; applyVisibility() }

    fun install(style: Style, colors: ZhavaColors) {
        this.style = style
        this.colors = colors
        if (!style.isFullyLoaded) return
        style.addSource(GeoJsonSource(SRC_HEAT, payloads[SRC_HEAT] ?: GeoJsonBuilder.EMPTY, GeoJsonOptions().withTolerance(0.4f)))
        style.addSource(
            GeoJsonSource(
                SRC_POINTS,
                payloads[SRC_POINTS] ?: GeoJsonBuilder.EMPTY,
                GeoJsonOptions()
                    .withCluster(true)
                    .withClusterMaxZoom(CLUSTER_MAX_ZOOM)
                    .withClusterRadius(46)
                    .withClusterProperty(P_MAXV, literal("max"), get(ZhavaGeoJson.P_VALUE)),
            ),
        )
        for (id in listOf(SRC_STATIONS, SRC_ROUTE, SRC_SELECTED, SRC_ME)) {
            style.addSource(GeoJsonSource(id, payloads[id] ?: GeoJsonBuilder.EMPTY, GeoJsonOptions().withTolerance(0.3f)))
        }
        addLayers(style, colors, hasGlyphs = runCatching { style.json.contains("\"glyphs\"") }.getOrDefault(false))
        applyVisibility()
    }

    fun recolor(newColors: ZhavaColors) {
        val st = style ?: return
        if (colors == newColors || !st.isFullyLoaded) return
        colors = newColors
        st.getLayer(L_CLUSTER)?.setProperties(PropertyFactory.circleColor(clusterColor(newColors)))
    }

    fun set(src: String, json: String) {
        if (payloads[src] == json) return
        payloads[src] = json
        val st = style ?: return
        if (!st.isFullyLoaded) return
        st.getSourceAs<GeoJsonSource>(src)?.setGeoJson(json)
    }

    fun onClick(
        map: MapLibreMap,
        latLng: LatLng,
        density: Float,
        onPoint: (Long) -> Unit,
        onStation: (Long) -> Unit,
        onEmpty: () -> Unit,
    ): Boolean {
        val st = style ?: return false
        val pt: PointF = map.projection.toScreenLocation(latLng)
        val r = 22f * density
        val hits = map.queryRenderedFeatures(RectF(pt.x - r, pt.y - r, pt.x + r, pt.y + r), L_STATIONS, L_POINTS, L_HEAT_POINTS, L_CLUSTER)
        if (hits.isEmpty()) {
            onEmpty()
            return false
        }
        // Prefer the feature nearest to the finger.
        val f = hits.minByOrNull { h ->
            val g = h.geometry() as? Point ?: return@minByOrNull Float.MAX_VALUE
            val s = map.projection.toScreenLocation(LatLng(g.latitude(), g.longitude()))
            (s.x - pt.x) * (s.x - pt.x) + (s.y - pt.y) * (s.y - pt.y)
        } ?: return false
        if (f.hasProperty("point_count")) {
            val src = st.getSourceAs<GeoJsonSource>(SRC_POINTS) ?: return true
            val g = f.geometry() as? Point ?: return true
            val zoom = runCatching { src.getClusterExpansionZoom(f).toDouble() }.getOrDefault(map.cameraPosition.zoom + 2)
            map.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(g.latitude(), g.longitude()), zoom.coerceAtMost(18.0) + 0.3), 450)
            return true
        }
        val id = runCatching { f.getNumberProperty(ZhavaGeoJson.P_ID)?.toLong() }.getOrNull() ?: return false
        when (runCatching { f.getStringProperty(ZhavaGeoJson.P_KIND) }.getOrNull()) {
            ZhavaGeoJson.KIND_STATION -> onStation(id)
            else -> onPoint(id)
        }
        return true
    }

    private fun applyVisibility() {
        val st = style ?: return
        if (!st.isFullyLoaded) return
        fun vis(id: String, on: Boolean) =
            st.getLayer(id)?.setProperties(PropertyFactory.visibility(if (on) Property.VISIBLE else Property.NONE))
        vis(L_HEAT, heatmap)
        vis(L_HEAT_POINTS, heatmap)
        vis(L_CLUSTER, !heatmap)
        vis(L_CLUSTER_COUNT, !heatmap)
        vis(L_POINTS, !heatmap)
    }

    private fun clusterColor(c: ZhavaColors): Expression {
        val stops = c.stops().map { (v, hex) -> Expression.stop(v, Expression.color(android.graphics.Color.parseColor(hex))) }
        return Expression.interpolate(Expression.linear(), get(P_MAXV), *stops.toTypedArray())
    }

    private fun addLayers(st: Style, c: ZhavaColors, hasGlyphs: Boolean) {
        val color = Expression.toColor(get(ZhavaGeoJson.P_COLOR))
        val isCluster = has("point_count")
        val zoom = Expression.zoom()
        // Heat-map (client-side, from the same cached list).
        st.addLayer(
            HeatmapLayer(L_HEAT, SRC_HEAT).withProperties(
                PropertyFactory.heatmapWeight(get(ZhavaGeoJson.P_WEIGHT)),
                PropertyFactory.heatmapIntensity(Expression.interpolate(Expression.linear(), zoom, Expression.stop(5, 0.6f), Expression.stop(13, 2.2f))),
                PropertyFactory.heatmapRadius(Expression.interpolate(Expression.linear(), zoom, Expression.stop(5, 6f), Expression.stop(10, 18f), Expression.stop(15, 34f))),
                PropertyFactory.heatmapOpacity(Expression.interpolate(Expression.linear(), zoom, Expression.stop(12, 0.85f), Expression.stop(15.5, 0.25f))),
                PropertyFactory.heatmapColor(
                    Expression.interpolate(
                        Expression.linear(), Expression.heatmapDensity(),
                        Expression.stop(0.0, Expression.rgba(0, 0, 0, 0)),
                        Expression.stop(0.12, Expression.color(c.argb(0.12))),
                        Expression.stop(0.35, Expression.color(c.argb(0.35))),
                        Expression.stop(0.6, Expression.color(c.argb(1.2))),
                        Expression.stop(0.85, Expression.color(c.argb(12.0))),
                        Expression.stop(1.0, Expression.color(c.argb(150.0))),
                    ),
                ),
            ),
        )
        // Route of the selection.
        st.addLayer(
            LineLayer(L_ROUTE_CASING, SRC_ROUTE).withProperties(
                PropertyFactory.lineColor("#ffffff"),
                PropertyFactory.lineOpacity(0.9f),
                PropertyFactory.lineWidth(Expression.interpolate(Expression.linear(), zoom, Expression.stop(8, 4f), Expression.stop(17, 10f))),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            ),
        )
        st.addLayer(
            LineLayer(L_ROUTE, SRC_ROUTE).withProperties(
                PropertyFactory.lineColor(color),
                PropertyFactory.lineWidth(Expression.interpolate(Expression.linear(), zoom, Expression.stop(8, 2.5f), Expression.stop(17, 6.5f))),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            ),
        )
        // Selection halo below the markers.
        st.addLayer(
            CircleLayer(L_SELECTED, SRC_SELECTED).withProperties(
                PropertyFactory.circleRadius(22f),
                PropertyFactory.circleColor("#1a73e8"),
                PropertyFactory.circleOpacity(0.22f),
                PropertyFactory.circleStrokeColor("#1a73e8"),
                PropertyFactory.circleStrokeWidth(2.5f),
            ),
        )
        // Clusters: colour = hottest member, size = member count.
        st.addLayer(
            CircleLayer(L_CLUSTER, SRC_POINTS).withProperties(
                PropertyFactory.circleColor(clusterColor(c)),
                PropertyFactory.circleRadius(Expression.step(get("point_count"), literal(15f), Expression.stop(10, 19f), Expression.stop(50, 23f), Expression.stop(250, 28f))),
                PropertyFactory.circleOpacity(0.92f),
                PropertyFactory.circleStrokeColor("#ffffff"),
                PropertyFactory.circleStrokeWidth(2.5f),
            ).also { it.setFilter(isCluster) },
        )
        if (hasGlyphs) {
            st.addLayer(
                SymbolLayer(L_CLUSTER_COUNT, SRC_POINTS).withProperties(
                    PropertyFactory.textField(Expression.toString(get("point_count_abbreviated"))),
                    PropertyFactory.textSize(12.5f),
                    PropertyFactory.textColor("#ffffff"),
                    PropertyFactory.textHaloColor("#66000000"),
                    PropertyFactory.textHaloWidth(1.2f),
                    PropertyFactory.textAllowOverlap(true),
                    PropertyFactory.textIgnorePlacement(true),
                ).also { it.setFilter(isCluster) },
            )
        }
        val pointRadius = Expression.interpolate(Expression.linear(), zoom, Expression.stop(10, 6f), Expression.stop(16, 9f))
        val photoStroke = Expression.switchCase(Expression.eq(get(ZhavaGeoJson.P_PHOTO), literal(true)), literal(3.5f), literal(2f))
        st.addLayer(
            CircleLayer(L_POINTS, SRC_POINTS).withProperties(
                PropertyFactory.circleColor(color),
                PropertyFactory.circleRadius(pointRadius),
                PropertyFactory.circleStrokeColor("#ffffff"),
                PropertyFactory.circleStrokeWidth(photoStroke),
            ).also { it.setFilter(Expression.not(isCluster)) },
        )
        st.addLayer(
            CircleLayer(L_HEAT_POINTS, SRC_HEAT).withProperties(
                PropertyFactory.circleColor(color),
                PropertyFactory.circleRadius(pointRadius),
                PropertyFactory.circleStrokeColor("#ffffff"),
                PropertyFactory.circleStrokeWidth(photoStroke),
                PropertyFactory.circleOpacity(Expression.interpolate(Expression.linear(), zoom, Expression.stop(12.5, 0f), Expression.stop(14, 1f))),
                PropertyFactory.circleStrokeOpacity(Expression.interpolate(Expression.linear(), zoom, Expression.stop(12.5, 0f), Expression.stop(14, 1f))),
            ),
        )
        // Monitoring stations: white ring + blue outline, value colour inside.
        st.addLayer(
            CircleLayer(L_STATIONS_RING, SRC_STATIONS).withProperties(
                PropertyFactory.circleRadius(13f),
                PropertyFactory.circleColor("#ffffff"),
                PropertyFactory.circleStrokeColor(STATION_BLUE),
                PropertyFactory.circleStrokeWidth(3f),
            ),
        )
        st.addLayer(
            CircleLayer(L_STATIONS, SRC_STATIONS).withProperties(
                PropertyFactory.circleRadius(7f),
                PropertyFactory.circleColor(color),
            ),
        )
        // Me.
        st.addLayer(
            CircleLayer(L_ME, SRC_ME).withProperties(
                PropertyFactory.circleRadius(8f),
                PropertyFactory.circleColor(color),
                PropertyFactory.circleStrokeColor("#ffffff"),
                PropertyFactory.circleStrokeWidth(3f),
            ),
        )
    }

    companion object {
        const val SRC_POINTS = "zm-points"
        const val SRC_HEAT = "zm-points-heat"
        const val SRC_STATIONS = "zm-stations"
        const val SRC_ROUTE = "zm-route"
        const val SRC_SELECTED = "zm-selected"
        const val SRC_ME = "zm-me"

        const val L_HEAT = "zm-heat"
        const val L_HEAT_POINTS = "zm-heat-points"
        const val L_ROUTE_CASING = "zm-route-casing"
        const val L_ROUTE = "zm-route-line"
        const val L_SELECTED = "zm-selected-halo"
        const val L_CLUSTER = "zm-clusters"
        const val L_CLUSTER_COUNT = "zm-cluster-count"
        const val L_POINTS = "zm-points-dot"
        const val L_STATIONS_RING = "zm-stations-ring"
        const val L_STATIONS = "zm-stations-dot"
        const val L_ME = "zm-me-dot"

        const val P_MAXV = "maxv"
        const val CLUSTER_MAX_ZOOM = 13
        const val STATION_BLUE = "#1a73e8"
    }
}

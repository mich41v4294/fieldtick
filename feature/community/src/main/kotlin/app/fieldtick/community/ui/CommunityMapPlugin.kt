package app.fieldtick.community.ui

import android.graphics.Bitmap
import android.graphics.PointF
import android.graphics.RectF
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.core.graphics.createBitmap
import app.fieldtick.map.DoseColorScale
import app.fieldtick.map.GeoJsonBuilder
import app.fieldtick.map.LatLon
import app.fieldtick.map.ui.MapOverlayPlugin
import app.fieldtick.community.data.CommunityArea
import app.fieldtick.community.data.CommunityAreas
import app.fieldtick.community.data.CommunityRouteDetail
import app.fieldtick.community.data.CommunityColors
import app.fieldtick.community.data.CommunityGeoJson
import app.fieldtick.community.data.CommunityPoint
import app.fieldtick.community.data.CommunityStation
import app.fieldtick.community.data.MarkerShape
import app.fieldtick.community.data.SourceInfo
import app.fieldtick.model.Argb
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
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.HeatmapLayer
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonOptions
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Point

/** Theme colours the layer uses (from MaterialTheme; never hard-coded). */
data class CommunityMapTheme(val outlineArgb: Int, val selectionArgb: Int, val labelArgb: Int, val areaArgb: Int = selectionArgb)

/**
 * One community source's layer, drawn inside the Map tab's own map ([app.fieldtick.map.ui.SurveyMap])
 * below the user's track, finds and position.
 *
 * Visual language: the same dose colours as the user's own finds (from the app's [DoseColorScale]),
 * but each source has its own point shape ([SourceInfo.pointShape]: Žhavá místa and Safecast
 * hexagons; own finds never use a hexagon) and monitoring stations are rounded squares (own finds are circles), outlined in the
 * theme surface colour. Groups of points are circles with a count, coloured by their hottest member.
 * Values in counts without a documented conversion are grey. All payloads are kept and re-applied
 * on every style load. Loaded routes are drawn together below the app's own content; the open route
 * is emphasised, and a source can add a dashed line as a second identity cue beyond colour.
 */
class CommunityMapPlugin(val info: SourceInfo, private val density: Float) : MapOverlayPlugin {
    var onPointClick: (Long) -> Unit = {}
    var onStationClick: (Long) -> Unit = {}
    var onRouteClick: (Long) -> Unit = {}
    var onAreaClick: (Long) -> Unit = {}

    private var style: Style? = null
    private val payloads = HashMap<String, String>()
    private var theme: CommunityMapTheme? = null
    private var colors: CommunityColors = CommunityColors()

    // Last data, for the schematic renderer.
    private var points: List<CommunityPoint> = emptyList()
    private var stations: List<CommunityStation> = emptyList()
    private var routes: List<CommunityRouteDetail> = emptyList()
    private var selectedRouteId: Long? = null
    private var areas: List<CommunityArea> = emptyList()
    private var selected: LatLon? = null

    var visible: Boolean = true
        set(v) { if (field != v) { field = v; applyVisibility() } }

    var heatmap: Boolean = false
        set(v) { if (field != v) { field = v; applyVisibility() } }

    private var anchorId: String? = null

    // The sample scrubbed on the open route's profile chart (position, colour), for the halo and
    // the schematic renderer.
    private var scrubAt: LatLon? = null
    private var scrubArgb: Int = 0xFF888888.toInt()

    override fun install(map: MapLibreMap, style: Style, belowLayerId: String) {
        this.style = style
        anchorId = belowLayerId
        if (!style.isFullyLoaded) return
        val t = theme ?: return
        installSourcesAndLayers(style, t, belowLayerId)
    }

    override fun detach() {
        style = null
    }

    /** Theme or colour-scale change: re-create the layers with the new colours. */
    fun setTheme(t: CommunityMapTheme, c: CommunityColors) {
        if (t == theme && c == colors) return
        val reinstall = theme != null
        theme = t
        colors = c
        val st = style ?: return
        if (!st.isFullyLoaded) return
        if (reinstall) {
            for (id in ALL_LAYERS) st.getLayer(id)?.let { st.removeLayer(it) }
            for (id in ALL_SOURCES) st.getSource(id)?.let { st.removeSource(it) }
        }
        installSourcesAndLayers(st, t, anchorId ?: app.fieldtick.map.ui.SurveyMapLayers.BELOW_OWN_CONTENT)
    }

    private fun installSourcesAndLayers(st: Style, t: CommunityMapTheme, anchorId: String) {
        if (st.getSource(SRC_POINTS) != null) return
        st.addImage(IMG_POINT, when (info.pointShape) { MarkerShape.DIAMOND -> diamondSdf(); MarkerShape.HEXAGON -> hexagonSdf(); MarkerShape.SQUARE -> squareSdf() }, true)
        st.addImage(IMG_SQUARE, squareSdf(), true)
        st.addSource(GeoJsonSource(SRC_HEAT, payloads[SRC_HEAT] ?: GeoJsonBuilder.EMPTY, GeoJsonOptions().withTolerance(0.4f)))
        st.addSource(
            GeoJsonSource(
                SRC_POINTS, payloads[SRC_POINTS] ?: GeoJsonBuilder.EMPTY,
                GeoJsonOptions().withCluster(true).withClusterMaxZoom(CLUSTER_MAX_ZOOM).withClusterRadius(46)
                    .withClusterProperty(P_MAXV, literal("max"), get(CommunityGeoJson.P_VALUE)),
            ),
        )
        for (id in listOf(SRC_AREAS, SRC_AREA_LABELS, SRC_STATIONS, SRC_ROUTE, SRC_SELECTED, SRC_SCRUB)) {
            st.addSource(GeoJsonSource(id, payloads[id] ?: GeoJsonBuilder.EMPTY, GeoJsonOptions().withTolerance(0.3f)))
        }
        val hasGlyphs = runCatching { st.json.contains("\"glyphs\"") }.getOrDefault(false)
        val anchor = anchorId.takeIf { st.getLayer(it) != null }
        layers(t, hasGlyphs).forEach { if (anchor != null) st.addLayerBelow(it, anchor) else st.addLayer(it) }
        applyVisibility()
    }

    fun setPoints(list: List<CommunityPoint>, json: String) {
        points = list
        set(SRC_POINTS, json)
        set(SRC_HEAT, json)
    }

    fun setStations(list: List<CommunityStation>, json: String) {
        stations = list
        set(SRC_STATIONS, json)
    }

    fun setRoutes(routes: List<CommunityRouteDetail>, selectedId: Long?, json: String) {
        this.routes = routes
        selectedRouteId = selectedId
        set(SRC_ROUTE, json)
    }

    /** Community-drawn areas (already filtered: empty while hidden); [polygons] and [labels] are their GeoJSON. */
    fun setAreas(list: List<CommunityArea>, polygons: String, labels: String) {
        areas = list
        set(SRC_AREAS, polygons)
        set(SRC_AREA_LABELS, labels)
    }

    fun setSelected(at: LatLon?) {
        selected = at
        set(SRC_SELECTED, if (at == null) GeoJsonBuilder.EMPTY else GeoJsonBuilder(128).point(at.lat, at.lon).build())
    }

    /**
     * The sample scrubbed on the open route's dose-along-route chart: a halo on the route line,
     * the community twin of the session chart's map marker. [doseMicroSvH] colours the dot.
     */
    fun setScrubbed(at: LatLon?, doseMicroSvH: Double?) {
        scrubAt = at
        scrubArgb = doseMicroSvH?.let { colors.argb(it) } ?: 0xFF888888.toInt()
        set(SRC_SCRUB, if (at == null) GeoJsonBuilder.EMPTY else GeoJsonBuilder(128).point(at.lat, at.lon).build())
    }

    private fun set(src: String, json: String) {
        if (payloads[src] == json) return
        payloads[src] = json
        val st = style ?: return
        if (!st.isFullyLoaded) return
        st.getSourceAs<GeoJsonSource>(src)?.setGeoJson(json)
    }

    override fun onMapClick(map: MapLibreMap, latLng: LatLng, density: Float): Boolean {
        val st = style ?: return false
        if (!visible) return false
        val pt: PointF = map.projection.toScreenLocation(latLng)
        val r = 22f * density
        val bounds = RectF(pt.x - r, pt.y - r, pt.x + r, pt.y + r)
        val hits = map.queryRenderedFeatures(bounds, L_STATIONS, L_POINTS, L_HEAT_POINTS, L_CLUSTER)
        if (hits.isNotEmpty()) {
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
            val id = runCatching { f.getNumberProperty(CommunityGeoJson.P_ID)?.toLong() }.getOrNull() ?: return false
            when (runCatching { f.getStringProperty(CommunityGeoJson.P_KIND) }.getOrNull()) {
                CommunityGeoJson.KIND_STATION -> onStationClick(id)
                else -> onPointClick(id)
            }
            return true
        }
        // Points keep priority; a route is a second, explicit way into the existing detail sheet.
        val route = map.queryRenderedFeatures(bounds, L_ROUTE).firstOrNull()
        val routeId = route?.let { runCatching { it.getNumberProperty(CommunityGeoJson.P_ROUTE_ID)?.toLong() }.getOrNull() }
        if (routeId != null) {
            onRouteClick(routeId)
            return true
        }
        // An area is the last, widest target: the smallest area under the finger wins.
        val area = CommunityAreas.hitTest(areas, LatLon(latLng.latitude, latLng.longitude)).firstOrNull() ?: return false
        onAreaClick(area.id)
        return true
    }

    override fun schematic(): MapOverlayPlugin.Schematic {
        if (!visible) return MapOverlayPlugin.Schematic.EMPTY
        val marks = ArrayList<MapOverlayPlugin.SchematicMark>()
        val shape = when (info.pointShape) { MarkerShape.DIAMOND -> MapOverlayPlugin.Shape.DIAMOND; MarkerShape.HEXAGON -> MapOverlayPlugin.Shape.HEXAGON; MarkerShape.SQUARE -> MapOverlayPlugin.Shape.SQUARE }
        for (p in points) marks += MapOverlayPlugin.SchematicMark(LatLon(p.lat, p.lon), colors.argb(p.reading.microSvH), shape, selected?.let { it.lat == p.lat && it.lon == p.lon } == true)
        for (s in stations) marks += MapOverlayPlugin.SchematicMark(LatLon(s.lat, s.lon), colors.argb(s.latest?.microSvH), MapOverlayPlugin.Shape.SQUARE, selected?.let { it.lat == s.lat && it.lon == s.lon } == true)
        val lines = routes.mapNotNull { r ->
            val samples = r.samples
            if (samples.size < 2) return@mapNotNull null
            MapOverlayPlugin.SchematicLine(
                points = samples.map { LatLon(it.lat, it.lon) },
                argb = samples.indices.map { i -> colors.argb(if (i == 0) samples[0].microSvH else maxOf(samples[i - 1].microSvH, samples[i].microSvH)) },
                dashed = info.routeLineDashed,
                selected = r.id == selectedRouteId,
            )
        }
        val areaLines = areas.flatMap { a ->
            a.rings.map { ring ->
                val closedRing = ring + ring.first()
                MapOverlayPlugin.SchematicLine(closedRing, closedRing.map { theme?.areaArgb ?: 0xFF888888.toInt() }, dashed = true)
            }
        }
        // The scrubbed route sample sits on the line: a selected mark draws the halo around it.
        scrubAt?.let { at ->
            marks += MapOverlayPlugin.SchematicMark(at, scrubArgb, MapOverlayPlugin.Shape.CIRCLE, selected = true)
        }
        return MapOverlayPlugin.Schematic(marks, areaLines + lines)
    }

    private fun applyVisibility() {
        val st = style ?: return
        if (!st.isFullyLoaded) return
        fun vis(id: String, on: Boolean) =
            st.getLayer(id)?.setProperties(PropertyFactory.visibility(if (on && visible) Property.VISIBLE else Property.NONE))
        vis(L_HEAT, heatmap)
        vis(L_HEAT_POINTS, heatmap)
        vis(L_CLUSTER, !heatmap)
        vis(L_CLUSTER_COUNT, !heatmap)
        vis(L_POINTS, !heatmap)
        for (id in listOf(L_AREA_FILL, L_AREA_LINE, L_AREA_LABEL, L_ROUTE_CASING, L_ROUTE, L_SCRUB, L_SELECTED, L_STATIONS)) vis(id, true)
    }

    private fun layers(t: CommunityMapTheme, hasGlyphs: Boolean): List<Layer> {
        val c = colors
        val color = Expression.toColor(get(CommunityGeoJson.P_COLOR))
        val isCluster = has("point_count")
        val zoom = Expression.zoom()
        val outline = Argb.hex(t.outlineArgb)
        val sel = Argb.hex(t.selectionArgb)
        val stops = c.stops().map { (v, h) -> Expression.stop(v, Expression.color(android.graphics.Color.parseColor(h))) }
        val out = ArrayList<Layer>()
        // Community areas draw first, i.e. below everything else of this layer.
        val areaColor = Argb.hex(t.areaArgb)
        val areaSel = Expression.eq(get(CommunityAreas.P_SELECTED), literal(true))
        out += FillLayer(L_AREA_FILL, SRC_AREAS).withProperties(
            PropertyFactory.fillColor(areaColor),
            PropertyFactory.fillOpacity(Expression.switchCase(areaSel, literal(0.30f), literal(0.14f))),
        )
        out += LineLayer(L_AREA_LINE, SRC_AREAS).withProperties(
            PropertyFactory.lineColor(areaColor),
            PropertyFactory.lineWidth(Expression.switchCase(areaSel, literal(3.5f), literal(2f))),
            // Dashed, so the outline differs from routes and from the user's own coverage areas without relying on colour.
            PropertyFactory.lineDasharray(arrayOf(3f, 2f)),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
        )
        if (hasGlyphs) {
            out += SymbolLayer(L_AREA_LABEL, SRC_AREA_LABELS).withProperties(
                PropertyFactory.textField(Expression.toString(get(CommunityAreas.P_NAME))),
                PropertyFactory.textSize(12f),
                PropertyFactory.textFont(arrayOf("Noto Sans Regular")),
                PropertyFactory.textColor(areaColor),
                PropertyFactory.textHaloColor(outline),
                PropertyFactory.textHaloWidth(1.6f),
                PropertyFactory.textMaxWidth(8f),
            ).also { it.minZoom = AREA_LABEL_MIN_ZOOM }
        }
        out += HeatmapLayer(L_HEAT, SRC_HEAT).withProperties(
            PropertyFactory.heatmapWeight(get(CommunityGeoJson.P_WEIGHT)),
            PropertyFactory.heatmapIntensity(Expression.interpolate(Expression.linear(), zoom, Expression.stop(5, 0.6f), Expression.stop(13, 2.2f))),
            PropertyFactory.heatmapRadius(Expression.interpolate(Expression.linear(), zoom, Expression.stop(5, 6f), Expression.stop(10, 18f), Expression.stop(15, 34f))),
            PropertyFactory.heatmapOpacity(Expression.interpolate(Expression.linear(), zoom, Expression.stop(12, 0.8f), Expression.stop(15.5, 0.2f))),
            PropertyFactory.heatmapColor(
                Expression.interpolate(
                    Expression.linear(), Expression.heatmapDensity(),
                    Expression.stop(0.0, Expression.rgba(0, 0, 0, 0)),
                    Expression.stop(0.15, Expression.color(c.argb(0.12))),
                    Expression.stop(0.4, Expression.color(c.argb(0.4))),
                    Expression.stop(0.65, Expression.color(c.argb(1.5))),
                    Expression.stop(0.85, Expression.color(c.argb(12.0))),
                    Expression.stop(1.0, Expression.color(c.argb(150.0))),
                ),
            ),
        )
        val selectedRoute = Expression.eq(get(CommunityGeoJson.P_SELECTED), literal(true))
        fun routeWidth(normalLow: Float, normalHigh: Float, selectedLow: Float, selectedHigh: Float) =
            // MapLibre only allows ONE zoom interpolate, at the top level of the expression: the per-feature
            // choice goes inside the stops (nesting two interpolates in a switchCase is rejected at runtime).
            Expression.interpolate(
                Expression.linear(),
                zoom,
                Expression.stop(8, Expression.switchCase(selectedRoute, literal(selectedLow), literal(normalLow))),
                Expression.stop(17, Expression.switchCase(selectedRoute, literal(selectedHigh), literal(normalHigh))),
            )
        fun dashed(layer: LineLayer): LineLayer {
            if (info.routeLineDashed) layer.setProperties(PropertyFactory.lineDasharray(arrayOf(2.5f, 1.5f)))
            return layer
        }
        out += dashed(LineLayer(L_ROUTE_CASING, SRC_ROUTE).withProperties(
            PropertyFactory.lineColor(outline),
            PropertyFactory.lineWidth(routeWidth(4f, 10f, 10f, 20f)),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
        ))
        out += dashed(LineLayer(L_ROUTE, SRC_ROUTE).withProperties(
            PropertyFactory.lineColor(color),
            PropertyFactory.lineWidth(routeWidth(2.5f, 6.5f, 7f, 14f)),
            PropertyFactory.lineOpacity(Expression.switchCase(selectedRoute, literal(1f), literal(0.72f))),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
        ))
        // The scrubbed route sample: a halo on the route line, above the route but below the halo
        // of a tapped point or station.
        out += CircleLayer(L_SCRUB, SRC_SCRUB).withProperties(
            PropertyFactory.circleRadius(15f),
            PropertyFactory.circleColor(sel),
            PropertyFactory.circleOpacity(0.30f),
            PropertyFactory.circleStrokeColor(sel),
            PropertyFactory.circleStrokeWidth(2.5f),
        )
        out += CircleLayer(L_SELECTED, SRC_SELECTED).withProperties(
            PropertyFactory.circleRadius(22f),
            PropertyFactory.circleColor(sel),
            PropertyFactory.circleOpacity(0.22f),
            PropertyFactory.circleStrokeColor(sel),
            PropertyFactory.circleStrokeWidth(2.5f),
        )
        out += CircleLayer(L_CLUSTER, SRC_POINTS).withProperties(
            PropertyFactory.circleColor(Expression.interpolate(Expression.linear(), get(P_MAXV), *stops.toTypedArray())),
            PropertyFactory.circleRadius(Expression.step(get("point_count"), literal(15f), Expression.stop(10, 19f), Expression.stop(50, 23f), Expression.stop(250, 28f))),
            PropertyFactory.circleOpacity(0.92f),
            PropertyFactory.circleStrokeColor(outline),
            PropertyFactory.circleStrokeWidth(2.5f),
        ).also { it.setFilter(isCluster) }
        if (hasGlyphs) {
            out += SymbolLayer(L_CLUSTER_COUNT, SRC_POINTS).withProperties(
                PropertyFactory.textField(Expression.toString(get("point_count_abbreviated"))),
                PropertyFactory.textSize(12.5f),
                // The fonts OpenFreeMap's glyph endpoint serves (MapLibre's default stack is not available there).
                PropertyFactory.textFont(arrayOf("Noto Sans Regular")),
                PropertyFactory.textColor(Argb.hex(t.labelArgb)),
                PropertyFactory.textAllowOverlap(true),
                PropertyFactory.textIgnorePlacement(true),
            ).also { it.setFilter(isCluster) }
        }
        val size = Expression.interpolate(Expression.linear(), zoom, Expression.stop(10, 0.75f), Expression.stop(16, 1.05f))
        fun diamonds(id: String, src: String) = SymbolLayer(id, src).withProperties(
            PropertyFactory.iconImage(IMG_POINT),
            PropertyFactory.iconColor(color),
            PropertyFactory.iconHaloColor(outline),
            PropertyFactory.iconHaloWidth(Expression.switchCase(Expression.eq(get(CommunityGeoJson.P_PHOTO), literal(true)), literal(3.2f), literal(2f))),
            PropertyFactory.iconSize(size),
            PropertyFactory.iconAllowOverlap(true),
            PropertyFactory.iconIgnorePlacement(true),
        )
        out += diamonds(L_POINTS, SRC_POINTS).also { it.setFilter(Expression.not(isCluster)) }
        out += diamonds(L_HEAT_POINTS, SRC_HEAT).also { it.minZoom = 12.5f }
        out += SymbolLayer(L_STATIONS, SRC_STATIONS).withProperties(
            PropertyFactory.iconImage(IMG_SQUARE),
            PropertyFactory.iconColor(color),
            PropertyFactory.iconHaloColor(outline),
            PropertyFactory.iconHaloWidth(2.5f),
            PropertyFactory.iconSize(size),
            PropertyFactory.iconAllowOverlap(true),
            PropertyFactory.iconIgnorePlacement(true),
        )
        return out
    }

    /**
     * Real signed-distance-field images (tinted by `icon-color`, outlined by `icon-halo-*`): alpha
     * 191 on the edge, falling by 255/8 per pixel outward (MapLibre/spritezero convention), with an
     * 8 px buffer so the halo has room.
     */
    private fun diamondSdf(): Bitmap = sdf { x, y, r -> (kotlin.math.abs(x) + kotlin.math.abs(y) - r) / kotlin.math.sqrt(2.0) }

    /** Pointy-top regular hexagon (Safecast-style readings), signed distance to its edges. */
    private fun hexagonSdf(): Bitmap = sdf { x, y, r ->
        // Distance to a regular hexagon with circumradius r*0.98 (apothem = R·√3/2), pointy top.
        val rr = r * 0.98
        val k = doubleArrayOf(-0.866025404, 0.5, 0.577350269)
        var px = kotlin.math.abs(y)
        var py = kotlin.math.abs(x)
        val d = 2 * minOf(k[0] * px + k[1] * py, 0.0)
        px -= d * k[0]
        py -= d * k[1]
        val apothem = rr * 0.866025404
        val cx = px - px.coerceIn(-k[2] * apothem, k[2] * apothem)
        val cy = py - apothem
        kotlin.math.hypot(cx, cy) * kotlin.math.sign(cy)
    }

    private fun squareSdf(): Bitmap = sdf { x, y, r ->
        val corner = r * 0.28
        val qx = kotlin.math.abs(x) - (r * 0.82 - corner)
        val qy = kotlin.math.abs(y) - (r * 0.82 - corner)
        kotlin.math.hypot(maxOf(qx, 0.0), maxOf(qy, 0.0)) + minOf(maxOf(qx, qy), 0.0) - corner
    }

    private fun sdf(dist: (x: Double, y: Double, r: Double) -> Double): Bitmap {
        val shape = (16 * density).toInt().coerceAtLeast(16)
        val buffer = 8
        val size = shape + 2 * buffer
        val r = shape / 2.0
        val c = size / 2.0
        val px = IntArray(size * size)
        for (j in 0 until size) for (i in 0 until size) {
            val d = dist(i + 0.5 - c, j + 0.5 - c, r)
            val a = (191.25 - d * 255.0 / 8.0).toInt().coerceIn(0, 255)
            px[j * size + i] = a shl 24
        }
        return createBitmap(size, size).apply { setPixels(px, 0, size, 0, 0, size, size) }
    }

    // Ids are prefixed per source ("zm-points", "sc-points"), so several sources share one style.
    private val px = info.layerPrefix
    val SRC_POINTS = "$px-points"
    val SRC_HEAT = "$px-points-heat"
    val SRC_STATIONS = "$px-stations"
    val SRC_ROUTE = "$px-route"
    val SRC_SELECTED = "$px-selected"
    val SRC_AREAS = "$px-areas"
    val SRC_AREA_LABELS = "$px-area-labels"
    val SRC_SCRUB = "$px-route-scrub"

    val L_HEAT = "$px-heat"
    val L_AREA_FILL = "$px-area-fill"
    val L_AREA_LINE = "$px-area-line"
    val L_AREA_LABEL = "$px-area-label"
    val L_HEAT_POINTS = "$px-heat-points"
    val L_ROUTE_CASING = "$px-route-casing"
    val L_ROUTE = "$px-route-line"
    val L_SCRUB = "$px-route-scrub-halo"
    val L_SELECTED = "$px-selected-halo"
    val L_CLUSTER = "$px-clusters"
    val L_CLUSTER_COUNT = "$px-cluster-count"
    val L_POINTS = "$px-points-${shapeKey()}"
    val L_STATIONS = "$px-stations-square"

    private val ALL_LAYERS = listOf(L_AREA_FILL, L_AREA_LINE, L_AREA_LABEL, L_HEAT, L_ROUTE_CASING, L_ROUTE, L_SCRUB, L_SELECTED, L_CLUSTER, L_CLUSTER_COUNT, L_POINTS, L_HEAT_POINTS, L_STATIONS)
    private val ALL_SOURCES = listOf(SRC_AREAS, SRC_AREA_LABELS, SRC_HEAT, SRC_POINTS, SRC_STATIONS, SRC_ROUTE, SRC_SELECTED, SRC_SCRUB)

    private val IMG_POINT = "$px-${shapeKey()}"
    private fun shapeKey() = when (info.pointShape) { MarkerShape.DIAMOND -> "diamond"; MarkerShape.HEXAGON -> "hexagon"; MarkerShape.SQUARE -> "tile" }
    private val IMG_SQUARE = "$px-square"

    companion object {
        const val P_MAXV = "maxv"
        const val CLUSTER_MAX_ZOOM = 13
        /** Area names show from here on (below it they would crowd the overview). */
        const val AREA_LABEL_MIN_ZOOM = 11f
    }
}

/**
 * Creates one map layer per community source for the Map tab and keeps them fed from [state]. Pass
 * the result to `SurveyMap(plugins = …)`. The list is stable for the composition and always holds
 * every registered source (a switched-off source is hidden, never removed): later entries draw on
 * top and get taps first.
 */
@Composable
fun rememberCommunityMapPlugins(
    state: CommunityUiState,
    colors: CommunityColors,
    onPointClick: (sourceId: String, id: Long) -> Unit,
    onStationClick: (sourceId: String, id: Long) -> Unit,
    onRouteClick: (sourceId: String, id: Long) -> Unit = { _, _ -> },
    onAreaClick: (sourceId: String, id: Long) -> Unit = { _, _ -> },
): List<CommunityMapPlugin> {
    val density = LocalDensity.current.density
    val ids = state.layers.map { it.id }
    val plugins = remember(ids) { state.layers.map { CommunityMapPlugin(it.info, density) } }
    val scheme = MaterialTheme.colorScheme
    // Cluster numbers are white on the level colour, like the level glyphs of own finds.
    val theme = CommunityMapTheme(scheme.surface.toArgb(), scheme.primary.toArgb(), androidx.compose.ui.graphics.Color.White.toArgb(), scheme.tertiary.toArgb())
    val sel = selectedLatLon(state)
    for (plugin in plugins) {
        val layer = state.layer(plugin.info.id) ?: continue
        key(layer.id) {
            FeedPlugin(plugin, layer, state, theme, colors, sel, onPointClick, onStationClick, onRouteClick, onAreaClick)
        }
    }
    return plugins
}

@Composable
private fun FeedPlugin(
    plugin: CommunityMapPlugin,
    layer: LayerState,
    state: CommunityUiState,
    theme: CommunityMapTheme,
    colors: CommunityColors,
    sel: LatLon?,
    onPointClick: (sourceId: String, id: Long) -> Unit,
    onStationClick: (sourceId: String, id: Long) -> Unit,
    onRouteClick: (sourceId: String, id: Long) -> Unit,
    onAreaClick: (sourceId: String, id: Long) -> Unit,
) {
    val id = layer.id
    plugin.onPointClick = { onPointClick(id, it) }
    plugin.onStationClick = { onStationClick(id, it) }
    plugin.onRouteClick = { onRouteClick(id, it) }
    plugin.onAreaClick = { onAreaClick(id, it) }
    // Synchronous so the schematic renderer and the first style install see the data immediately.
    plugin.setTheme(theme, colors)
    plugin.visible = layer.enabled
    plugin.heatmap = layer.filter.heatmap
    val stations = layer.visibleStations
    val selectedSelection = (state.selection as? Selection.Route)?.takeIf { it.sourceId == id }
    val selectedRouteId = selectedSelection?.id
    val selectedRoute = (selectedSelection?.detail as? Remote.Ready)?.value?.data
    val visibleRouteIds = layer.routes.items.mapTo(HashSet()) { it.id }
    val routesById = layer.routes.routeDetails.mapNotNull { (routeId, remote) ->
        (remote as? Remote.Ready)?.value?.data?.let { routeId to it }
    }.toMap().toMutableMap()
    selectedRoute?.let { routesById[it.id] = it }
    val routes = routesById.values.filter { route ->
        route.id == selectedRouteId || (layer.filter.showRoutes && route.id in visibleRouteIds)
    }.toList()
    val points = layer.points
    val scrub = state.routeScrub?.takeIf { it.sourceId == id && it.routeId == selectedRouteId }
    LaunchedEffect(plugin, points, colors) {
        val json = withContext(Dispatchers.Default) { CommunityGeoJson.points(points, colors) }
        plugin.setPoints(points, json)
    }
    val areas = layer.visibleAreas
    val selectedAreaId = (state.selection as? Selection.Area)?.takeIf { it.sourceId == id }?.id
    LaunchedEffect(plugin, areas, selectedAreaId) {
        val polygons = if (areas.isEmpty()) GeoJsonBuilder.EMPTY else withContext(Dispatchers.Default) { CommunityAreas.polygonsGeoJson(areas, selectedAreaId) }
        plugin.setAreas(areas, polygons, if (areas.isEmpty()) GeoJsonBuilder.EMPTY else CommunityAreas.labelsGeoJson(areas))
    }
    LaunchedEffect(plugin, stations, colors) { plugin.setStations(stations, CommunityGeoJson.stations(stations, colors)) }
    LaunchedEffect(plugin, routes, selectedRouteId, colors) {
        val json = if (routes.isEmpty()) GeoJsonBuilder.EMPTY else withContext(Dispatchers.Default) {
            CommunityGeoJson.routes(routes, selectedRouteId, colors)
        }
        plugin.setRoutes(routes, selectedRouteId, json)
    }
    // The chart scrub of the open route: a halo on its line, like the session chart's map marker.
    LaunchedEffect(plugin, scrub, colors) { plugin.setScrubbed(scrub?.at, scrub?.microSvH) }
    val mine = sel?.takeIf { state.selection?.sourceId == id }
    LaunchedEffect(plugin, mine) { plugin.setSelected(mine) }
}

/** Map position of the current selection (for the halo and "reveal"). */
fun selectedLatLon(s: CommunityUiState): LatLon? = when (val sel = s.selection) {
    is Selection.Point -> sel.point?.let { LatLon(it.lat, it.lon) }
        ?: ((sel.detail as? Remote.Ready)?.value?.data?.let { d -> if (d.lat != null && d.lon != null) LatLon(d.lat, d.lon) else null })
    is Selection.Station -> sel.station?.let { LatLon(it.lat, it.lon) }
    is Selection.Area -> null // drawn as an emphasised outline, not a halo
    is Selection.Spectrum -> (sel.detail as? Remote.Ready)?.value?.data?.let { d -> if (d.lat != null && d.lon != null) LatLon(d.lat, d.lon) else null }
        ?: sel.hit?.let { h -> if (h.lat != null && h.lon != null) LatLon(h.lat, h.lon) else null }
    else -> null
}

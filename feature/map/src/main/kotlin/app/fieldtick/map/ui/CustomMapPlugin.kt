package app.fieldtick.map.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import app.fieldtick.export.PointDetails
import app.fieldtick.export.PointRecord
import app.fieldtick.map.ClusterLabels
import app.fieldtick.map.CustomMapGeoJson
import app.fieldtick.map.CustomPointInfo
import app.fieldtick.map.GeoJsonBuilder
import app.fieldtick.map.IndexedCustomLayer
import app.fieldtick.map.IndexedLayerGeoJson
import app.fieldtick.map.LatLon
import app.fieldtick.map.OverlayGeoJson
import app.fieldtick.model.CustomMapLayer
import app.fieldtick.model.CustomMapPoint
import app.fieldtick.model.CustomMapStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.withContext
import org.maplibre.android.camera.CameraUpdateFactory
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
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonOptions
import org.maplibre.android.style.sources.GeoJsonSource

/** Refresh signals of the indexed layers: one at once on subscription, then every [refresh] (camera idle, map attached). */
internal fun indexedRefreshes(refresh: MutableSharedFlow<Unit>): Flow<Unit> = refresh.onSubscription { emit(Unit) }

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

    /**
     * Ids (as strings) of stored layers whose areas are hidden. Changing it only swaps the filters of the four area
     * style layers, so it is instant and never touches the GeoJSON.
     */
    var hiddenAreaLayers: Set<String> = emptySet()
        set(value) {
            if (field != value) {
                field = value
                applyAreaFilters()
            }
        }

    /** Decimal separator of the cluster count badges ("1.2k" / "1,2k") and the screen density they are drawn for. */
    var decimalSeparator: Char = '.'
    var density: Float = 1f

    // Count badge images by key, most recently used last; re-added to every new style (a base-map switch wipes them).
    private val badges = object : LinkedHashMap<String, Bitmap>(64, 0.75f, true) {}

    var onFeatureClick: (featureId: String, layerName: String) -> Unit = { _, _ -> }

    /** A tap on a waypoint of any custom layer (small or indexed): what the callout shows. */
    var onPointTap: (CustomPointInfo) -> Unit = {}

    // Big layers: only the viewport slice of their on-disk index is ever handed to MapLibre.
    private var map: MapLibreMap? = null
    private var indexed: List<IndexedCustomLayer> = emptyList()
    private var indexedPayload: String = GeoJsonBuilder.EMPTY
    private val refresh = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val idleListener = MapLibreMap.OnCameraIdleListener { refresh.tryEmit(Unit) }

    /**
     * Serves [layers] from their indexes until cancelled: after every camera move (debounced; a newer move cancels a
     * running query) the visible slice - clusters at low zoom, points at high zoom, simplified tracks - replaces the
     * indexed source's payload. Queries run on [Dispatchers.Default]; the main thread only reads the camera.
     */
    @OptIn(FlowPreview::class)
    suspend fun runIndexed(layers: List<IndexedCustomLayer>) {
        indexed = layers
        if (layers.isEmpty()) {
            setIndexedPayload(GeoJsonBuilder.EMPTY)
            return
        }
        // The first slice is asked for on subscription: a tryEmit before collecting would be dropped (the flow has no
        // replay), and the layer then stayed blank until the user moved the map.
        indexedRefreshes(refresh).debounce(DEBOUNCE_MS).collectLatest { renderIndexed() }
    }

    private suspend fun renderIndexed() {
        val m = map ?: return
        val layers = indexed
        if (layers.isEmpty()) return
        val bounds = m.projection.visibleRegion.latLngBounds
        val zoom = m.cameraPosition.zoom
        // A quarter of a screen of margin on each side, so a small pan reveals data without waiting for a query.
        val dLat = (bounds.latitudeNorth - bounds.latitudeSouth) * 0.25
        val dLon = (bounds.longitudeEast - bounds.longitudeWest) * 0.25
        val west = bounds.longitudeWest - dLon
        val east = bounds.longitudeEast + dLon
        val south = bounds.latitudeSouth - dLat
        val north = bounds.latitudeNorth + dLat
        val rendered = withContext(Dispatchers.Default) {
            IndexedLayerGeoJson.viewport(layers, west, south, east, north, zoom, decimalSeparator = decimalSeparator)
        }
        // Badges first, then the features that refer to them, so a cluster never shows up without its number.
        val missing = rendered.labelKeys.filter { it !in badges }
        if (missing.isNotEmpty()) {
            val d = density
            val drawn = withContext(Dispatchers.Default) { missing.mapNotNull { k -> ClusterLabels.parse(k)?.let { k to drawBadge(it, d) } } }
            for ((k, bmp) in drawn) {
                badges[k] = bmp
                style?.takeIf { it.isFullyLoaded }?.addImage(k, bmp)
            }
        }
        trimBadges(rendered.labelKeys)
        setIndexedPayload(rendered.json)
    }

    /** Keeps the image set small: the least recently used badges that the current payload does not need go. */
    private fun trimBadges(inUse: Set<String>) {
        if (badges.size <= MAX_BADGES) return
        val st = style?.takeIf { it.isFullyLoaded }
        val it = badges.entries.iterator()
        while (it.hasNext() && badges.size > MAX_BADGES) {
            val e = it.next()
            if (e.key in inUse) continue
            st?.removeImage(e.key)
            it.remove()
        }
    }

    private fun setIndexedPayload(json: String) {
        indexedPayload = json
        val st = style ?: return
        if (!st.isFullyLoaded) return
        st.getSourceAs<GeoJsonSource>(SRC_INDEXED)?.setGeoJson(json)
    }

    /** Builds off the main thread, then atomically replaces the retained payload. */
    suspend fun update(newLayers: List<CustomMapLayer>) {
        val json = withContext(Dispatchers.Default) { CustomMapGeoJson.layers(newLayers) }
        // Swapped together with the payload: a tapped feature's point reference always indexes the list it was built from.
        layers = newLayers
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
        if (this.map !== map) {
            this.map?.removeOnCameraIdleListener(idleListener)
            this.map = map
            map.addOnCameraIdleListener(idleListener)
            // A query that ran before the map was attached had no viewport: ask again now.
            if (indexed.isNotEmpty()) refresh.tryEmit(Unit)
        }
        if (!style.isFullyLoaded || style.getSource(SRC) != null) return
        for ((k, bmp) in badges) style.addImage(k, bmp)
        style.addSource(GeoJsonSource(SRC, payload, GeoJsonOptions().withTolerance(0.375f).withBuffer(32)))
        val anchor = belowLayerId.takeIf { style.getLayer(it) != null }
        val color = Expression.toColor(get(OverlayGeoJson.P_COLOR))
        val width = Expression.toNumber(get(CustomMapGeoJson.P_WIDTH))
        val opacity = Expression.toNumber(get(OverlayGeoJson.P_OPACITY))
        val fillOpacity = Expression.product(opacity, literal(0.28f))
        style.addSource(GeoJsonSource(SRC_INDEXED, indexedPayload, GeoJsonOptions().withTolerance(0.375f).withBuffer(32)))
        val newLayers = ArrayList<Layer>()
        newLayers += FillLayer(L_AREA_FILL, SRC).withProperties(
            PropertyFactory.fillColor(color),
            PropertyFactory.fillOpacity(fillOpacity),
            PropertyFactory.fillAntialias(false),
        ).also { it.setFilter(areaFilter(L_AREA_FILL)) }
        newLayers += LineLayer(L_AREA_OUTLINE, SRC).withProperties(
            PropertyFactory.lineColor(color),
            PropertyFactory.lineWidth(width),
            PropertyFactory.lineOpacity(opacity),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
        ).also { it.setFilter(areaFilter(L_AREA_OUTLINE)) }
        newLayers += lineLayer(L_LINE_SOLID, color, width, opacity, "solid", null)
        newLayers += lineLayer(L_LINE_DASHED, color, width, opacity, "dashed", arrayOf(2f, 2f))
        newLayers += lineLayer(L_LINE_DOTTED, color, width, opacity, "dotted", arrayOf(0.1f, 2f))
        newLayers += pointsLayer(L_POINTS, SRC, color, opacity)
        newLayers += FillLayer(L_IX_AREA_FILL, SRC_INDEXED).withProperties(
            PropertyFactory.fillColor(color),
            PropertyFactory.fillOpacity(fillOpacity),
            PropertyFactory.fillAntialias(false),
        ).also { it.setFilter(areaFilter(L_IX_AREA_FILL)) }
        newLayers += LineLayer(L_IX_AREA_OUTLINE, SRC_INDEXED).withProperties(
            PropertyFactory.lineColor(color),
            PropertyFactory.lineWidth(width),
            PropertyFactory.lineOpacity(opacity),
        ).also { it.setFilter(areaFilter(L_IX_AREA_OUTLINE)) }
        newLayers += LineLayer(L_IX_LINES, SRC_INDEXED).withProperties(
            PropertyFactory.lineColor(color),
            PropertyFactory.lineWidth(width),
            PropertyFactory.lineOpacity(opacity),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
        ).also { it.setFilter(Expression.eq(get(CustomMapGeoJson.P_KIND), literal(IndexedLayerGeoJson.KIND_LINE))) }
        newLayers += CircleLayer(L_IX_CLUSTERS, SRC_INDEXED).withProperties(
            // Area grows with the number of points (sqrt-like stops); the callout carries the exact count.
            PropertyFactory.circleRadius(
                Expression.interpolate(
                    Expression.linear(), get(IndexedLayerGeoJson.P_COUNT),
                    Expression.stop(2, 9f), Expression.stop(10, 11f), Expression.stop(100, 14f), Expression.stop(1_000, 19f),
                    Expression.stop(10_000, 25f), Expression.stop(100_000, 31f), Expression.stop(1_000_000, 38f),
                ),
            ),
            PropertyFactory.circleColor(color),
            PropertyFactory.circleOpacity(0.78f),
            PropertyFactory.circleStrokeColor("#ffffff"),
            PropertyFactory.circleStrokeWidth(2f),
        ).also { it.setFilter(Expression.eq(get(CustomMapGeoJson.P_KIND), literal(IndexedLayerGeoJson.KIND_CLUSTER))) }
        newLayers += SymbolLayer(L_IX_LABELS, SRC_INDEXED).withProperties(
            // The badge image carries the number (no glyphs needed, so it works offline and on every base map).
            PropertyFactory.iconImage(get(IndexedLayerGeoJson.P_LABEL)),
            PropertyFactory.iconAllowOverlap(true),
            PropertyFactory.iconIgnorePlacement(true),
            PropertyFactory.iconAnchor(Property.ICON_ANCHOR_CENTER),
            PropertyFactory.iconSize(1f),
        ).also { it.setFilter(Expression.eq(get(CustomMapGeoJson.P_KIND), literal(IndexedLayerGeoJson.KIND_CLUSTER))) }
        newLayers += pointsLayer(L_IX_POINTS, SRC_INDEXED, color, opacity).also {
            it.setFilter(Expression.eq(get(CustomMapGeoJson.P_KIND), literal(IndexedLayerGeoJson.KIND_POINT)))
        }
        for (layer in newLayers) {
            if (anchor != null) style.addLayerBelow(layer, anchor) else style.addLayer(layer)
        }
        applyVisibility()
    }

    /** The base filter of area style layer [id] minus the layers whose areas are hidden. */
    private fun areaFilter(id: String): Expression {
        val base = when (id) {
            L_AREA_FILL, L_AREA_OUTLINE -> Expression.eq(Expression.geometryType(), literal("Polygon"))
            else -> Expression.eq(get(CustomMapGeoJson.P_KIND), literal(IndexedLayerGeoJson.KIND_AREA))
        }
        val hidden = hiddenAreaLayers
        if (hidden.isEmpty()) return base
        return Expression.all(base, *hidden.map { Expression.neq(get(CustomMapGeoJson.P_SRC), it) }.toTypedArray())
    }

    private fun applyAreaFilters() {
        val st = style ?: return
        if (!st.isFullyLoaded) return
        for (id in AREA_LAYERS) {
            when (val layer = st.getLayer(id)) {
                is FillLayer -> layer.setFilter(areaFilter(id))
                is LineLayer -> layer.setFilter(areaFilter(id))
                else -> {}
            }
        }
    }

    private fun pointsLayer(id: String, src: String, color: Expression, opacity: Expression): CircleLayer =
        CircleLayer(id, src).withProperties(
            // Big layers (thousands of waypoints) must not turn into an opaque blanket when zoomed out.
            PropertyFactory.circleRadius(
                Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(8, 2f), Expression.stop(12, 4f), Expression.stop(16, 8f)),
            ),
            PropertyFactory.circleColor(color),
            PropertyFactory.circleOpacity(opacity),
            PropertyFactory.circleStrokeColor("#ffffff"),
            PropertyFactory.circleStrokeWidth(
                Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(8, 0.5f), Expression.stop(16, 2.5f)),
            ),
        ).also { it.setFilter(Expression.eq(Expression.geometryType(), literal("Point"))) }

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
        map?.removeOnCameraIdleListener(idleListener)
        map = null
        style = null
        anchorId = null
    }

    override fun onMapClick(map: MapLibreMap, latLng: LatLng, density: Float): Boolean {
        if (!visible) return false
        val st = style ?: return false
        val pt = map.projection.toScreenLocation(latLng)
        val r = 22f * density
        val box = RectF(pt.x - r, pt.y - r, pt.x + r, pt.y + r)
        val tolerant = map.queryRenderedFeatures(box, L_IX_CLUSTERS, L_IX_POINTS, L_POINTS)
        val hit = tolerant.firstOrNull { it.hasProperty(CustomMapGeoJson.P_ID) } ?: return false
        val kind = hit.getStringProperty(CustomMapGeoJson.P_KIND)
        val id = hit.getStringProperty(CustomMapGeoJson.P_ID)
        val layerName = hit.getStringProperty(CustomMapGeoJson.P_LAYER).orEmpty()
        when {
            kind == IndexedLayerGeoJson.KIND_CLUSTER -> {
                // A cluster is a place to look closer, not a thing to read: zoom in on it.
                val zoom = (map.cameraPosition.zoom + 2.0).coerceAtMost(map.maxZoomLevel)
                map.animateCameraOrJump(CameraUpdateFactory.newLatLngZoom(latLng, zoom), 350)
            }
            IndexedLayerGeoJson.parseId(id) != null ->
                IndexedLayerGeoJson.point(indexed, id)?.let(onPointTap) ?: return false
            else -> {
                val ref = if (hit.hasProperty(CustomMapGeoJson.P_POINT_REF)) hit.getStringProperty(CustomMapGeoJson.P_POINT_REF) else null
                // The map applies a new GeoJSON asynchronously: a ref of the previous payload could index a changed list, so
                // the point must also sit where the tapped feature is.
                val at = hit.geometry() as? org.maplibre.geojson.Point
                val point = CustomMapGeoJson.parsePointRef(ref)?.let { (li, wi) -> layers.getOrNull(li)?.waypoints?.getOrNull(wi) }
                    ?.takeIf { at == null || (Math.abs(it.lat - at.latitude()) < 1e-5 && Math.abs(it.lon - at.longitude()) < 1e-5) }
                val details = point?.let { PointRecord.of(it.name, it.description, it.comment, it.type, it.links, it.extensions).details() }
                    ?: PointDetails.EMPTY
                onPointTap(CustomPointInfo(layerName, details, point?.lat ?: latLng.latitude, point?.lon ?: latLng.longitude))
                onFeatureClick(id, layerName)
            }
        }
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
            if (layer.sourceId.toString() in hiddenAreaLayers) continue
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

    /** Draws one count badge: bold text with a contrasting halo on a transparent background, sized for [density]. */
    private fun drawBadge(spec: ClusterLabels.Spec, density: Float): Bitmap {
        val d = density.coerceIn(1f, 4f)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.DEFAULT_BOLD
            textSize = 11f * d
            textAlign = Paint.Align.CENTER
        }
        val pad = 2f * d
        val w = (paint.measureText(spec.text) + 2 * pad + 2f * d).toInt().coerceAtLeast((14f * d).toInt())
        val h = (16f * d).toInt()
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        // MapLibre derives the image's pixel ratio from this, so the badge is the same size in dp on every screen.
        bmp.density = (160f * d).toInt()
        val c = Canvas(bmp)
        val x = w / 2f
        val y = h / 2f - (paint.ascent() + paint.descent()) / 2f
        val halo = if (spec.darkText) 0xE6FFFFFF.toInt() else 0xCC202124.toInt()
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2.5f * d
        paint.strokeJoin = Paint.Join.ROUND
        paint.color = halo
        c.drawText(spec.text, x, y, paint)
        paint.style = Paint.Style.FILL
        paint.color = if (spec.darkText) 0xFF1B1B1F.toInt() else 0xFFFFFFFF.toInt()
        c.drawText(spec.text, x, y, paint)
        return bmp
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
        const val SRC_INDEXED = "ft-custom-indexed"
        const val L_IX_LINES = "ft-custom-ix-lines"
        const val L_IX_AREA_FILL = "ft-custom-ix-area-fill"
        const val L_IX_AREA_OUTLINE = "ft-custom-ix-area-outline"
        const val L_IX_CLUSTERS = "ft-custom-ix-clusters"
        const val L_IX_POINTS = "ft-custom-ix-points"
        const val L_IX_LABELS = "ft-custom-ix-labels"
        private const val MAX_BADGES = 256
        private val AREA_LAYERS = listOf(L_AREA_FILL, L_AREA_OUTLINE, L_IX_AREA_FILL, L_IX_AREA_OUTLINE)
        private const val DEBOUNCE_MS = 120L
        private val ALL_LAYERS = listOf(
            L_AREA_FILL, L_AREA_OUTLINE, L_LINE_SOLID, L_LINE_DASHED, L_LINE_DOTTED, L_POINTS,
            L_IX_AREA_FILL, L_IX_AREA_OUTLINE, L_IX_LINES, L_IX_CLUSTERS, L_IX_LABELS, L_IX_POINTS,
        )
    }
}

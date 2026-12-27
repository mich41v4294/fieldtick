package app.fieldtick.map.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.RectF
import app.fieldtick.map.GeoJsonBuilder
import app.fieldtick.map.GroupMapGeoJson
import app.fieldtick.map.GroupMapState
import app.fieldtick.map.LatLon
import app.fieldtick.map.MemberFreshness
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.expressions.Expression.get
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonOptions
import org.maplibre.android.style.sources.GeoJsonSource

/**
 * Group mode overlay: friends' live positions (disc in their colour with the initial, a ring that turns dashed after
 * 2 min and a faded disc after 10 min), their recent tracks, the finds they shared (ring in their colour) and their
 * alarm markers. The base map style has no glyph font, so the initials are baked into the marker bitmaps.
 *
 * Fed with a pure [GroupMapState] (see `GroupMapGeoJson`); a tap reports an id through [onMemberTap], [onFindTap]
 * or [onAlarmTap] so the host can show a callout with "Navigate to" / "Keep".
 */
class GroupMapPlugin : MapOverlayPlugin {
    private var style: Style? = null
    private var anchorId: String? = null
    private var state: GroupMapState = GroupMapState.EMPTY
    private var membersJson = GeoJsonBuilder.EMPTY
    private var tracksJson = GeoJsonBuilder.EMPTY
    private var findsJson = GeoJsonBuilder.EMPTY
    private var alarmsJson = GeoJsonBuilder.EMPTY
    private val images = LinkedHashMap<String, Bitmap>()

    var density: Float = 1f
    var onMemberTap: (memberId: String) -> Unit = {}
    var onFindTap: (findId: String) -> Unit = {}
    var onAlarmTap: (alarmId: String) -> Unit = {}

    var visible: Boolean = true
        set(value) {
            if (field != value) { field = value; applyVisibility() }
        }

    /** Remembers [newState] at once (what [schematic] draws); [update] builds the GL payloads from it. */
    fun applyState(newState: GroupMapState) { state = newState }

    /** Builds off the main thread, then swaps the retained payloads. */
    suspend fun update(newState: GroupMapState) {
        applyState(newState)
        val d = density
        val built = withContext(Dispatchers.Default) {
            val (m, mk) = GroupMapGeoJson.members(newState)
            val (a, ak) = GroupMapGeoJson.alarms(newState)
            val imgs = HashMap<String, Bitmap>()
            for (k in mk) GroupMapGeoJson.parseMarkerKey(k)?.let { imgs[k] = drawMarker(it.argb, it.initial, it.freshness, d, it.otherOuting) }
            for (k in ak) GroupMapGeoJson.parseAlarmKey(k)?.let { imgs[k] = drawAlarm(it, d) }
            Built(m, GroupMapGeoJson.tracks(newState), GroupMapGeoJson.finds(newState), a, imgs)
        }
        for ((k, bmp) in built.images) if (k !in images) {
            images[k] = bmp
            style?.takeIf { it.isFullyLoaded }?.addImage(k, bmp)
        }
        membersJson = built.members; tracksJson = built.tracks; findsJson = built.finds; alarmsJson = built.alarms
        push()
    }

    private class Built(val members: String, val tracks: String, val finds: String, val alarms: String, val images: Map<String, Bitmap>)

    private fun push() {
        val st = style ?: return
        if (!st.isFullyLoaded) return
        st.getSourceAs<GeoJsonSource>(SRC_MEMBERS)?.setGeoJson(membersJson)
        st.getSourceAs<GeoJsonSource>(SRC_TRACKS)?.setGeoJson(tracksJson)
        st.getSourceAs<GeoJsonSource>(SRC_FINDS)?.setGeoJson(findsJson)
        st.getSourceAs<GeoJsonSource>(SRC_ALARMS)?.setGeoJson(alarmsJson)
    }

    override fun install(map: MapLibreMap, style: Style, belowLayerId: String) {
        this.style = style
        anchorId = belowLayerId
        if (!style.isFullyLoaded || style.getSource(SRC_MEMBERS) != null) return
        for ((k, bmp) in images) style.addImage(k, bmp)
        style.addImage(WEDGE, drawWedge(density))
        val opts = { GeoJsonOptions().withBuffer(32) }
        style.addSource(GeoJsonSource(SRC_TRACKS, tracksJson, opts()))
        style.addSource(GeoJsonSource(SRC_FINDS, findsJson, opts()))
        style.addSource(GeoJsonSource(SRC_ALARMS, alarmsJson, opts()))
        style.addSource(GeoJsonSource(SRC_MEMBERS, membersJson, opts()))
        val layers = listOf(
            LineLayer(L_TRACKS, SRC_TRACKS).withProperties(
                PropertyFactory.lineColor(Expression.toColor(get(GroupMapGeoJson.P_COLOR))),
                PropertyFactory.lineWidth(3.5f),
                PropertyFactory.lineOpacity(0.85f),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            ),
            CircleLayer(L_FINDS, SRC_FINDS).withProperties(
                PropertyFactory.circleRadius(8f),
                PropertyFactory.circleColor(Expression.toColor(get(GroupMapGeoJson.P_FILL))),
                PropertyFactory.circleStrokeColor(Expression.toColor(get(GroupMapGeoJson.P_RING))),
                PropertyFactory.circleStrokeWidth(4f),
            ),
            SymbolLayer(L_ALARMS, SRC_ALARMS).withProperties(
                PropertyFactory.iconImage(get(GroupMapGeoJson.P_IMG)),
                PropertyFactory.iconAllowOverlap(true), PropertyFactory.iconIgnorePlacement(true),
            ),
            SymbolLayer(L_WEDGE, SRC_MEMBERS).withProperties(
                PropertyFactory.iconImage(WEDGE),
                PropertyFactory.iconRotate(get(GroupMapGeoJson.P_HEADING)),
                PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                PropertyFactory.iconAllowOverlap(true), PropertyFactory.iconIgnorePlacement(true),
            ).also { it.setFilter(Expression.gte(get(GroupMapGeoJson.P_HEADING), Expression.literal(0))) },
            SymbolLayer(L_MEMBERS, SRC_MEMBERS).withProperties(
                PropertyFactory.iconImage(get(GroupMapGeoJson.P_IMG)),
                PropertyFactory.iconAllowOverlap(true), PropertyFactory.iconIgnorePlacement(true),
            ),
        )
        val anchor = belowLayerId.takeIf { style.getLayer(it) != null }
        for (l in layers) if (anchor != null) style.addLayerBelow(l, anchor) else style.addLayer(l)
        applyVisibility()
    }

    override fun detach() { style = null; anchorId = null }

    override fun onMapClick(map: MapLibreMap, latLng: LatLng, density: Float): Boolean {
        if (!visible) return false
        if (style == null) return false
        val pt = map.projection.toScreenLocation(latLng)
        val r = 24f * density
        val hits = map.queryRenderedFeatures(RectF(pt.x - r, pt.y - r, pt.x + r, pt.y + r), L_MEMBERS, L_ALARMS, L_FINDS)
        val hit = hits.firstOrNull { it.hasProperty(GroupMapGeoJson.P_ID) } ?: return false
        val id = hit.getStringProperty(GroupMapGeoJson.P_ID)
        when (hit.getStringProperty(GroupMapGeoJson.P_KIND)) {
            GroupMapGeoJson.KIND_MEMBER -> onMemberTap(id)
            GroupMapGeoJson.KIND_FIND -> onFindTap(id)
            GroupMapGeoJson.KIND_ALARM -> onAlarmTap(id)
            else -> return false
        }
        return true
    }

    private fun applyVisibility() {
        val st = style ?: return
        if (!st.isFullyLoaded) return
        val v = PropertyFactory.visibility(if (visible) Property.VISIBLE else Property.NONE)
        for (id in listOf(L_TRACKS, L_FINDS, L_ALARMS, L_WEDGE, L_MEMBERS)) st.getLayer(id)?.setProperties(v)
    }

    override fun schematic(): MapOverlayPlugin.Schematic {
        if (!visible) return MapOverlayPlugin.Schematic.EMPTY
        val s = state
        val lines = s.members.filter { s.shows(it) && it.track.size >= 2 }.map {
            MapOverlayPlugin.SchematicLine(it.track.takeLast(GroupMapGeoJson.MAX_TRACK_POINTS), List(it.track.size.coerceAtMost(GroupMapGeoJson.MAX_TRACK_POINTS)) { _ -> it.colourArgb })
        }
        val finds = s.finds.filter { s.isVisible(it.memberId) }.map { MapOverlayPlugin.SchematicMark(LatLon(it.lat, it.lon), it.memberColourArgb, MapOverlayPlugin.Shape.DIAMOND) }
        val alarms = s.alarms.filter { s.isVisible(it.memberId) }.map { MapOverlayPlugin.SchematicMark(LatLon(it.lat, it.lon), it.memberColourArgb, MapOverlayPlugin.Shape.HEXAGON) }
        val members = s.members.filter { s.shows(it) }.map { MapOverlayPlugin.SchematicMark(LatLon(it.lat, it.lon), it.colourArgb, MapOverlayPlugin.Shape.CIRCLE, selected = MemberFreshness.of(it.lastHeardMs, s.nowMs) == MemberFreshness.LIVE) }
        return MapOverlayPlugin.Schematic(finds + alarms + members, lines)
    }

    companion object {
        const val SRC_MEMBERS = "ft-group-members"
        const val SRC_TRACKS = "ft-group-tracks"
        const val SRC_FINDS = "ft-group-finds"
        const val SRC_ALARMS = "ft-group-alarms"
        const val L_MEMBERS = "ft-group-members-sym"
        const val L_WEDGE = "ft-group-wedge"
        const val L_TRACKS = "ft-group-tracks-line"
        const val L_FINDS = "ft-group-finds-dot"
        const val L_ALARMS = "ft-group-alarms-sym"
        const val WEDGE = "ftgm:wedge"

        private fun luminance(argb: Int): Double {
            val r = (argb shr 16 and 0xFF) / 255.0; val g = (argb shr 8 and 0xFF) / 255.0; val b = (argb and 0xFF) / 255.0
            return 0.2126 * r + 0.7152 * g + 0.0722 * b
        }

        /**
         * 40 dp marker: colour disc, initial, ring (solid live / dashed stale / dotted and faded offline). A member on another
         * outing of the group ([otherOuting], a split group) gets a rounded square instead of a disc: a shape, not a colour, tells
         * them apart.
         */
        fun drawMarker(argb: Int, initial: String, f: MemberFreshness, density: Float, otherOuting: Boolean = false): Bitmap {
            val size = (44 * density).toInt().coerceAtLeast(24)
            val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            bmp.density = (160 * density).toInt()
            val c = Canvas(bmp)
            val cx = size / 2f
            val ring = 3f * density
            val rad = size / 2f - ring
            val alpha = if (f == MemberFreshness.OFFLINE) 115 else 255
            val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = argb; this.alpha = alpha }
            val corner = rad * 0.35f
            val shape = android.graphics.RectF(cx - rad * 0.9f, cx - rad * 0.9f, cx + rad * 0.9f, cx + rad * 0.9f)
            if (otherOuting) c.drawRoundRect(shape, corner, corner, fill) else c.drawCircle(cx, cx, rad, fill)
            val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE; strokeWidth = ring; color = 0xFF202020.toInt()
                when (f) {
                    MemberFreshness.LIVE -> Unit
                    MemberFreshness.STALE -> pathEffect = DashPathEffect(floatArrayOf(6 * density, 4 * density), 0f)
                    MemberFreshness.OFFLINE -> { pathEffect = DashPathEffect(floatArrayOf(1 * density, 4 * density), 0f); strokeCap = Paint.Cap.ROUND }
                }
            }
            if (otherOuting) {
                val r = ring / 2f
                c.drawRoundRect(android.graphics.RectF(shape.left - r, shape.top - r, shape.right + r, shape.bottom + r), corner + r, corner + r, stroke)
            } else {
                c.drawCircle(cx, cx, rad + ring / 2f, stroke)
            }
            val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (luminance(argb) > 0.5) 0xFF1B1B1B.toInt() else 0xFFFFFFFF.toInt()
                this.alpha = if (f == MemberFreshness.OFFLINE) 200 else 255
                textSize = size * 0.46f; typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER
            }
            c.drawText(initial, cx, cx - (text.ascent() + text.descent()) / 2f, text)
            return bmp
        }

        /** A wedge pointing up (rotated by the heading), centred on the marker; sits under the disc. */
        fun drawWedge(density: Float): Bitmap {
            val size = (64 * density).toInt().coerceAtLeast(40)
            val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            bmp.density = (160 * density).toInt()
            val c = Canvas(bmp)
            val cx = size / 2f
            val p = Path().apply {
                moveTo(cx, 1f * density)
                lineTo(cx + 9 * density, 17 * density)
                lineTo(cx - 9 * density, 17 * density)
                close()
            }
            c.drawPath(p, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF202020.toInt() })
            return bmp
        }

        /** Alarm marker: a triangle in the member's colour with a dark rim and a bar, not colour alone. */
        fun drawAlarm(argb: Int, density: Float): Bitmap {
            val size = (36 * density).toInt().coerceAtLeast(24)
            val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            bmp.density = (160 * density).toInt()
            val c = Canvas(bmp)
            val m = 3f * density
            val p = Path().apply { moveTo(size / 2f, m); lineTo(size - m, size - m); lineTo(m, size - m); close() }
            c.drawPath(p, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = argb })
            c.drawPath(p, Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.5f * density; color = 0xFF202020.toInt(); strokeJoin = Paint.Join.ROUND })
            val bar = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF202020.toInt(); strokeWidth = 3f * density; strokeCap = Paint.Cap.ROUND }
            c.drawLine(size / 2f, size * 0.42f, size / 2f, size * 0.64f, bar)
            c.drawCircle(size / 2f, size * 0.77f, 1.8f * density, bar)
            return bmp
        }
    }
}

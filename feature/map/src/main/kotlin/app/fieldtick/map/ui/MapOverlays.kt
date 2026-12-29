package app.fieldtick.map.ui

import app.fieldtick.map.MapPalette
import app.fieldtick.designsystem.levelColor
import app.fieldtick.model.AlarmLevel
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import androidx.core.graphics.createBitmap
import app.fieldtick.map.FindShape
import app.fieldtick.map.FindStyle
import app.fieldtick.map.GeoJsonBuilder
import app.fieldtick.map.OverlayGeoJson
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.expressions.Expression.get
import org.maplibre.android.style.expressions.Expression.literal
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonOptions
import org.maplibre.android.style.sources.GeoJsonSource

/** Pre-rendered find markers: one image per [FindShape] and ramp colour, white keyline plus a thin dark outline. */
internal object FindMarkerBitmaps {
    fun render(shape: FindShape, argb: Int, density: Float): Bitmap {
        val size = (30 * density).toInt().coerceAtLeast(30)
        val bmp = createBitmap(size, size)
        val c = Canvas(bmp)
        val cx = size / 2f
        val cy = size / 2f
        val r = size * 0.36f
        val path = Path()
        when (shape) {
            FindShape.CIRCLE, FindShape.UNMEASURED -> path.addCircle(cx, cy, r, Path.Direction.CW)
            FindShape.DIAMOND -> {
                val d = r * 1.2f
                path.moveTo(cx, cy - d); path.lineTo(cx + d, cy); path.lineTo(cx, cy + d); path.lineTo(cx - d, cy); path.close()
            }
            FindShape.SQUARE -> path.addRoundRect(cx - r * 0.92f, cy - r * 0.92f, cx + r * 0.92f, cy + r * 0.92f, r * 0.18f, r * 0.18f, Path.Direction.CW)
            FindShape.TRIANGLE -> {
                val d = r * 1.25f
                path.moveTo(cx, cy - d); path.lineTo(cx + d * 0.98f, cy + d * 0.72f); path.lineTo(cx - d * 0.98f, cy + d * 0.72f); path.close()
            }
            FindShape.STAR -> {
                val outer = r * 1.3f
                val inner = outer * 0.48f
                for (i in 0 until 10) {
                    val rad = if (i % 2 == 0) outer else inner
                    val a = Math.toRadians(-90.0 + i * 36.0)
                    val x = (cx + rad * Math.cos(a)).toFloat()
                    val y = (cy + rad * Math.sin(a)).toFloat()
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                path.close()
            }
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        if (shape == FindShape.UNMEASURED) {
            // A hollow grey ring: nothing was measured here, so it must not read as a measured "normal" find.
            val ring = Paint(Paint.ANTI_ALIAS_FLAG)
            ring.style = Paint.Style.FILL
            ring.color = 0xCCFFFFFF.toInt()
            c.drawPath(path, ring)
            ring.style = Paint.Style.STROKE
            ring.strokeWidth = 4f * density
            ring.color = 0x99000000.toInt()
            c.drawPath(path, ring)
            ring.strokeWidth = 2.4f * density
            ring.color = FindStyle.UNMEASURED_ARGB
            c.drawPath(path, ring)
            return bmp
        }
        paint.style = Paint.Style.STROKE
        paint.strokeJoin = Paint.Join.ROUND
        paint.strokeWidth = 4.2f * density
        paint.color = 0x99000000.toInt()
        c.drawPath(path, paint)
        paint.strokeWidth = 3f * density
        paint.color = 0xFFFFFFFF.toInt()
        c.drawPath(path, paint)
        paint.style = Paint.Style.FILL
        paint.color = argb
        c.drawPath(path, paint)
        return bmp
    }
}

/**
 * The overlay sources/layers on top of any base style. Created once per style load; afterwards
 * only `setGeoJson` is called (no layer churn). Holds the last payload of every source so a base
 * map switch (new style) can re-apply them immediately.
 */
internal class MapOverlays {
    enum class Src(val id: String) {
        HEAT("ft-heat"),
        TRACK_FROZEN("ft-track-frozen"),
        TRACK_TAIL("ft-track-tail"),
        GUIDE("ft-guide"),
        ACCURACY("ft-accuracy"),
        POSITION("ft-position"),
        FINDS("ft-finds"),
        DETECTOR("ft-detector"),
    }

    private val payloads = HashMap<Src, String>()
    private var style: Style? = null
    private val sources = HashMap<Src, GeoJsonSource>()

    /** Visible toggles (applied as layer visibility). */
    var heatVisible = true
        set(v) { field = v; applyVisibility() }
    var trackVisible = true
        set(v) { field = v; applyVisibility() }

    fun install(style: Style, density: Float) {
        this.style = style
        sources.clear()
        if (!style.isFullyLoaded) return
        style.addImage(HEADING_IMAGE, headingBitmap(density))
        for (shape in FindShape.entries) for (bucket in 0 until FindStyle.BUCKETS) {
            style.addImage(FindStyle.imageName(shape, bucket), FindMarkerBitmaps.render(shape, FindStyle.bucketArgb(bucket), density))
        }
        for (s in Src.entries) {
            // Small tolerance keeps the 30 k-point track cheap at low zoom; heat cells need none.
            val opts = GeoJsonOptions().withTolerance(if (s == Src.HEAT) 0f else 0.375f).withBuffer(32)
            val src = GeoJsonSource(s.id, payloads[s] ?: GeoJsonBuilder.EMPTY, opts)
            style.addSource(src)
            sources[s] = src
        }
        addLayers(style)
        applyVisibility()
    }

    fun detach() {
        style = null
        sources.clear()
    }

    /** Sets [json] for [src] if it changed. Main thread. */
    fun set(src: Src, json: String) {
        if (payloads[src] == json) return
        payloads[src] = json
        val st = style ?: return
        if (!st.isFullyLoaded) return
        sources[src]?.setGeoJson(json)
    }

    private fun applyVisibility() {
        val st = style ?: return
        if (!st.isFullyLoaded) return
        fun vis(id: String, on: Boolean) {
            st.getLayer(id)?.setProperties(PropertyFactory.visibility(if (on) Property.VISIBLE else Property.NONE))
        }
        vis(L_HEAT, heatVisible)
        for (id in listOf(L_FROZEN_CASING, L_FROZEN, L_TAIL_CASING, L_TAIL, L_TAIL_DOT)) vis(id, trackVisible)
    }

    private fun addLayers(st: Style) {
        val color = Expression.toColor(get(OverlayGeoJson.P_COLOR))
        st.addLayer(
            FillLayer(L_HEAT, Src.HEAT.id).withProperties(
                PropertyFactory.fillColor(color),
                PropertyFactory.fillOpacity(get(OverlayGeoJson.P_OPACITY)),
                PropertyFactory.fillAntialias(false),
            ),
        )
        fun trackLayers(casingId: String, lineId: String, src: Src) {
            st.addLayer(
                LineLayer(casingId, src.id).withProperties(
                    PropertyFactory.lineColor("#ffffff"),
                    PropertyFactory.lineOpacity(0.85f),
                    PropertyFactory.lineWidth(Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(12, 3f), Expression.stop(18, 8f))),
                    PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                    PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                ).also { it.setFilter(Expression.eq(Expression.geometryType(), literal("LineString"))) },
            )
            st.addLayer(
                LineLayer(lineId, src.id).withProperties(
                    PropertyFactory.lineColor(color),
                    PropertyFactory.lineWidth(Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(12, 2f), Expression.stop(18, 5f))),
                    PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                    PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                ).also { it.setFilter(Expression.eq(Expression.geometryType(), literal("LineString"))) },
            )
        }
        trackLayers(L_FROZEN_CASING, L_FROZEN, Src.TRACK_FROZEN)
        trackLayers(L_TAIL_CASING, L_TAIL, Src.TRACK_TAIL)
        st.addLayer(
            CircleLayer(L_TAIL_DOT, Src.TRACK_TAIL.id).withProperties(
                PropertyFactory.circleRadius(4f),
                PropertyFactory.circleColor(color),
            ).also { it.setFilter(Expression.eq(Expression.geometryType(), literal("Point"))) },
        )
        st.addLayer(
            LineLayer(L_GUIDE, Src.GUIDE.id).withProperties(
                PropertyFactory.lineColor(GUIDE_COLOR),
                PropertyFactory.lineWidth(3f),
                PropertyFactory.lineDasharray(arrayOf(1.5f, 1.5f)),
                PropertyFactory.lineCap(Property.LINE_CAP_BUTT),
            ),
        )
        val staleOr = { fresh: String -> Expression.switchCase(Expression.eq(get(OverlayGeoJson.P_STALE), literal(true)), literal(STALE_COLOR), literal(fresh)) }
        st.addLayer(
            FillLayer(L_ACCURACY, Src.ACCURACY.id).withProperties(
                PropertyFactory.fillColor(staleOr(POSITION_COLOR)),
                PropertyFactory.fillOpacity(0.14f),
                PropertyFactory.fillOutlineColor(staleOr(POSITION_COLOR)),
            ),
        )
        st.addLayer(
            SymbolLayer(L_HEADING, Src.POSITION.id).withProperties(
                PropertyFactory.iconImage(HEADING_IMAGE),
                PropertyFactory.iconRotate(get(OverlayGeoJson.P_HEADING)),
                PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true),
            ).also { it.setFilter(Expression.eq(get(OverlayGeoJson.P_KIND), literal("heading"))) },
        )
        st.addLayer(
            CircleLayer(L_POSITION, Src.POSITION.id).withProperties(
                PropertyFactory.circleRadius(8f),
                PropertyFactory.circleColor(staleOr(POSITION_COLOR)),
                PropertyFactory.circleStrokeColor("#ffffff"),
                PropertyFactory.circleStrokeWidth(3f),
                PropertyFactory.circlePitchAlignment(Property.CIRCLE_PITCH_ALIGNMENT_MAP),
            ),
        )
        val selected = Expression.eq(get(OverlayGeoJson.P_SELECTED), literal(true))
        st.addLayer(
            CircleLayer(L_FIND_HALO, Src.FINDS.id).withProperties(
                PropertyFactory.circleRadius(20f),
                PropertyFactory.circleColor(color),
                PropertyFactory.circleOpacity(0.28f),
                PropertyFactory.circleStrokeColor(color),
                PropertyFactory.circleStrokeWidth(2f),
            ).also { it.setFilter(selected) },
        )
        // Markers differ in shape (band) as well as colour (dose on the heat-map ramp): see FindStyle.
        st.addLayer(
            SymbolLayer(L_FINDS, Src.FINDS.id).withProperties(
                PropertyFactory.iconImage(
                    Expression.concat(literal("ft-find-"), get(OverlayGeoJson.P_SHAPE), literal("-"), Expression.toString(get(OverlayGeoJson.P_BUCKET))),
                ),
                PropertyFactory.iconSize(Expression.switchCase(selected, literal(1.35f), literal(1f))),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true),
            ),
        )
        st.addLayer(
            CircleLayer(L_DETECTOR, Src.DETECTOR.id).withProperties(
                PropertyFactory.circleRadius(11f),
                PropertyFactory.circleColor(DETECTOR_COLOR),
                PropertyFactory.circleStrokeColor("#ffffff"),
                PropertyFactory.circleStrokeWidth(3f),
            ),
        )
        st.addLayer(
            CircleLayer(L_DETECTOR_CORE, Src.DETECTOR.id).withProperties(
                PropertyFactory.circleRadius(3.5f),
                PropertyFactory.circleColor("#ffffff"),
            ),
        )
    }

    companion object {
        const val L_HEAT = "ft-heat-fill"
        const val L_FROZEN_CASING = "ft-track-frozen-casing"
        const val L_FROZEN = "ft-track-frozen-line"
        const val L_TAIL_CASING = "ft-track-tail-casing"
        const val L_TAIL = "ft-track-tail-line"
        const val L_TAIL_DOT = "ft-track-tail-dot"
        const val L_GUIDE = "ft-guide-line"
        const val L_ACCURACY = "ft-accuracy-fill"
        const val L_HEADING = "ft-heading"
        const val L_POSITION = "ft-position-dot"
        const val L_FIND_HALO = "ft-finds-halo"
        const val L_FINDS = "ft-finds-dot"
        const val L_DETECTOR = "ft-detector-dot"
        const val L_DETECTOR_CORE = "ft-detector-core"

        /** Layers that respond to taps. */
        val TAPPABLE = arrayOf(L_FINDS, L_FIND_HALO, L_DETECTOR)

        /** Track layers queried (instead of tapped directly) when the track is a tap target. */
        val TRACK_LAYERS = arrayOf(L_FROZEN_CASING, L_FROZEN, L_TAIL_CASING, L_TAIL, L_TAIL_DOT)

        private const val HEADING_IMAGE = "ft-heading-cone"
        private val POSITION_COLOR = MapPalette.hex(MapPalette.POSITION)
        private val STALE_COLOR = MapPalette.hex(MapPalette.POSITION_STALE)
        private val GUIDE_COLOR = MapPalette.hex(MapPalette.POSITION)
        /** Connection lost → where the detector was last heard: the shared level colour, not a copy. */
        private val DETECTOR_COLOR = MapPalette.hex(MapPalette.DETECTOR_LAST_HEARD)

        /** A soft "beam" cone pointing up from the bitmap centre (the position dot sits on top). */
        private fun headingBitmap(density: Float): Bitmap {
            val size = (72 * density).toInt().coerceAtLeast(48)
            val bmp = createBitmap(size, size)
            val c = Canvas(bmp)
            val cx = size / 2f
            val cy = size / 2f
            val r = size / 2f
            val path = Path().apply {
                moveTo(cx, cy)
                // ±30° wedge
                lineTo(cx - r * 0.5f, cy - r * 0.866f)
                quadTo(cx, cy - r * 1.05f, cx + r * 0.5f, cy - r * 0.866f)
                close()
            }
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(cx, cy, r, MapPalette.withAlpha(MapPalette.POSITION, 0xC0), MapPalette.withAlpha(MapPalette.POSITION, 0), Shader.TileMode.CLAMP)
            }
            c.drawPath(path, paint)
            return bmp
        }
    }
}

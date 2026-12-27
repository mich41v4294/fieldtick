package app.fieldtick.map.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import app.fieldtick.map.LatLon
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonOptions
import org.maplibre.android.style.sources.GeoJsonSource
import java.util.Locale

/** A "to revisit" spot marked in car mode (session event kind `revisit`). */
data class RevisitSpot(val id: String, val lat: Double, val lon: Double, val name: String, val wallMs: Long = 0L)

/**
 * Car mode "revisit" spots: a flag marker of their own (not a find, not a group marker). A tap reports the spot so the
 * host can start "Navigate to". Spots are never published anywhere; this only draws what is stored on the phone.
 */
class RevisitMapPlugin : MapOverlayPlugin {
    private var style: Style? = null
    private var json = EMPTY
    private var spots: List<RevisitSpot> = emptyList()
    private var image: Bitmap? = null

    var density: Float = 1f
    var onSpotTap: (RevisitSpot) -> Unit = {}

    var visible: Boolean = true
        set(value) {
            if (field != value) { field = value; applyVisibility() }
        }

    fun update(newSpots: List<RevisitSpot>) {
        spots = newSpots
        json = toGeoJson(newSpots)
        val st = style ?: return
        if (st.isFullyLoaded) st.getSourceAs<GeoJsonSource>(SRC)?.setGeoJson(json)
    }

    override fun install(map: MapLibreMap, style: Style, belowLayerId: String) {
        this.style = style
        if (!style.isFullyLoaded || style.getSource(SRC) != null) return
        val bmp = image ?: drawFlag(density).also { image = it }
        style.addImage(IMAGE, bmp)
        style.addSource(GeoJsonSource(SRC, json, GeoJsonOptions().withBuffer(32)))
        val layer = SymbolLayer(LAYER, SRC).withProperties(
            PropertyFactory.iconImage(IMAGE),
            PropertyFactory.iconAnchor(Property.ICON_ANCHOR_BOTTOM),
            PropertyFactory.iconAllowOverlap(true), PropertyFactory.iconIgnorePlacement(true),
        )
        val anchor = belowLayerId.takeIf { style.getLayer(it) != null }
        if (anchor != null) style.addLayerBelow(layer, anchor) else style.addLayer(layer)
        applyVisibility()
    }

    override fun detach() { style = null }

    override fun onMapClick(map: MapLibreMap, latLng: LatLng, density: Float): Boolean {
        if (!visible || style == null) return false
        val pt = map.projection.toScreenLocation(latLng)
        val r = 28f * density
        val hit = map.queryRenderedFeatures(RectF(pt.x - r, pt.y - r, pt.x + r, pt.y + r), LAYER)
            .firstOrNull { it.hasProperty(P_ID) } ?: return false
        val id = hit.getStringProperty(P_ID)
        val spot = spots.firstOrNull { it.id == id } ?: return false
        onSpotTap(spot)
        return true
    }

    private fun applyVisibility() {
        val st = style ?: return
        if (!st.isFullyLoaded) return
        st.getLayer(LAYER)?.setProperties(PropertyFactory.visibility(if (visible) Property.VISIBLE else Property.NONE))
    }

    override fun schematic(): MapOverlayPlugin.Schematic =
        if (!visible) MapOverlayPlugin.Schematic.EMPTY
        else MapOverlayPlugin.Schematic(spots.map { MapOverlayPlugin.SchematicMark(LatLon(it.lat, it.lon), COLOR, MapOverlayPlugin.Shape.SQUARE) }, emptyList())

    companion object {
        const val SRC = "ft-revisit"
        const val LAYER = "ft-revisit-flag"
        const val IMAGE = "ftrv:flag"
        const val P_ID = "id"
        const val COLOR = 0xFF7B1FA2.toInt()
        private const val EMPTY = "{\"type\":\"FeatureCollection\",\"features\":[]}"

        fun toGeoJson(spots: List<RevisitSpot>): String {
            if (spots.isEmpty()) return EMPTY
            return spots.joinToString(prefix = "{\"type\":\"FeatureCollection\",\"features\":[", postfix = "]}", separator = ",") {
                String.format(
                    Locale.ROOT,
                    "{\"type\":\"Feature\",\"properties\":{\"%s\":\"%s\"},\"geometry\":{\"type\":\"Point\",\"coordinates\":[%.7f,%.7f]}}",
                    P_ID, it.id.replace("\"", ""), it.lon, it.lat,
                )
            }
        }

        /** A flag on a pole with a white outline: distinct from the round and diamond markers of finds and groups. */
        fun drawFlag(density: Float): Bitmap {
            val w = (36 * density).toInt().coerceAtLeast(24)
            val h = (44 * density).toInt().coerceAtLeast(30)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            bmp.density = (160 * density).toInt()
            val c = Canvas(bmp)
            val pole = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); strokeWidth = 5f * density; style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
            val x = 8f * density
            c.drawLine(x, h - 3f * density, x, 4f * density, pole)
            val flag = Path().apply {
                moveTo(x, 4f * density); lineTo(w - 3f * density, 11f * density); lineTo(x, 19f * density); close()
            }
            c.drawPath(flag, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); style = Paint.Style.STROKE; strokeWidth = 4f * density; strokeJoin = Paint.Join.ROUND })
            c.drawPath(flag, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR })
            c.drawLine(x, h - 3f * density, x, 4f * density, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR; strokeWidth = 2.5f * density; style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND })
            return bmp
        }
    }
}

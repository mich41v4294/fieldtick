package app.fieldtick.map.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import app.fieldtick.map.LatLon
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin

/** The estimated position of the last hotspot's maximum and the radius it most probably lies within. */
data class PeakPin(val lat: Double, val lon: Double, val radiusM: Double)

/**
 * The peak locator's pin: a dashed circle (the confidence radius) with a ringed pin in its middle. Dashed on purpose:
 * it is an estimate, not a find. A tap on the pin reports it so the host can start "Navigate to". Nothing is stored.
 */
class PeakMapPlugin : MapOverlayPlugin {
    private var style: Style? = null
    private var pins: List<PeakPin> = emptyList()
    private var image: Bitmap? = null

    var density: Float = 1f
    var onPinTap: (PeakPin) -> Unit = {}

    fun update(newPin: PeakPin?) = updateAll(listOfNotNull(newPin))

    /** Several estimates at once (a recorded session has one per hotspot). */
    fun updateAll(newPins: List<PeakPin>) {
        pins = newPins
        val st = style ?: return
        if (!st.isFullyLoaded) return
        st.getSourceAs<GeoJsonSource>(SRC_AREA)?.setGeoJson(areaJson(newPins))
        st.getSourceAs<GeoJsonSource>(SRC_PIN)?.setGeoJson(pinJson(newPins))
    }

    override fun install(map: MapLibreMap, style: Style, belowLayerId: String) {
        this.style = style
        if (!style.isFullyLoaded || style.getSource(SRC_PIN) != null) return
        style.addImage(IMAGE, image ?: drawPin(density).also { image = it })
        style.addSource(GeoJsonSource(SRC_AREA, areaJson(pins)))
        style.addSource(GeoJsonSource(SRC_PIN, pinJson(pins)))
        val fill = FillLayer(L_FILL, SRC_AREA).withProperties(PropertyFactory.fillColor(COLOR), PropertyFactory.fillOpacity(0.14f))
        val line = LineLayer(L_LINE, SRC_AREA).withProperties(
            PropertyFactory.lineColor(COLOR), PropertyFactory.lineWidth(2.5f),
            PropertyFactory.lineDasharray(arrayOf(2f, 2f)),
        )
        val symbol = SymbolLayer(L_PIN, SRC_PIN).withProperties(
            PropertyFactory.iconImage(IMAGE), PropertyFactory.iconAnchor(Property.ICON_ANCHOR_CENTER),
            PropertyFactory.iconAllowOverlap(true), PropertyFactory.iconIgnorePlacement(true),
        )
        val anchor = belowLayerId.takeIf { style.getLayer(it) != null }
        for (l in listOf(fill, line, symbol)) if (anchor != null) style.addLayerBelow(l, anchor) else style.addLayer(l)
    }

    override fun detach() { style = null }

    override fun onMapClick(map: MapLibreMap, latLng: LatLng, density: Float): Boolean {
        if (style == null || pins.isEmpty()) return false
        val tap = map.projection.toScreenLocation(latLng)
        val r = 32f * density
        val hit = pins.firstOrNull { p ->
            val pt = map.projection.toScreenLocation(LatLng(p.lat, p.lon))
            Math.hypot((pt.x - tap.x).toDouble(), (pt.y - tap.y).toDouble()) <= r
        } ?: return false
        onPinTap(hit)
        return true
    }

    override fun schematic(): MapOverlayPlugin.Schematic {
        if (pins.isEmpty()) return MapOverlayPlugin.Schematic.EMPTY
        val rings = pins.map { p -> circle(p.lat, p.lon, p.radiusM).map { LatLon(it.second, it.first) } }
        return MapOverlayPlugin.Schematic(
            pins.map { MapOverlayPlugin.SchematicMark(LatLon(it.lat, it.lon), COLOR, MapOverlayPlugin.Shape.DIAMOND) },
            rings.map { ring -> MapOverlayPlugin.SchematicLine(ring, List(ring.size) { COLOR }, dashed = true) },
        )
    }

    companion object {
        const val SRC_AREA = "ft-peak-area"
        const val SRC_PIN = "ft-peak-pin"
        const val L_FILL = "ft-peak-fill"
        const val L_LINE = "ft-peak-line"
        const val L_PIN = "ft-peak-pin-symbol"
        const val IMAGE = "ftpk:pin"
        const val COLOR = 0xFFE65100.toInt()
        private const val EMPTY = "{\"type\":\"FeatureCollection\",\"features\":[]}"

        /** The circle as lon/lat pairs (closed ring), 48 points, flat-earth metres. */
        fun circle(lat: Double, lon: Double, radiusM: Double): List<Pair<Double, Double>> {
            val mPerLat = 111_195.0
            val mPerLon = mPerLat * cos(Math.toRadians(lat)).coerceAtLeast(1e-6)
            return (0..48).map { i ->
                val a = Math.PI * 2 * i / 48
                Pair(lon + radiusM * sin(a) / mPerLon, lat + radiusM * cos(a) / mPerLat)
            }
        }

        fun areaJson(pins: List<PeakPin>): String {
            if (pins.isEmpty()) return EMPTY
            val features = pins.joinToString(",") { p ->
                val ring = circle(p.lat, p.lon, p.radiusM).joinToString(",") { String.format(Locale.ROOT, "[%.7f,%.7f]", it.first, it.second) }
                "{\"type\":\"Feature\",\"properties\":{},\"geometry\":{\"type\":\"Polygon\",\"coordinates\":[[$ring]]}}"
            }
            return "{\"type\":\"FeatureCollection\",\"features\":[$features]}"
        }

        fun pinJson(pins: List<PeakPin>): String {
            if (pins.isEmpty()) return EMPTY
            val features = pins.joinToString(",") { p ->
                String.format(Locale.ROOT, "{\"type\":\"Feature\",\"properties\":{},\"geometry\":{\"type\":\"Point\",\"coordinates\":[%.7f,%.7f]}}", p.lon, p.lat)
            }
            return "{\"type\":\"FeatureCollection\",\"features\":[$features]}"
        }

        /** A white-outlined ring with a dot: distinct from the filled markers of finds. */
        fun drawPin(density: Float): Bitmap {
            val s = (36 * density).toInt().coerceAtLeast(24)
            val bmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
            bmp.density = (160 * density).toInt()
            val c = Canvas(bmp)
            val mid = s / 2f
            val white = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); style = Paint.Style.STROKE; strokeWidth = 6f * density }
            val col = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR; style = Paint.Style.STROKE; strokeWidth = 3.5f * density }
            c.drawCircle(mid, mid, 11f * density, white)
            c.drawCircle(mid, mid, 11f * density, col)
            c.drawCircle(mid, mid, 4.5f * density, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() })
            c.drawCircle(mid, mid, 3f * density, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR })
            return bmp
        }
    }
}

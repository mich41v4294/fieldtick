package app.fieldtick.map

import app.fieldtick.map.ui.ChainTrackPlugin
import app.fieldtick.map.ui.PeakMapPlugin
import app.fieldtick.map.ui.PeakPin
import app.fieldtick.map.ui.RevisitMapPlugin
import app.fieldtick.map.ui.RevisitSpot
import app.fieldtick.map.ui.TrimMapPlugin
import app.fieldtick.model.Argb
import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test

/**
 * Golden content of the four plugin overlays (Peak, Trim, Revisit, Chain track), compared as parsed JSON so the digits of a
 * coordinate may be written either way (`14.0000000` or `14`): geometry type, [lon, lat] order, property values.
 */
class PluginGeoJsonGoldenTest {
    private class F(val type: String, val coords: List<Double>, val props: Map<String, String>)

    private fun flat(e: JsonElement, out: MutableList<Double>) {
        if (e is JsonArray) e.forEach { flat(it, out) } else out += e.jsonPrimitive.content.toDouble()
    }

    private fun features(json: String): List<F> {
        val root = Json.parseToJsonElement(json).jsonObject
        assertThat(root["type"]!!.jsonPrimitive.content).isEqualTo("FeatureCollection")
        return root["features"]!!.jsonArray.map {
            val o = it.jsonObject
            assertThat(o["type"]!!.jsonPrimitive.content).isEqualTo("Feature")
            val g = o["geometry"]!!.jsonObject
            val c = mutableListOf<Double>()
            flat(g["coordinates"]!!, c)
            F(g["type"]!!.jsonPrimitive.content, c, (o["properties"] as JsonObject).mapValues { (_, v) -> v.jsonPrimitive.content })
        }
    }

    private fun assertCoords(actual: List<Double>, vararg expected: Double) {
        assertThat(actual).hasSize(expected.size)
        actual.forEachIndexed { i, v -> assertThat(v).isWithin(1e-7).of(expected[i]) }
    }

    @Test fun `peak area and pin`() {
        val pins = listOf(PeakPin(50.0, 14.0, 20.0), PeakPin(-33.5, 151.25, 5.0))
        val area = features(PeakMapPlugin.areaJson(pins))
        assertThat(area.map { it.type }).containsExactly("Polygon", "Polygon")
        // 49 closed-ring points, lon/lat pairs; the ring starts and ends at the north point of the circle.
        assertThat(area[0].coords).hasSize(98)
        assertCoords(area[0].coords.take(2), 14.0, 50.0 + 20.0 / app.fieldtick.geo.Geo.METERS_PER_DEG_LAT)
        assertThat(area[0].coords.take(2)).isEqualTo(area[0].coords.takeLast(2))
        assertThat(area[0].props).isEmpty()
        val pin = features(PeakMapPlugin.pinJson(pins))
        assertThat(pin.map { it.type }).containsExactly("Point", "Point")
        assertCoords(pin[0].coords, 14.0, 50.0)
        assertCoords(pin[1].coords, 151.25, -33.5)
        assertThat(PeakMapPlugin.areaJson(emptyList())).isEqualTo(GeoJsonBuilder.EMPTY)
        assertThat(PeakMapPlugin.pinJson(emptyList())).isEqualTo(GeoJsonBuilder.EMPTY)
    }

    @Test fun `trim lines and points`() {
        val s = TrimMapPlugin.State(
            cut = listOf(listOf(LatLon(50.0, 14.0), LatLon(50.001, 14.002)), listOf(LatLon(51.0, 15.0)), listOf(LatLon(49.0, 13.0), LatLon(49.1, 13.1), LatLon(49.2, 13.2))),
            newStarts = listOf(LatLon(50.5, 14.5)),
            newEnds = listOf(LatLon(50.6, 14.6)),
            realEnds = listOf(LatLon(50.4, 14.4), LatLon(50.7, 14.7)),
        )
        val lines = features(TrimMapPlugin.linesJson(s))
        assertThat(lines.map { it.type }).containsExactly("LineString", "LineString")
        assertCoords(lines[0].coords, 14.0, 50.0, 14.002, 50.001)
        assertThat(lines[1].coords).hasSize(6)
        val pts = features(TrimMapPlugin.pointsJson(s))
        assertThat(pts.map { it.props["k"] }).containsExactly("r", "r", "s", "e").inOrder()
        assertCoords(pts[2].coords, 14.5, 50.5)
        assertCoords(pts[3].coords, 14.6, 50.6)
        assertThat(features(TrimMapPlugin.linesJson(TrimMapPlugin.State()))).isEmpty()
        assertThat(features(TrimMapPlugin.pointsJson(TrimMapPlugin.State()))).isEmpty()
    }

    @Test fun `revisit spots`() {
        val spots = listOf(RevisitSpot("a1", 50.25, 14.75, "x"), RevisitSpot("b2", -10.5, -70.125, "y"))
        val f = features(RevisitMapPlugin.toGeoJson(spots))
        assertThat(f.map { it.type }).containsExactly("Point", "Point")
        assertThat(f.map { it.props["id"] }).containsExactly("a1", "b2").inOrder()
        assertCoords(f[0].coords, 14.75, 50.25)
        assertCoords(f[1].coords, -70.125, -10.5)
        assertThat(RevisitMapPlugin.toGeoJson(emptyList())).isEqualTo(GeoJsonBuilder.EMPTY)
    }

    @Test fun `chain track segments`() {
        val segs = listOf(
            ChainTrackPlugin.Segment(listOf(LatLon(50.0, 14.0), LatLon(50.1, 14.1)), 0xFF00AA55.toInt()),
            ChainTrackPlugin.Segment(listOf(LatLon(50.2, 14.2)), 0xFF000000.toInt()),
            ChainTrackPlugin.Segment(listOf(LatLon(51.0, 15.0), LatLon(51.5, 15.5), LatLon(52.0, 16.0)), 0xFFFF8800.toInt()),
        )
        val f = features(ChainTrackPlugin.json(segs))
        assertThat(f.map { it.type }).containsExactly("LineString", "LineString")
        assertThat(f.map { it.props["c"] }).containsExactly("#00AA55", "#FF8800").inOrder()
        assertCoords(f[0].coords, 14.0, 50.0, 14.1, 50.1)
        assertThat(f[1].coords).hasSize(6)
        assertThat(features(ChainTrackPlugin.json(emptyList()))).isEmpty()
        assertThat(Argb.hex(0xFF0A0B0C.toInt())).isEqualTo("#0A0B0C")
    }
}

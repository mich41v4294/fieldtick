package app.fieldtick.map

import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.Argb
import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test

class OverlayGeoJsonTest {
    private fun features(s: String) = Json.parseToJsonElement(s).jsonObject["features"]!!.jsonArray.map { it.jsonObject }
    private fun props(f: kotlinx.serialization.json.JsonObject) = f["properties"]!!.jsonObject

    @Test
    fun `heat cells carry colour and count-based opacity`() {
        val g = HeatGridAggregator(4.0)
        repeat(8) { g.add(50.0, 14.0, 2.0) }
        g.add(50.001, 14.0, 0.1)
        val f = features(OverlayGeoJson.heatCells(g.snapshot(), DoseColorScale()))
        assertThat(f).hasSize(2)
        val hot = f.single { props(it)["count"]!!.jsonPrimitive.content == "8" }
        assertThat(props(hot)["opacity"]!!.jsonPrimitive.content.toDouble()).isEqualTo(0.72)
        assertThat(props(hot)["band"]!!.jsonPrimitive.content).isEqualTo(MapBand.NOTICE.ordinal.toString())
        assertThat(OverlayGeoJson.heatOpacity(1)).isLessThan(OverlayGeoJson.heatOpacity(3))
        assertThat(OverlayGeoJson.heatOpacity(0)).isEqualTo(0.0)
        assertThat(OverlayGeoJson.heatCells(emptyList(), DoseColorScale())).isEqualTo(GeoJsonBuilder.EMPTY)
    }

    @Test
    fun `heat cell budget keeps the hottest`() {
        val g = HeatGridAggregator(4.0)
        for (i in 0 until 50) g.add(50.0 + i * 1e-4, 14.0, i.toDouble() / 10)
        val f = features(OverlayGeoJson.heatCells(g.snapshot().shuffled(), DoseColorScale(), maxCells = 10))
        assertThat(f).hasSize(10)
        assertThat(f.minOf { props(it)["band"]!!.jsonPrimitive.content.toInt() }).isAtLeast(MapBand.NOTICE.ordinal)
    }

    @Test
    fun `finds mark the selected one and draw it last`() {
        val finds = listOf(
            MapFind("a", 50.0, 14.0, "A", 0.1),
            MapFind("b", 50.001, 14.0, "B", null, AlarmLevel.WARNING),
            MapFind("bad", Double.NaN, 14.0, "bad"),
        )
        val f = features(OverlayGeoJson.finds(finds, "a", DoseColorScale()))
        assertThat(f.map { props(it)["id"]!!.jsonPrimitive.content }).containsExactly("b", "a").inOrder()
        assertThat(props(f.last())["selected"]!!.jsonPrimitive.content).isEqualTo("true")
        val warningFind = finds[1]
        assertThat(props(f.first())["color"]!!.jsonPrimitive.content).isEqualTo(Argb.hex(FindStyle.colorArgb(warningFind, DoseColorScale())))
        // Colour is never the only cue: the band also picks the marker shape.
        assertThat(props(f.first())["shape"]!!.jsonPrimitive.content).isEqualTo("triangle")
        assertThat(props(f.last())["shape"]!!.jsonPrimitive.content).isEqualTo("circle")
    }

    @Test
    fun `position with heading and accuracy disc`() {
        val (acc, pt) = OverlayGeoJson.position(MapPosition(50.0, 14.0, 12f, headingDeg = -45f))
        assertThat(features(acc)).hasSize(1)
        val p = props(features(pt).single())
        assertThat(p["kind"]!!.jsonPrimitive.content).isEqualTo("heading")
        assertThat(p["heading"]!!.jsonPrimitive.content.toDouble()).isEqualTo(315.0)
        val (acc2, pt2) = OverlayGeoJson.position(MapPosition(50.0, 14.0, 0f))
        assertThat(acc2).isEqualTo(GeoJsonBuilder.EMPTY)
        assertThat(props(features(pt2).single())["kind"]!!.jsonPrimitive.content).isEqualTo("dot")
        assertThat(OverlayGeoJson.position(null)).isEqualTo(GeoJsonBuilder.EMPTY to GeoJsonBuilder.EMPTY)
    }

    @Test
    fun `detector and guide`() {
        assertThat(features(OverlayGeoJson.detector(DetectorLastKnown(50.0, 14.0, 0)))).hasSize(1)
        assertThat(OverlayGeoJson.detector(null)).isEqualTo(GeoJsonBuilder.EMPTY)
        assertThat(features(OverlayGeoJson.guide(MapPosition(50.0, 14.0, 3f), LatLon(50.001, 14.0)))).hasSize(1)
        assertThat(OverlayGeoJson.guide(null, LatLon(50.0, 14.0))).isEqualTo(GeoJsonBuilder.EMPTY)
    }
}

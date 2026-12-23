package app.fieldtick.map

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test

class GeoJsonTest {
    private fun fixed(v: Double) = StringBuilder().also { GeoJsonBuilder.appendFixed7(it, v) }.toString()

    @Test
    fun `fixed point formatting is locale free and compact`() {
        assertThat(fixed(14.0)).isEqualTo("14")
        assertThat(fixed(14.5)).isEqualTo("14.5")
        assertThat(fixed(-0.00000004)).isEqualTo("0")
        assertThat(fixed(-12.3456789)).isEqualTo("-12.3456789")
        assertThat(fixed(50.12345678)).isEqualTo("50.1234568")
        assertThat(fixed(-0.5)).isEqualTo("-0.5")
        assertThat(fixed(0.0000001)).isEqualTo("0.0000001")
        assertThat(fixed(Double.NaN)).isEqualTo("0")
    }

    @Test
    fun `builder emits valid GeoJSON with escaped properties`() {
        val json = GeoJsonBuilder()
            .point(50.0, 14.0, mapOf("id" to "a\"b\\c\n", "n" to 3, "d" to 0.25, "b" to true, "nil" to null, "nan" to Double.NaN))
            .lineString(doubleArrayOf(50.0, 50.1), doubleArrayOf(14.0, 14.1))
            .lineString(doubleArrayOf(50.0), doubleArrayOf(14.0)) // too short → skipped
            .rectangle(GeoBounds(50.0, 14.0, 50.1, 14.1))
            .polygon(listOf(LatLon(0.0, 0.0), LatLon(1.0, 0.0), LatLon(1.0, 1.0), LatLon(0.0, 0.0)))
            .build()
        val root = Json.parseToJsonElement(json).jsonObject
        val features = root["features"]!!.jsonArray
        assertThat(features).hasSize(4)
        val p = features[0].jsonObject
        assertThat(p["geometry"]!!.jsonObject["coordinates"].toString()).isEqualTo("[14,50]") // lon,lat order
        val props = p["properties"] as JsonObject
        assertThat(props["id"]!!.jsonPrimitive.content).isEqualTo("a\"b\\c\n")
        assertThat(props["n"]!!.jsonPrimitive.content).isEqualTo("3")
        assertThat(props["nan"].toString()).isEqualTo("null")
        val ring = features[2].jsonObject["geometry"]!!.jsonObject["coordinates"]!!.jsonArray[0].jsonArray
        assertThat(ring).hasSize(5)
        assertThat(ring.first()).isEqualTo(ring.last())
    }

    @Test
    fun `empty collection constant parses`() {
        assertThat(Json.parseToJsonElement(GeoJsonBuilder.EMPTY).jsonObject["features"]!!.jsonArray).isEmpty()
        assertThat(GeoJsonBuilder().build()).isEqualTo(GeoJsonBuilder.EMPTY)
    }
}

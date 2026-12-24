package app.fieldtick.map

import app.fieldtick.model.CustomMapArea
import app.fieldtick.model.CustomMapLayer
import app.fieldtick.model.CustomMapPath
import app.fieldtick.model.CustomMapPathKind
import app.fieldtick.model.CustomMapPoint
import app.fieldtick.model.CustomMapSegment
import app.fieldtick.model.CustomMapStyle
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class CustomMapGeoJsonTest {
    @Test
    fun rendersEveryGenericGeometryAndOsmAndStyle() {
        val point = CustomMapPoint(49.0, 14.0, style = CustomMapStyle(color = "#80FF5020"))
        val route = CustomMapPath(
            kind = CustomMapPathKind.ROUTE,
            style = CustomMapStyle(color = "blue", width = "bold", lineStyle = "dashed"),
            segments = listOf(CustomMapSegment(points = listOf(point, CustomMapPoint(49.1, 14.1)))),
        )
        val area = CustomMapArea(
            rings = listOf(listOf(
                CustomMapPoint(49.0, 14.0), CustomMapPoint(49.0, 14.1),
                CustomMapPoint(49.1, 14.1), CustomMapPoint(49.1, 14.0),
            )),
        )
        val json = CustomMapGeoJson.layers(listOf(CustomMapLayer(waypoints = listOf(point), routes = listOf(route), areas = listOf(area))))
        assertThat(json).contains("\"type\":\"Point\"")
        assertThat(json).contains("\"type\":\"LineString\"")
        assertThat(json).contains("\"type\":\"Polygon\"")
        assertThat(json).contains("#FF5020")
        assertThat(json).contains("#0000ff")
        assertThat(json).contains("dashed")
        assertThat(json).contains("custom_width")
    }

    @Test
    fun colorAndWidthParsingAcceptsOsmAndForms() {
        assertThat(CustomMapGeoJson.colorHex("#00000000", "#000000")).isEqualTo("#000000")
        assertThat(CustomMapGeoJson.colorHex("#80FF5020", "#000000")).isEqualTo("#FF5020")
        assertThat(CustomMapGeoJson.colorHex("red", "#000000")).isEqualTo("#ff0000")
        assertThat(CustomMapGeoJson.alpha("#80FF5020")).isWithin(0.001).of(128.0 / 255.0)
        assertThat(CustomMapGeoJson.alpha("#8ABC")).isWithin(0.001).of(8.0 / 15.0)
        assertThat(CustomMapGeoJson.width("thin")).isEqualTo(1.5f)
        assertThat(CustomMapGeoJson.width("7")).isEqualTo(7f)
        assertThat(CustomMapGeoJson.width("invalid")).isEqualTo(3f)
    }
}

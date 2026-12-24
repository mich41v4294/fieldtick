package app.fieldtick.map

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertThrows
import org.junit.Test

class UserMapContentTest {
    @Test
    fun `OSMAND GPX waypoints routes tracks and extensions use generic features`() {
        val gpx = """
            <gpx xmlns="http://www.topografix.com/GPX/1/1" version="1.1">
              <metadata><name>User dataset</name></metadata>
              <wpt lat="50.1" lon="14.2"><name>Lookout</name><extensions><custom>keep me</custom></extensions></wpt>
              <rte><name>Route</name><rtept lat="50.2" lon="14.3"/><rtept lat="50.3" lon="14.4"/></rte>
              <trk><name>Track</name><trkseg><trkpt lat="50.4" lon="14.5"/><trkpt lat="50.5" lon="14.6"/></trkseg>
                <trkseg><trkpt lat="50.6" lon="14.7"/><trkpt lat="50.7" lon="14.8"/></trkseg></trk>
            </gpx>
        """.trimIndent()

        val content = UserMapContentParser.parse(gpx)
        assertThat(content.name).isEqualTo("User dataset")
        assertThat(content.features).hasSize(3)
        val point = content.features[0] as UserMapFeature.Point
        assertThat(point.name).isEqualTo("Lookout")
        assertThat(point.at).isEqualTo(UserMapPoint(50.1, 14.2))
        assertThat(point.properties["extension.custom"]).isEqualTo("keep me")
        assertThat(content.features[1]).isInstanceOf(UserMapFeature.Route::class.java)
        val track = content.features[2] as UserMapFeature.Track
        assertThat(track.segments).hasSize(2)
        assertThat(track.segments[0][1]).isEqualTo(UserMapPoint(50.5, 14.6))
        assertThat(content.toGeoJson()).contains("MultiLineString")
    }

    @Test
    fun `GeoJSON points areas routes and multi geometries survive a generic round trip`() {
        val geoJson = """
            {"type":"FeatureCollection","features":[
              {"type":"Feature","id":"p","properties":{"name":"Point"},"geometry":{"type":"Point","coordinates":[14.2,50.1]}},
              {"type":"Feature","id":"r","geometry":{"type":"LineString","coordinates":[[14.3,50.2],[14.4,50.3]]}},
              {"type":"Feature","id":"a","geometry":{"type":"Polygon","coordinates":[[[14.0,50.0],[15.0,50.0],[15.0,51.0],[14.0,50.0]]]}},
              {"type":"Feature","id":"m","geometry":{"type":"MultiPoint","coordinates":[[14.5,50.5],[14.6,50.6]]}}
            ]}
        """.trimIndent()

        val content = UserMapContentParser.parseGeoJson(geoJson)
        assertThat(content.features).hasSize(5)
        assertThat(content.features[0]).isInstanceOf(UserMapFeature.Point::class.java)
        assertThat(content.features[1]).isInstanceOf(UserMapFeature.Route::class.java)
        val area = content.features[2] as UserMapFeature.Area
        assertThat(area.rings.single().first()).isEqualTo(area.rings.single().last())
        val multi = content.features.drop(3).map { it as UserMapFeature.Point }
        assertThat(multi.map { it.id }).containsExactly("m-0", "m-1").inOrder()

        val roundTrip = Json.parseToJsonElement(content.toGeoJson()).jsonObject
        assertThat(roundTrip.getValue("features").jsonArray).hasSize(5)
    }

    @Test
    fun `parser rejects a DOCTYPE instead of resolving external entities`() {
        assertThrows(Exception::class.java) {
            UserMapContentParser.parseGpx("<!DOCTYPE gpx [<!ENTITY x SYSTEM 'file:///etc/passwd'>]><gpx/>")
        }
    }
}

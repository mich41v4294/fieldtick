package app.fieldtick.export

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

class GpxReadForMapTest {
    private val gpx = """
        <gpx version="1.1" creator="t" xmlns="http://www.topografix.com/GPX/1/1" xmlns:osmand="https://osmand.net">
        <metadata><name>Mines</name></metadata>
        <wpt lat="49.5" lon="15.6"><extensions><osmand:icon>tunnel</osmand:icon><osmand:color>#ff0000</osmand:color></extensions>
          <name>Example adit</name><desc>&lt;b&gt;long html&lt;/b&gt;</desc><sym>mine</sym><type>Area 1001</type><ele>300</ele></wpt>
        <wpt lat="200" lon="15"><name>bad</name></wpt>
        <trk><name>T</name><trkseg><trkpt lat="1" lon="2"/><trkpt lat="1.5" lon="2.5"/></trkseg></trk>
        </gpx>
    """.trimIndent()

    @Test
    fun keepsWhatTheMapAndTheTapDetailsNeed() {
        val light = GpxReader.readForMap(gpx.byteInputStream())
        val full = GpxReader.read(gpx.byteInputStream())
        assertThat(light.stats).isEqualTo(full.stats)
        assertThat(light.errorCount).isEqualTo(full.errorCount)
        assertThat(light.layer.name).isEqualTo("Mines")
        val p = light.layer.waypoints.single()
        assertThat(p.lat).isEqualTo(49.5)
        assertThat(p.lon).isEqualTo(15.6)
        assertThat(p.name).isEqualTo("Example adit")
        assertThat(p.symbol).isEqualTo("mine")
        assertThat(p.type).isEqualTo("Area 1001")
        assertThat(p.style.color).isEqualTo("#ff0000")
        assertThat(p.style.icon).isEqualTo("tunnel")
        assertThat(p.extensions["osmand:icon"]).isEqualTo("tunnel")
        // The tap details need the waypoint's own text; the rebuilt extension XML is not retained.
        assertThat(p.description).isEqualTo("<b>long html</b>")
        assertThat(p.extensionXml).isEmpty()
        assertThat(p.elevationM).isNull()
        assertThat(light.layer.tracks.single().segments.single().points).hasSize(2)
        // The full reader still keeps everything.
        assertThat(full.layer.waypoints.single().description).contains("long html")
        assertThat(full.layer.waypoints.single().extensionXml).contains("osmand:icon")
    }

    @Test
    fun honoursTheSizeCapAndRejectsDoctype() {
        assertThrows(ExportFormatException::class.java) { GpxReader.readForMap(gpx.byteInputStream(), maxBytes = 64) }
        val xxe = "<!DOCTYPE gpx [<!ENTITY x \"y\">]><gpx version=\"1.1\"/>"
        assertThrows(ExportFormatException::class.java) { GpxReader.readForMap(xxe.byteInputStream()) }
    }

    @Test
    fun stopsAsSoonAsMorePointsThanTheBudgetAreRetained() {
        val points = (1..50).joinToString("") { """<wpt lat="$it" lon="1"/>""" }
        val doc = """<gpx version="1.1" creator="t" xmlns="http://www.topografix.com/GPX/1/1">$points</gpx>"""
        assertThat(GpxReader.readForMap(doc.byteInputStream(), maxPoints = 50).layer.waypoints).hasSize(50)
        val e = assertThrows(ExportFormatException::class.java) { GpxReader.readForMap(doc.byteInputStream(), maxPoints = 49) }
        assertThat(e.message).contains("too many")
    }
}

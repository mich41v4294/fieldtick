package app.fieldtick.export

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.InputStream

class GpxReaderTest {
    @Test
    fun readsCoreAndOsmAndFeatures() {
        val result = GpxReader.read(fixture("osmand-full.gpx"))
        assertThat(result.errors).isEmpty()
        val layer = result.layer
        assertThat(layer.name).isEqualTo("Universal survey")
        assertThat(layer.creator).isEqualTo("Fixture Creator")
        assertThat(layer.metadata.authorName).isEqualTo("Example Author")
        assertThat(layer.metadata.authorEmail).isEqualTo("author@example.org")
        assertThat(layer.metadata.copyrightAuthor).isEqualTo("Example Holder")
        assertThat(layer.metadata.links).hasSize(1)
        assertThat(layer.metadata.createdAtMs).isNotNull()
        assertThat(layer.waypoints).hasSize(2)
        val point = layer.waypoints.first()
        assertThat(point.elevationM).isEqualTo(123.5)
        assertThat(point.timestampMs).isNotNull()
        assertThat(point.links.single().href).isEqualTo("https://example.org/point")
        assertThat(point.satellites).isEqualTo(8)
        assertThat(point.dgpsId).isEqualTo(42)
        assertThat(point.style.icon).isEqualTo("historic_castle")
        assertThat(point.extensions["osmand:name_-_en"]).isEqualTo("First point EN")
        assertThat(layer.pointGroups["castle"]?.color).isEqualTo("#FF0000")

        val route = layer.routes.single()
        assertThat(route.kind.name).isEqualTo("ROUTE")
        assertThat(route.number).isEqualTo(7)
        assertThat(route.links.single().href).isEqualTo("https://example.org/route")
        assertThat(route.style.width).isEqualTo("bold")
        assertThat(route.segments.single().points).hasSize(2)
        assertThat(route.segments.single().points.first().speedMps).isEqualTo(1.25)
        assertThat(route.segments.single().points.first().headingDeg).isEqualTo(90.0)
        assertThat(route.segments.single().points.first().extensions["profile"]).isEqualTo("pedestrian")

        val track = layer.tracks.single()
        assertThat(track.segments).hasSize(2)
        assertThat(track.segments.first().points).hasSize(2)
        assertThat(track.segments.first().points.first().speedMps).isEqualTo(2.5)
        assertThat(track.segments.first().points.first().extensions["gpxtpx:hr"]).isEqualTo("145")
        assertThat(track.segments.first().routeSegments.single()["id"]).isEqualTo("road-1")
        assertThat(track.segments.first().routeTypes.single()["t"]).isEqualTo("highway")

        assertThat(layer.areas).hasSize(1)
        assertThat(layer.areas.single().name).isEqualTo("Extension area")
        assertThat(layer.areas.single().rings.single()).hasSize(5) // closed ring
        assertThat(layer.style.color).isEqualTo("#00000080")
        assertThat(layer.unsupportedFeatures).contains("osmand:show_arrows")
        assertThat(layer.totalPointCount).isEqualTo(2 + 2 + 3 + 5)
    }

    @Test
    fun invalidItemsAreSkippedWithClearPaths() {
        val result = GpxReader.read(fixture("invalid-items.gpx"))
        assertThat(result.layer.waypoints).hasSize(1)
        assertThat(result.layer.waypoints.single().name).isEqualTo("Valid")
        assertThat(result.errors).hasSize(3)
        assertThat(result.errors.joinToString("\n")).contains("wpt[2]")
        assertThat(result.errors.joinToString("\n")).contains("trkseg[1]/trkpt[1]/time")
        assertThat(result.errors.joinToString("\n")).contains("trkseg[1]/trkpt[2]")
    }

    @Test
    fun doctypeAndMalformedXmlAreRejected() {
        val doctype = runCatching {
            GpxReader.read("<!DOCTYPE gpx [<!ENTITY x 'x'>]><gpx version=\"1.1\" creator=\"x\"/>")
        }.exceptionOrNull()
        assertThat(doctype).isInstanceOf(ExportFormatException::class.java)
        assertThat(doctype?.message).contains("DOCTYPE")

        val malformed = runCatching {
            GpxReader.read("<gpx version=\"1.1\" creator=\"x\"><wpt lat=\"1\" lon=\"2\">")
        }.exceptionOrNull()
        assertThat(malformed).isInstanceOf(ExportFormatException::class.java)
    }

    @Test
    fun utf16DeclarationIsRejectedAcrossSingleByteReads() {
        val xml = "<!DOCTYPE gpx [<!ENTITY x 'x'>]><gpx version=\"1.1\" creator=\"x\"/>"
        val bytes = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + xml.toByteArray(Charsets.UTF_16LE)
        val oneByteAtATime = object : InputStream() {
            private val delegate = bytes.inputStream()
            override fun read(): Int = delegate.read()
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                delegate.read(buffer, offset, minOf(length, 1))
        }

        val error = runCatching { GpxReader.read(oneByteAtATime) }.exceptionOrNull()
        assertThat(error).isInstanceOf(ExportFormatException::class.java)
        assertThat(error?.message).contains("DOCTYPE")
    }

    @Test
    fun byteLimitIsEnforced() {
        val error = runCatching { GpxReader.read(ByteArray(32).inputStream(), maxBytes = 8) }.exceptionOrNull()
        assertThat(error).isInstanceOf(ExportFormatException::class.java)
        assertThat(error?.message).contains("too large")
    }

    private fun fixture(name: String): String =
        javaClass.getResource("/gpx/$name")!!.readText()
}

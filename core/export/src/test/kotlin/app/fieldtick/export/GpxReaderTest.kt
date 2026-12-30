package app.fieldtick.export

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.InputStream
import java.io.SequenceInputStream
import java.util.Collections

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
    fun nullIslandPositionsAreRejectedButEquatorAndMeridianPointsStay() {
        val xml = "<gpx version=\"1.1\" creator=\"probe\" xmlns=\"http://www.topografix.com/GPX/1/1\">" +
            "<wpt lat=\"0\" lon=\"0\"><name>NoFix</name></wpt>" +
            "<wpt lat=\"0.0\" lon=\"14.5\"><name>Equator</name></wpt>" +
            "<wpt lat=\"49.5\" lon=\"0.0\"><name>Meridian</name></wpt>" +
            "<trk><trkseg><trkpt lat=\"0\" lon=\"0\"/><trkpt lat=\"49\" lon=\"14\"/></trkseg></trk></gpx>"
        val result = GpxReader.read(xml.byteInputStream())
        assertThat(result.layer.waypoints.map { it.name }).containsExactly("Equator", "Meridian").inOrder()
        assertThat(result.errors.joinToString("\n")).contains("invalid coordinates")
        assertThat(result.layer.totalPointCount).isEqualTo(3)
    }

    /**
     * A pathological file with far more invalid items than the retention window must stay cheap:
     * the retained message list is capped while [GpxReader.Result.errorCount] stays exact, so the
     * error list itself can never become the next whole-document-sized allocation.
     */
    @Test
    fun invalidItemsAreCountedBeyondRetainedErrors() {
        val badCount = GpxReader.MAX_RETAINED_ERRORS + 250
        val xml = buildString {
            append("<gpx version=\"1.1\" creator=\"probe\" xmlns=\"http://www.topografix.com/GPX/1/1\">")
            append("<wpt lat=\"49\" lon=\"14\"><name>Valid</name></wpt>")
            repeat(badCount) { append("<wpt lat=\"999\" lon=\"0\"/>") } // out of range => skipped
            append("</gpx>")
        }
        val result = GpxReader.read(xml)
        assertThat(result.layer.waypoints).hasSize(1)
        assertThat(result.errors).hasSize(GpxReader.MAX_RETAINED_ERRORS)
        assertThat(result.errorCount).isEqualTo(badCount)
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

    @Test
    fun largePrologCommentDoesNotNeedCommentSizedHeap() {
        // This is the constrained-heap probe that previously failed in Xerces scanComment. The
        // comment is generated rather than allocated, so the test also guards the streaming path.
        val result = GpxReader.read(largePrologComment(38 * 1024 * 1024))
        assertThat(result.layer.totalPointCount).isEqualTo(1)
    }

    /**
     * Constrained-heap regression (run by the `gpxMemoryTest` task) for large real-world exports:
     * a ~22 MiB track of 200k points must parse while streaming, retaining only the point model —
     * never a document-sized String or byte[].
     */
    @Test
    fun largeGeneratedTrackStreamsInConstrainedHeap() {
        val result = GpxReader.read(largeTrack(200_000))
        val track = result.layer.tracks.single()
        assertThat(result.errors).isEmpty()
        assertThat(track.segments.single().points).hasSize(200_000)
        assertThat(result.layer.totalPointCount).isEqualTo(200_000)
        assertThat(track.segments.single().points.last().timestampMs).isNotNull()
    }

    /**
     * Constrained-heap regression (run by the `gpxMemoryTest` task): the reported failure shape —
     * a multi-MiB prolog comment in front of a large track. The comment must be dropped by the
     * streaming filter (never buffered document-sized) while the parsed track model is the only
     * large retained structure.
     */
    @Test
    fun largePrologCommentAndTrackCombinedStreamsInConstrainedHeap() {
        val commentBytes = 12 * 1024 * 1024
        val comment = object : InputStream() {
            private var remaining = commentBytes
            override fun read(): Int {
                if (remaining == 0) return -1
                remaining--
                return 'x'.code
            }

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (remaining == 0) return -1
                val count = minOf(length, remaining)
                buffer.fill('x'.code.toByte(), offset, offset + count)
                remaining -= count
                return count
            }
        }
        val combined = SequenceInputStream(
            Collections.enumeration(
                listOf(
                    "<!--".toByteArray(Charsets.US_ASCII).inputStream(),
                    comment,
                    "-->".toByteArray(Charsets.US_ASCII).inputStream(),
                    largeTrack(120_000),
                ),
            ),
        )
        val result = GpxReader.read(combined)
        val track = result.layer.tracks.single()
        assertThat(result.errors).isEmpty()
        assertThat(track.segments.single().points).hasSize(120_000)
        assertThat(result.layer.totalPointCount).isEqualTo(120_000)
    }

    /** Streams a GPX with [points] track points without ever building the file in memory. */
    private fun largeTrack(points: Int): InputStream {
        val head = ("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" +
            "<gpx version=\"1.1\" creator=\"probe\" xmlns=\"http://www.topografix.com/GPX/1/1\">" +
            "<trk><name>Big survey</name><trkseg>").toByteArray(Charsets.US_ASCII)
        val row = ("<trkpt lat=\"50.123456\" lon=\"14.654321\"><ele>250.5</ele>" +
            "<time>2026-06-21T17:31:14Z</time></trkpt>").toByteArray(Charsets.US_ASCII)
        val tail = "</trkseg></trk></gpx>".toByteArray(Charsets.US_ASCII)
        val repeated = object : InputStream() {
            private var remaining = points
            private var pos = 0
            override fun read(): Int {
                if (remaining == 0) return -1
                val b = row[pos].toInt() and 0xFF
                pos++
                if (pos == row.size) { pos = 0; remaining-- }
                return b
            }

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (remaining == 0) return -1
                var count = 0
                while (count < length && remaining > 0) {
                    buffer[offset + count] = row[pos]
                    pos++
                    count++
                    if (pos == row.size) { pos = 0; remaining-- }
                }
                return count
            }
        }
        return SequenceInputStream(
            Collections.enumeration(listOf(head.inputStream(), repeated, tail.inputStream())),
        )
    }

    @Test
    fun commentFilterPreservesCdataAndUtf16() {
        val xml = "<?note <!-- processing instruction -->?><gpx version=\"1.1\" creator=\"test\" " +
            "xmlns=\"http://www.topografix.com/GPX/1/1\"><metadata><name><![CDATA[<!-- keep this -->]]></name></metadata>" +
            "<wpt lat=\"49\" lon=\"14\"/></gpx>"
        val utf16 = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + xml.toByteArray(Charsets.UTF_16LE)
        val result = GpxReader.read(utf16.inputStream())
        assertThat(result.layer.metadata.name).isEqualTo("<!-- keep this -->")
        assertThat(result.layer.totalPointCount).isEqualTo(1)
    }

    private fun largePrologComment(commentBytes: Int): InputStream {
        val comment = object : InputStream() {
            private var remaining = commentBytes
            override fun read(): Int {
                if (remaining == 0) return -1
                remaining--
                return 'x'.code
            }

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (remaining == 0) return -1
                val count = minOf(length, remaining)
                buffer.fill('x'.code.toByte(), offset, offset + count)
                remaining -= count
                return count
            }
        }
        val prefix = "<!--".toByteArray(Charsets.US_ASCII)
        val suffix = ("--><gpx version=\"1.1\" creator=\"probe\" " +
            "xmlns=\"http://www.topografix.com/GPX/1/1\"><wpt lat=\"49\" lon=\"14\"/></gpx>").toByteArray(Charsets.US_ASCII)
        return SequenceInputStream(Collections.enumeration(listOf(prefix.inputStream(), comment, suffix.inputStream())))
    }

    private fun fixture(name: String): String =
        javaClass.getResource("/gpx/$name")!!.readText()
}

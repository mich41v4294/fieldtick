package app.fieldtick.export

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.InputStream
import java.io.SequenceInputStream
import java.time.OffsetDateTime
import java.util.Collections

/**
 * Regression tests for the geometry-free [GpxReader.scan] path, the exact 200 MiB cap, large XML
 * comments, bounded memory and clean failures. The cap tests that need a 200 MiB document stream a
 * generated document (never materialised); the constrained-heap ones are also run by `gpxMemoryTest`.
 */
class GpxScanAndLimitsTest {

    // ---- Counts ---------------------------------------------------------------------------

    @Test
    fun waypointsAreCountedApartFromTrackPointsInReadAndScan() {
        val gpx = """<?xml version="1.0"?><gpx version="1.1" creator="t" xmlns="http://www.topografix.com/GPX/1/1">
            <metadata><name>Halda</name></metadata>
            <wpt lat="50.0" lon="14.0"><name>A</name></wpt><wpt lat="50.1" lon="14.1"><name>B</name></wpt>
            <trk><name>T</name><trkseg><trkpt lat="50.0" lon="14.0"/><trkpt lat="50.2" lon="14.2"/><trkpt lat="50.3" lon="14.3"/></trkseg></trk></gpx>"""
        val read = GpxReader.read(gpx)
        assertThat(read.layer.name).isEqualTo("Halda")
        assertThat(read.stats.waypointCount).isEqualTo(2)
        assertThat(read.stats.pointCount).isEqualTo(5)
        val scan = GpxReader.scan(gpx.byteInputStream(), GpxReader.DEFAULT_MAX_BYTES)
        assertThat(scan.stats.waypointCount).isEqualTo(2)
        assertThat(scan.stats.pointCount).isEqualTo(5)
    }

    // ---- Limit semantics ------------------------------------------------------------------

    @Test
    fun capIsExactly200MebibytesBinary() {
        // Project convention: MB/MiB limits are binary (1 MiB = 1,048,576 bytes), see ImportSizeCaps.
        assertThat(GpxReader.DEFAULT_MAX_BYTES).isEqualTo(209_715_200)
        assertThat(GpxReader.DEFAULT_MAX_BYTES.toLong()).isEqualTo(200L * 1024 * 1024)
    }

    @Test
    fun documentExactlyAtSmallCapIsAcceptedAndOneByteOverIsRejected() {
        val cap = 1_000_000
        assertThat(GpxReader.scan(exactSizeGpx(cap.toLong()), cap).stats.pointCount).isEqualTo(1)
        val e = assertThrows(ExportFormatException::class.java) { GpxReader.scan(exactSizeGpx(cap + 1L), cap) }
        assertThat(e.message).contains("too large")
    }

    /** Run by `gpxMemoryTest` (128 MiB heap): a document of exactly 200 MiB streams without a document-sized allocation. */
    @Test
    fun documentOfExactly200MiBIsAcceptedInConstrainedHeap() {
        val result = GpxReader.scan(exactSizeGpx(GpxReader.DEFAULT_MAX_BYTES.toLong()))
        assertThat(result.stats.pointCount).isEqualTo(1)
        assertThat(result.errors).isEmpty()
    }

    /** Run by `gpxMemoryTest`: one byte above 200 MiB fails cleanly with the size error, not OOM. */
    @Test
    fun documentOneByteAbove200MiBIsRejectedCleanlyInConstrainedHeap() {
        val e = assertThrows(ExportFormatException::class.java) {
            GpxReader.scan(exactSizeGpx(GpxReader.DEFAULT_MAX_BYTES + 1L))
        }
        assertThat(e.message).contains("too large")
    }

    /** Run by `gpxMemoryTest`: a 100 MiB comment *inside* the document, then more track data. */
    @Test
    fun hugeCommentInsideDocumentStreamsInConstrainedHeap() {
        val result = GpxReader.scan(exactSizeGpx(100L * 1024 * 1024))
        assertThat(result.stats.pointCount).isEqualTo(1)
    }

    // ---- scan() equals read() -------------------------------------------------------------

    @Test
    fun scanReportsTheSameFactsAsFullReadOnFixtures() {
        for (name in listOf("osmand-full.gpx", "invalid-items.gpx")) {
            val full = GpxReader.read(fixture(name))
            val scanned = GpxReader.scan(fixture(name))
            assertThat(scanned.stats).isEqualTo(GpxReader.Stats.of(full.layer))
            assertThat(scanned.errors).isEqualTo(full.errors)
            assertThat(scanned.errorCount).isEqualTo(full.errorCount)
            assertThat(scanned.layer.name).isEqualTo(full.layer.name)
            assertThat(scanned.layer.metadata).isEqualTo(full.layer.metadata)
            assertThat(scanned.layer.unsupportedFeatures.sorted()).isEqualTo(full.layer.unsupportedFeatures.sorted())
            assertThat(scanned.layer.areas).isEqualTo(full.layer.areas)
        }
    }

    @Test
    fun scanDoesNotRetainPointGeometry() {
        val scanned = GpxReader.scan(fixture("osmand-full.gpx"))
        assertThat(scanned.layer.waypoints).isEmpty()
        assertThat(scanned.layer.tracks.flatMap { it.segments }.sumOf { it.points.size }).isEqualTo(0)
        assertThat(scanned.layer.routes.flatMap { it.segments }.sumOf { it.points.size }).isEqualTo(0)
        assertThat(scanned.stats.pointCount).isGreaterThan(0)
    }

    @Test
    fun scanMatchesFullReadForUnsupportedPointExtensionsAndInvalidItems() {
        val gpx = """
            <gpx version="1.1" creator="t" xmlns="http://www.topografix.com/GPX/1/1" xmlns:osmand="https://osmand.net">
              <wpt lat="49" lon="14"><extensions><osmand:color_palette>x</osmand:color_palette></extensions></wpt>
              <wpt lat="95" lon="14"/>
              <wpt lat="49" lon="14"><time>garbage</time></wpt>
              <rte><rtept lat="1" lon="2"><extensions><osmand:show_arrows>true</osmand:show_arrows></extensions></rtept></rte>
              <trk><trkseg>
                <trkpt lat="1" lon="2"><time>2026-06-21T17:31:14Z</time>
                  <extensions><wrap><split_type>d</split_type></wrap><split_interval/></extensions></trkpt>
                <trkpt lat="x" lon="2"/>
              </trkseg><trkseg><trkpt lat="3" lon="4"/></trkseg></trk>
            </gpx>
        """.trimIndent()
        val full = GpxReader.read(gpx)
        val scanned = GpxReader.scan(gpx.byteInputStream())
        assertThat(full.errorCount).isEqualTo(3)
        assertThat(scanned.errors).isEqualTo(full.errors)
        assertThat(scanned.stats).isEqualTo(GpxReader.Stats.of(full.layer))
        assertThat(scanned.stats.pointCount).isEqualTo(5)
        assertThat(scanned.stats.segmentCount).isEqualTo(3)
        assertThat(scanned.layer.unsupportedFeatures.sorted()).isEqualTo(full.layer.unsupportedFeatures.sorted())
        assertThat(full.layer.unsupportedFeatures).contains("osmand:color_palette")
    }

    @Test
    fun parentExtensionWithoutOwnTextIsNotReportedAsUnsupported() {
        // A node with children and no own text is not a value in the flattened map, in either mode.
        val gpx = "<gpx version=\"1.1\" creator=\"t\" xmlns=\"http://www.topografix.com/GPX/1/1\">" +
            "<wpt lat=\"1\" lon=\"2\"><extensions><split_type><inner>v</inner></split_type></extensions></wpt></gpx>"
        assertThat(GpxReader.read(gpx).layer.unsupportedFeatures).isEmpty()
        assertThat(GpxReader.scan(gpx.byteInputStream()).layer.unsupportedFeatures).isEmpty()
    }

    // ---- Timestamp fast path equals java.time ---------------------------------------------

    @Test
    fun timestampFastPathMatchesJavaTime() {
        val valid = listOf(
            "2026-06-21T17:31:14Z", "2026-06-21T17:31:14.5Z", "2026-06-21T17:31:14.123456789Z",
            "2026-06-21T17:31:14+02:00", "2026-06-21T17:31:14-05:30", "2024-02-29T23:59:59Z",
            "1969-12-31T23:59:59.999Z", "1900-01-01T00:00:00Z", "2262-04-11T23:47:16.854Z",
            "2026-06-21 17:31:14Z", "2026-06-21T17:31:14", "2026-06-21T17:31:14.250",
        )
        for (text in valid) {
            val expected = runCatching { OffsetDateTime.parse(text.replace(' ', 'T')).toInstant().toEpochMilli() }
                .getOrElse {
                    java.time.LocalDateTime.parse(text.replace(' ', 'T')).toInstant(java.time.ZoneOffset.UTC).toEpochMilli()
                }
            val point = GpxReader.read(wpt("<time>$text</time>")).layer.waypoints.single()
            assertThat(point.timestampMs).isEqualTo(expected)
        }
    }

    @Test
    fun invalidTimestampsAreReportedNotImported() {
        for (text in listOf("2026-02-30T00:00:00Z", "2026-13-01T00:00:00Z", "2026-06-21T25:00:00Z", "yesterday")) {
            val result = GpxReader.read(wpt("<time>$text</time>"))
            assertThat(result.layer.waypoints.single().timestampMs).isNull()
            assertThat(result.errors.single()).contains("invalid timestamp")
        }
    }

    // ---- Clean failures -------------------------------------------------------------------

    @Test
    fun doctypeEntityAndMalformedFailAsExportFormatExceptionAndStopTheHelperThread() {
        val bad = listOf(
            "<!DOCTYPE gpx [<!ENTITY x \"y\">]><gpx version=\"1.1\"/>",
            "<gpx version=\"1.1\"><wpt lat=\"1\" lon=\"2\"></gpx>",
            "<gpx version=\"1.1\"><wpt lat=\"1\" lon=\"2\"/>",
            "not xml at all",
            "",
        )
        for (text in bad) {
            assertThrows(text, ExportFormatException::class.java) { GpxReader.scan(text.byteInputStream()) }
            assertThrows(text, ExportFormatException::class.java) { GpxReader.read(text.byteInputStream()) }
        }
        assertThat(waitForNoReadAheadThreads()).isTrue()
    }

    @Test
    fun entityDeclarationDeepInsideALargeDocumentIsRejected() {
        val head = "<gpx version=\"1.1\" creator=\"t\" xmlns=\"http://www.topografix.com/GPX/1/1\"><trk><trkseg>"
        val points = "<trkpt lat=\"1\" lon=\"2\"/>".repeat(100_000)
        val gpx = head + points + "<!ENTITY boom \"x\">" + "</trkseg></trk></gpx>"
        val e = assertThrows(ExportFormatException::class.java) { GpxReader.scan(gpx.byteInputStream()) }
        assertThat(e.message).contains("DOCTYPE or ENTITY")
    }

    @Test
    fun readFailureInTheUnderlyingStreamSurfacesAsFormatException() {
        val broken = object : InputStream() {
            private val head = "<gpx version=\"1.1\" xmlns=\"http://www.topografix.com/GPX/1/1\"><wpt lat=\"1\" lon=\"2\"/>".toByteArray()
            private var pos = 0
            override fun read(): Int = throw java.io.IOException("provider died")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (pos >= head.size) throw java.io.IOException("provider died")
                val n = minOf(len, head.size - pos)
                System.arraycopy(head, pos, b, off, n)
                pos += n
                return n
            }
        }
        val e = assertThrows(Exception::class.java) { GpxReader.scan(broken) }
        assertThat(e.message).contains("provider died")
        assertThat(waitForNoReadAheadThreads()).isTrue()
    }

    // ---- Helpers --------------------------------------------------------------------------

    private fun waitForNoReadAheadThreads(): Boolean {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (System.nanoTime() < deadline) {
            if (Thread.getAllStackTraces().keys.none { it.name == "fieldtick-xml-readahead" && it.isAlive }) return true
            Thread.sleep(20)
        }
        return false
    }

    private fun wpt(inner: String): InputStream =
        ("<gpx version=\"1.1\" creator=\"t\" xmlns=\"http://www.topografix.com/GPX/1/1\">" +
            "<wpt lat=\"49\" lon=\"14\">$inner</wpt></gpx>").byteInputStream()

    private fun fixture(name: String): InputStream =
        checkNotNull(javaClass.classLoader.getResourceAsStream("gpx/$name")) { "missing fixture $name" }

    /**
     * A valid GPX of exactly [total] bytes: head, one waypoint, an XML comment as filler (stripped
     * by the reader and never buffered), closing tag. Streamed from a generator; never materialised.
     */
    private fun exactSizeGpx(total: Long): InputStream {
        val head = ("<gpx version=\"1.1\" creator=\"t\" xmlns=\"http://www.topografix.com/GPX/1/1\">" +
            "<wpt lat=\"49\" lon=\"14\"/><!--").toByteArray(Charsets.US_ASCII)
        val tail = "--></gpx>".toByteArray(Charsets.US_ASCII)
        val fill = total - head.size - tail.size
        require(fill >= 0) { "total too small" }
        val filler = object : InputStream() {
            private var remaining = fill
            override fun read(): Int {
                if (remaining == 0L) return -1
                remaining--
                return 'x'.code
            }

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (remaining == 0L) return -1
                val count = minOf(length.toLong(), remaining).toInt()
                buffer.fill('x'.code.toByte(), offset, offset + count)
                remaining -= count
                return count
            }
        }
        return SequenceInputStream(Collections.enumeration(listOf(head.inputStream(), filler, tail.inputStream())))
    }
}

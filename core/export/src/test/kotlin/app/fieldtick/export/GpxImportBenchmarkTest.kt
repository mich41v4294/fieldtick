package app.fieldtick.export

import com.google.common.truth.Truth.assertThat
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest

/**
 * Large-GPX import-path benchmark, gated behind `-Pfieldtick.gpxBenchmark=true` (run via
 * `./gradlew :core:export:gpxBenchmark`). It writes a representative RadiaCode/OSMAND-style track
 * export to a temp file and times the stages the import hub runs for one file:
 *
 *  1. staging copy (`SafeIngestion.copyFromStream`: bounded copy + SHA-256 into the cache dir),
 *  2. declaration threat scan (`ContentSniffer`'s full-file `XmlSecurity.containsDoctypeOrEntity`),
 *  3. preview parse (`GpxImportHandler.preview`; `GpxReader.scan`, geometry-free),
 *  4. import-time summary parse (only when `-Pfieldtick.gpxBenchmarkLegacy=true`: the pre-optimisation
 *     flow re-streamed and fully parsed the file a second time; now the preview summary is reused),
 *  5. stored-BLOB read (`readBytes`, the single file-sized allocation at import time).
 *
 * `-Pfieldtick.gpxBenchmarkLegacy=true` additionally makes the preview stage a full `GpxReader.read`
 * (building every point model), i.e. the pre-optimisation behaviour, so before/after can be
 * compared on identical files and hardware. Timings are printed; the sanity assertions keep the
 * benchmark honest (it must parse what it wrote).
 */
class GpxImportBenchmarkTest {

    private val legacy get() = System.getProperty("fieldtick.gpxBenchmarkLegacy") == "true"

    @Test
    fun benchmarkLargeGpxImportPath() {
        assumeTrue(
            "benchmark disabled; run with -Pfieldtick.gpxBenchmark=true (task :core:export:gpxBenchmark)",
            System.getProperty("fieldtick.gpxBenchmark") == "true",
        )
        val points = System.getProperty("fieldtick.gpxBenchmarkPoints")?.toIntOrNull() ?: DEFAULT_POINTS
        val dir = File(System.getProperty("java.io.tmpdir"), "fieldtick-gpx-benchmark-${System.nanoTime()}")
        dir.mkdirs()
        val file = File(dir, "benchmark.gpx")
        try {
            writeGpx(file, points)
            val sizeMiB = file.length() / (1024.0 * 1024.0)
            println("BENCHMARK: file=${file.length()} bytes (${String.format("%.1f", sizeMiB)} MiB), points=$points, legacy=$legacy")

            // Warm up JIT + page cache so measured runs are steady state.
            repeat(WARMUP_RUNS) { runPipeline(file, dir, points) }

            val runs = ArrayList<DoubleArray>(MEASURED_RUNS)
            repeat(MEASURED_RUNS) { runs += runPipeline(file, dir, points) }
            fun med(i: Int): Double = runs.map { it[i] }.sorted()[runs.size / 2]
            val totals = runs.map { it.sum() }.sorted()
            val totalMs = totals[runs.size / 2]
            println(
                ("BENCHMARK copy=%.0f ms  threatScan=%.0f ms  previewParse=%.0f ms  importParse=%.0f ms  " +
                    "blobRead=%.0f ms  total(median run)=%.0f ms  throughput=%.1f MiB/s  runs=%s").format(
                    med(0), med(1), med(2), med(3), med(4), totalMs, sizeMiB / (totalMs / 1000.0),
                    totals.joinToString { "%.0f".format(it) },
                ),
            )
            assertThat(med(2)).isGreaterThan(0.0)
        } finally {
            dir.deleteRecursively()
        }
    }

    /** One end-to-end pass; returns stage times in ms: copy, threat, preview, importParse, blob. */
    private fun runPipeline(file: File, dir: File, expectedPoints: Int): DoubleArray {
        val staged = File(dir, "staged.gpx")
        var t = System.nanoTime()
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            FileOutputStream(staged).use { out ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    digest.update(buf, 0, n)
                    out.write(buf, 0, n)
                }
            }
        }
        val copyMs = (System.nanoTime() - t) / 1e6

        t = System.nanoTime()
        FileInputStream(staged).buffered().use { input ->
            XmlSecurity.containsDoctypeOrEntity(input, GpxReader.DEFAULT_MAX_BYTES, "XML")
        }
        val threatMs = (System.nanoTime() - t) / 1e6

        t = System.nanoTime()
        val previewPoints = FileInputStream(staged).use { parseForPreview(it) }
        val previewMs = (System.nanoTime() - t) / 1e6
        assertThat(previewPoints).isEqualTo(expectedPoints)

        var importMs = 0.0
        if (legacy) {
            t = System.nanoTime()
            val again = FileInputStream(staged).use { GpxReader.read(it, GpxReader.DEFAULT_MAX_BYTES).layer.totalPointCount }
            importMs = (System.nanoTime() - t) / 1e6
            assertThat(again).isEqualTo(expectedPoints)
        }

        t = System.nanoTime()
        val blob = staged.readBytes()
        val blobMs = (System.nanoTime() - t) / 1e6
        assertThat(blob.size).isEqualTo(file.length().toInt())
        // Keep the digest alive so the JIT cannot elide the BLOB read entirely.
        assertThat(MessageDigest.getInstance("SHA-256").digest(blob).isNotEmpty()).isTrue()
        staged.delete()
        return doubleArrayOf(copyMs, threatMs, previewMs, importMs, blobMs)
    }

    private fun parseForPreview(input: java.io.InputStream): Int =
        if (legacy) GpxReader.read(input, GpxReader.DEFAULT_MAX_BYTES).layer.totalPointCount
        else GpxReader.scan(input, GpxReader.DEFAULT_MAX_BYTES).stats.pointCount

    /** Diagnostic breakdown of the parse stage: which filter/stream costs what. */
    @Test
    fun benchmarkParseStageBreakdown() {
        assumeTrue(
            "benchmark disabled; run with -Pfieldtick.gpxBenchmark=true (task :core:export:gpxBenchmark)",
            System.getProperty("fieldtick.gpxBenchmark") == "true",
        )
        assumeTrue(System.getProperty("fieldtick.gpxBenchmarkBreakdown") == "true")
        val points = System.getProperty("fieldtick.gpxBenchmarkPoints")?.toIntOrNull() ?: DEFAULT_POINTS
        val dir = File(System.getProperty("java.io.tmpdir"), "fieldtick-gpx-benchmark-${System.nanoTime()}")
        dir.mkdirs()
        val file = File(dir, "benchmark.gpx")
        try {
            writeGpx(file, points)
            val sizeMiB = file.length() / (1024.0 * 1024.0)
            repeat(WARMUP_RUNS) {
                drain(FileInputStream(file))
                drainCapped(FileInputStream(file))
                drainStripped(FileInputStream(file))
            }
            fun measure(block: () -> Unit): Double {
                val t = System.nanoTime()
                block()
                return (System.nanoTime() - t) / 1e6
            }
            val raw = measure { drain(FileInputStream(file)) }
            val capped = measure { drainCapped(FileInputStream(file)) }
            val stripped = measure { drainStripped(FileInputStream(file)) }
            var events = 0L
            val parserOnly = measure {
                FileInputStream(file).use { input ->
                    val secured = XmlSecurity.cappedInputStream(input, GpxReader.DEFAULT_MAX_BYTES, "XML")
                    val reader = org.xmlpull.v1.XmlPullParserFactory.newInstance()
                        .apply { isNamespaceAware = true }.newPullParser()
                    reader.setInput(XmlSecurity.commentStrippingInputStream(secured), null)
                    while (reader.eventType != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) { reader.next(); events++ }
                }
            }
            var parsed: GpxReader.Result? = null
            val full = measure {
                FileInputStream(file).use { parsed = GpxReader.read(it, GpxReader.DEFAULT_MAX_BYTES) }
            }
            println(
                ("BREAKDOWN size=%.1f MiB raw=%.0f ms capped=%.0f ms stripped=%.0f ms parserOnly=%.0f ms(events=%d) fullParse=%.0f ms").format(
                    sizeMiB, raw, capped, stripped, parserOnly, events, full,
                ),
            )
            assertThat(checkNotNull(parsed).layer.totalPointCount).isEqualTo(points)
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun drain(input: java.io.InputStream) {
        val buf = ByteArray(64 * 1024)
        input.use { while (it.read(buf) >= 0) {} }
    }

    private fun drainCapped(input: java.io.InputStream) {
        val buf = ByteArray(64 * 1024)
        XmlSecurity.cappedInputStream(input, GpxReader.DEFAULT_MAX_BYTES, "XML").use { capped ->
            while (capped.read(buf) >= 0) {}
        }
    }

    private fun drainStripped(input: java.io.InputStream) {
        val buf = ByteArray(64 * 1024)
        val capped = XmlSecurity.cappedInputStream(input, GpxReader.DEFAULT_MAX_BYTES, "XML")
        XmlSecurity.commentStrippingInputStream(capped).use { stripped ->
            while (stripped.read(buf) >= 0) {}
        }
    }

    /**
     * Writes an OSMAND-style GPX: metadata, then [points] track points carrying elevation,
     * timestamps and an OSMAND extension block — the shape real exports have, and the shape that
     * stresses every stage of the import path.
     */
    private fun writeGpx(file: File, points: Int) {
        FileOutputStream(file).buffered(1 shl 20).use { out ->
            out.write(
                ("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" +
                    "<gpx version=\"1.1\" creator=\"benchmark\" xmlns=\"http://www.topografix.com/GPX/1/1\" " +
                    "xmlns:osmand=\"https://osmand.net\" xmlns:rc=\"https://fieldtick.app/ns/rc\">\n" +
                    "<metadata><name>Benchmark survey</name><time>2026-06-21T17:31:14Z</time></metadata>\n" +
                    "<trk><name>Benchmark track</name><trkseg>\n").toByteArray(Charsets.US_ASCII),
            )
            // Varying coordinates/timestamps and a RadiaCode dose-rate extension, like a real survey.
            val sb = StringBuilder(256)
            for (i in 0 until points) {
                sb.setLength(0)
                sb.append("<trkpt lat=\"").append(50.0 + (i % 100_000) * 1e-6).append("\" lon=\"")
                    .append(14.0 + (i % 77_777) * 1e-6).append("\"><ele>").append(250.0 + (i % 50) * 0.5)
                    .append("</ele><time>2026-06-21T")
                    .append("%02d:%02d:%02d".format((i / 3600) % 24, (i / 60) % 60, i % 60)).append(".").append("%03d".format(i % 1000)).append("Z</time>")
                    .append("<extensions><osmand:color>#FF0000</osmand:color>")
                    .append("<rc:doseRate>").append(0.11 + (i % 13) * 0.01)
                    .append("</rc:doseRate><rc:cps>").append(5 + i % 9).append("</rc:cps></extensions></trkpt>\n")
                out.write(sb.toString().toByteArray(Charsets.US_ASCII))
                // A comment every 5,000 points: exports from some tools interleave notes.
                if (i % 5_000 == 0) out.write("<!-- ${"c".repeat(2_000)} -->\n".toByteArray(Charsets.US_ASCII))
            }
            out.write("</trkseg></trk>\n</gpx>\n".toByteArray(Charsets.US_ASCII))
        }
    }

    companion object {
        /** ~1M points ≈ 190 MiB: a representative export near the 200 MiB import cap. */
        private const val DEFAULT_POINTS = 1_000_000
        private const val WARMUP_RUNS = 1
        private const val MEASURED_RUNS = 5
    }
}

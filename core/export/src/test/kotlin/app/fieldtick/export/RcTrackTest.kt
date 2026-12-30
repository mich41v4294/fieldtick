package app.fieldtick.export

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.ZoneId

class RcTrackTest {

    private val t0 = 1_766_480_215_347L // 2025-12-23T08:56:55.347Z

    private fun pt(dtMs: Long, dose: Double, cps: Double, acc: Double? = 3.0, comment: String? = null) = ExportTrackPoint(
        wallMs = t0 + dtMs, lat = 50.3712345, lon = 12.9123456, accuracyM = acc,
        doseRateMicroSvH = dose, cps = cps, comment = comment,
    )

    @Test
    fun fileTime_isExact() {
        // Real export row: 133976494753470000 ↔ 2025-07-22 09:17:55(.347) UTC.
        val ms = Instant.parse("2025-07-22T09:17:55.347Z").toEpochMilli()
        assertThat(FileTime.fromEpochMs(ms)).isEqualTo(133_976_494_753_470_000L)
        assertThat(FileTime.toEpochMs(133_976_494_753_470_000L)).isEqualTo(ms)
        assertThat(FileTime.fromEpochMs(0)).isEqualTo(116_444_736_000_000_000L)
        assertThat(FileTime.toEpochMs(0)).isEqualTo(-11_644_473_600_000L)
        // Sub-millisecond ticks floor, also before 1970.
        assertThat(FileTime.toEpochMs(116_444_736_000_000_000L + 9_999)).isEqualTo(0)
        assertThat(FileTime.toEpochMs(116_444_736_000_000_000L - 1)).isEqualTo(-1)
        for (m in listOf(Long.MIN_VALUE / 20_000, -1L, 1L, 4_102_444_800_000L)) {
            assertThat(FileTime.toEpochMs(FileTime.fromEpochMs(m))).isEqualTo(m)
        }
    }

    @Test
    fun writer_exactLayout() {
        val track = ExportTrack(
            name = "2025-12-23 09-56-55",
            deviceSerial = "RC-110-000123",
            points = listOf(
                pt(0, 0.135, 11.2, acc = 21.0),
                pt(5_653, 0.14, 11.73, acc = 9.2, comment = "dump edge"),
                pt(10_999, 12.4, 967.0, acc = null),
            ),
        )
        val s = RcTrackWriter.toString(track)
        assertThat(s).isEqualTo(
            "Track: 2025-12-23 09-56-55\tRC-110-000123\t \tEC\n" +
                "Timestamp\tTime\tLatitude\tLongitude\tAccuracy\tDoseRate\tCountRate\tComment\n" +
                "134109538153470000\t2025-12-23 08:56:55\t50.3712345\t12.9123456\t21\t13.5\t11.2\t \n" +
                "134109538210000000\t2025-12-23 08:57:01\t50.3712345\t12.9123456\t9.2\t14\t11.73\tdump edge\n" +
                "134109538263460000\t2025-12-23 08:57:06\t50.3712345\t12.9123456\t0\t1240\t967\t \n",
        )
        assertThat(s).doesNotContain("\r")
    }

    @Test
    fun writer_timeColumnTruncatesNotRounds() {
        val s = RcTrackWriter.toString(ExportTrack("n", "RC-110-1", points = listOf(pt(652, 0.1, 1.0)))) // .999 s
        assertThat(s).contains("\t2025-12-23 08:56:55\t")
    }

    @Test
    fun writer_sanitisesCells_andUsesUnknownDevicePlaceholder() {
        val track = ExportTrack(
            name = "a\tb\nc",
            deviceSerial = null,
            comment = "multi\nline",
            points = listOf(pt(0, 0.1, 1.0, comment = "x\ty")),
        )
        val lines = RcTrackWriter.toString(track).split('\n')
        assertThat(lines[0]).isEqualTo("Track: a b c\tUnknown Device\tmulti line\tEC")
        assertThat(lines[2].split('\t')).hasSize(8)
        assertThat(lines[2]).endsWith("\tx y")
    }

    @Test
    fun writer_skipsNonFiniteCoordinates_andZeroesNonFiniteValues() {
        val track = ExportTrack(
            "n", "RC-110-1",
            points = listOf(
                pt(0, 0.1, 1.0).copy(lat = Double.NaN),
                pt(1000, Double.NaN, Double.POSITIVE_INFINITY),
            ),
        )
        val rows = RcTrackWriter.toString(track).trimEnd('\n').split('\n').drop(2)
        assertThat(rows).hasSize(1)
        assertThat(rows[0].split('\t').subList(5, 7)).containsExactly("0", "0").inOrder()
    }

    @Test
    fun writer_czechLocale_stillDots() = TestSupport.withCzechDefaults {
        val s = RcTrackWriter.toString(ExportTrack("n", "RC-110-1", points = listOf(pt(0, 0.0123, 1.5, acc = 2.5))))
        val row = s.split('\n')[2].split('\t')
        assertThat(row[2]).isEqualTo("50.3712345")
        assertThat(row[4]).isEqualTo("2.5")
        assertThat(row[5]).isEqualTo("1.23")
        assertThat(row[6]).isEqualTo("1.5")
        assertThat(s).doesNotContain(",")
    }

    @Test
    fun writer_outputStream_isUtf8WithoutBom() {
        val bos = ByteArrayOutputStream()
        RcTrackWriter.write(ExportTrack("Jáchymov – šachta", "RC-110-1", points = listOf(pt(0, 0.1, 1.0))), bos)
        val bytes = bos.toByteArray()
        assertThat(bytes[0]).isEqualTo('T'.code.toByte())
        assertThat(bytes.toString(Charsets.UTF_8)).startsWith("Track: Jáchymov – šachta\t")
    }

    @Test
    fun defaultTrackName_isLocalTime() {
        assertThat(RcTrackWriter.defaultTrackName(t0, ZoneId.of("Europe/Prague"))).isEqualTo("2025-12-23 09-56-55")
        val summer = Instant.parse("2025-07-22T09:28:33Z").toEpochMilli()
        assertThat(RcTrackWriter.defaultTrackName(summer, ZoneId.of("Europe/Prague"))).isEqualTo("2025-07-22 11-28-33")
    }

    @Test
    fun reader_syntheticAndroidFixture_roundTripsByteForByte() {
        val text = TestSupport.fixture("synthetic_android.rctrk")
        val r = RcTrackReader.read(text)
        assertThat(r.format).isEqualTo(RcTrackReader.Format.ANDROID_TSV)
        assertThat(r.skippedRows).isEqualTo(0)
        assertThat(r.flags).isEqualTo("EC")
        assertThat(r.track.name).isEqualTo("2025-12-23 10-56-55")
        assertThat(r.track.deviceSerial).isEqualTo("RC-110-000123")
        assertThat(r.track.deviceModel).isEqualTo("RadiaCode-110")
        assertThat(r.track.points).hasSize(6)
        val p0 = r.track.points[0]
        assertThat(p0.wallMs).isEqualTo(t0)
        assertThat(p0.doseRateMicroSvH).isWithin(1e-12).of(0.135)
        assertThat(p0.cps).isEqualTo(11.2)
        assertThat(p0.accuracyM).isEqualTo(21.0)
        assertThat(p0.comment).isNull()
        assertThat(r.track.points[3].comment).isEqualTo("dump edge")
        assertThat(RcTrackWriter.toString(r.track)).isEqualTo(text)
    }

    @Test
    fun reader_mapsColumnsByHeaderName() {
        val r = RcTrackReader.read(TestSupport.fixture("synthetic_android_extra_columns.rctrk"))
        assertThat(r.columns).contains("Temperature")
        assertThat(r.track.comment).isEqualTo("note here")
        val p = r.track.points
        assertThat(p).hasSize(2)
        assertThat(p[0].altitudeM).isEqualTo(702.5)
        assertThat(p[0].accuracyM).isEqualTo(21.0)
        assertThat(p[0].doseRateMicroSvH).isWithin(1e-12).of(0.135)
        assertThat(p[0].cps).isEqualTo(11.2)
        assertThat(p[0].temperatureC).isEqualTo(4.5)
        assertThat(p[1].comment).isEqualTo("pinged")
    }

    @Test
    fun reader_shuffledColumns_bomCrlf_decimalComma_badRows() {
        val text = "\uFEFFTrack: x\tUnknown Device\t \tEC\r\n" +
            "Comment\tDoseRate\tLongitude\tLatitude\tTime\tCountRate\r\n" +
            "hi\t12,5\t14.5\t50.1\t2025-12-23 08:56:55\t9\r\n" +
            "\r\n" +
            "\tgarbage\t14.5\t50.1\t2025-12-23 08:56:56\t9\r\n" +
            " \t13\t200\t50.1\t2025-12-23 08:56:57\t9\r\n" + // lon out of range
            " \t14\t14.6\t50.2\t2025-12-23 08:56:58\t10\r\n"
        val r = RcTrackReader.read(text)
        assertThat(r.track.deviceSerial).isNull()
        assertThat(r.skippedRows).isEqualTo(2)
        assertThat(r.track.points).hasSize(2)
        val p = r.track.points[0]
        assertThat(p.wallMs).isEqualTo(Instant.parse("2025-12-23T08:56:55Z").toEpochMilli()) // Time fallback
        assertThat(p.doseRateMicroSvH).isWithin(1e-12).of(0.125)
        assertThat(p.lat).isEqualTo(50.1)
        assertThat(p.lon).isEqualTo(14.5)
        assertThat(p.comment).isEqualTo("hi")
        assertThat(p.accuracyM).isNull()
    }

    @Test
    fun reader_nullIslandRowsAreSkipped() {
        val text = "Track: x\tUnknown Device\t \tEC\r\n" +
            "Comment\tDoseRate\tLongitude\tLatitude\tTime\tCountRate\r\n" +
            " \t12\t0\t0\t2025-12-23 08:56:55\t9\r\n" +
            " \t13\t14.5\t0\t2025-12-23 08:56:56\t9\r\n" +
            " \t14\t14.6\t50.2\t2025-12-23 08:56:58\t10\r\n"
        val r = RcTrackReader.read(text)
        assertThat(r.skippedRows).isEqualTo(1)
        assertThat(r.track.points.map { it.lat }).containsExactly(0.0, 50.2).inOrder()
    }

    @Test
    fun reader_iosJson_nullIslandPointsAreSkipped() {
        val json = """{"markers":[
            {"lat":0,"lon":0,"date":1766480215,"doseRate":0.1},
            {"lat":50.1,"lon":14.5,"date":1766480216,"doseRate":0.1}]}"""
        val r = RcTrackReader.read(json)
        assertThat(r.format).isEqualTo(RcTrackReader.Format.IOS_JSON)
        assertThat(r.skippedRows).isEqualTo(1)
        assertThat(r.track.points.map { it.lat }).containsExactly(50.1)
    }

    @Test
    fun reader_iosJson_svFalseIsMicroRoentgen_markersSorted() {
        val r = RcTrackReader.read(TestSupport.fixture("synthetic_ios_sv_false.rctrk"))
        assertThat(r.format).isEqualTo(RcTrackReader.Format.IOS_JSON)
        assertThat(r.track.name).isEqualTo("Track 23 Dec 2025 09:56:55")
        assertThat(r.track.deviceSerial).isEqualTo("RC-110-000123")
        assertThat(r.track.deviceModel).isEqualTo("RadiaCode-110")
        val p = r.track.points
        assertThat(p.map { it.wallMs }).isInStrictOrder()
        assertThat(p[0].wallMs).isEqualTo(1_766_480_215_000L)
        assertThat(p[0].doseRateMicroSvH).isWithin(1e-12).of(0.073)
        assertThat(p[2].doseRateMicroSvH).isWithin(1e-12).of(5.126)
        assertThat(p[2].cps).isEqualTo(498.2)
        assertThat(p[0].accuracyM).isEqualTo(4.0)
    }

    @Test
    fun reader_iosJson_withoutSvKeyIsMicroSievert_andAccMayBeMissing() {
        val r = RcTrackReader.read(TestSupport.fixture("synthetic_ios_no_sv.rctrk"))
        assertThat(r.track.deviceSerial).isEqualTo("RC-101-000999")
        assertThat(r.track.name).isEqualTo("2025-10-01 06-47-14") // no title → start time (UTC)
        assertThat(r.track.points[0].doseRateMicroSvH).isEqualTo(0.21)
        assertThat(r.track.points[0].accuracyM).isNull()
    }

    @Test
    fun reader_iosJson_svTrue_andModelOnlyDevice() {
        val json = """{"sv":true,"devices":["RadiaCode-102"],"markers":[{"lat":1,"lon":2,"date":10,"doseRate":0.5,"countRate":3}]}"""
        val r = RcTrackReader.read(json)
        assertThat(r.track.deviceSerial).isNull()
        assertThat(r.track.deviceModel).isEqualTo("RadiaCode-102")
        assertThat(r.track.points.single().doseRateMicroSvH).isEqualTo(0.5)
    }

    @Test
    fun reader_iosJson_thenAndroidExport_isValidTsv() {
        val r = RcTrackReader.read(TestSupport.fixture("synthetic_ios_sv_false.rctrk"))
        val tsv = RcTrackWriter.toString(r.track)
        val back = RcTrackReader.read(tsv).track
        assertThat(back.points.map { it.doseRateMicroSvH }).containsExactlyElementsIn(r.track.points.map { it.doseRateMicroSvH }).inOrder()
        assertThat(tsv.split('\n')[2]).startsWith(FileTime.fromEpochMs(1_766_480_215_000L).toString() + "\t2025-12-23 08:56:55\t50.371228\t12.912342\t4\t7.3\t8.1\t ")
    }

    @Test
    fun reader_rejectsGarbage() {
        assertThrows(ExportFormatException::class.java) { RcTrackReader.read("hello") }
        assertThrows(ExportFormatException::class.java) { RcTrackReader.read("{\"markers\": [") }
        assertThrows(ExportFormatException::class.java) { RcTrackReader.read("{\"x\": 1}") }
        assertThrows(ExportFormatException::class.java) { RcTrackReader.read("Track: a\tb\t \tEC\nTimestamp\tFoo\n") }
        // The streaming reader rejects the same garbage with the same errors.
        assertThrows(ExportFormatException::class.java) { RcTrackReader.read("hello".reader()) }
        assertThrows(ExportFormatException::class.java) { RcTrackReader.read("Track: a\tb\t \tEC\nTimestamp\tFoo\n".reader()) }
    }

    @Test
    fun reader_streamedTsvIsEquivalentToStringApi() {
        val text = "\uFEFFTrack: streamed\tRC-110-000123\t \tEC\n" +
            "Timestamp\tTime\tLatitude\tLongitude\tAccuracy\tDoseRate\tCountRate\tComment\n" +
            "134109538153470000\t2025-12-23 08:56:55\t50.1\t12.9\t3\t13.5\t11.2\t \n" +
            "\n" +
            "not-a-number\tbad-time\t50.2\t12.9\t3\t1\t1\t \n"
        val streamed = RcTrackReader.read(text.reader())
        val fromString = RcTrackReader.read(text)
        assertThat(streamed.track.name).isEqualTo(fromString.track.name)
        assertThat(streamed.track.points).hasSize(1)
        assertThat(streamed.skippedRows).isEqualTo(1)
        assertThat(streamed.format).isEqualTo(RcTrackReader.Format.ANDROID_TSV)
    }

    /**
     * Constrained-heap regression (run by the `gpxMemoryTest` task): a ~30 MiB export must stream
     * line by line. Materialising it as one UTF-16 String plus a split-line list needed roughly
     * three times the file size in heap on top of the retained track model — what large `.rctrk`
     * imports used to exhaust (a ~38 MiB file alone asked for a 76 MB char[] allocation).
     */
    @Test
    fun largeTsvTrackStreamsInConstrainedHeap() {
        val result = RcTrackReader.read(largeTsv(400_000))
        assertThat(result.track.points).hasSize(400_000)
        assertThat(result.skippedRows).isEqualTo(0)
        assertThat(result.track.points.last().lat).isWithin(1e-9).of(50.0)
    }

    /** Streams `rows` identical TSV data rows without ever building the file in memory. */
    private fun largeTsv(rows: Int): java.io.Reader {
        val header = ("Track: Big survey\tRC-110-000123\t \tEC\n" +
            "Timestamp\tTime\tLatitude\tLongitude\tAccuracy\tDoseRate\tCountRate\tComment\n").toByteArray(Charsets.US_ASCII)
        val row = "${FileTime.fromEpochMs(t0)}\t2026-06-21 17:31:14\t50\t14.5\t3\t13.5\t11.2\t \n".toByteArray(Charsets.US_ASCII)
        val repeated = object : java.io.InputStream() {
            private var remaining = rows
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
        return java.io.InputStreamReader(
            java.io.SequenceInputStream(java.util.Collections.enumeration(listOf(header.inputStream(), repeated))),
            Charsets.UTF_8,
        )
    }

    @Test
    fun roundTrip_preservesValuesAtFilePrecision() {
        val pts = (0 until 200).map { i ->
            ExportTrackPoint(
                wallMs = t0 + i * 1_037L,
                lat = 48.0 + i * 1.234567e-5,
                lon = 17.0 - i * 2.345678e-5,
                accuracyM = 1.0 + i % 17 * 0.37,
                doseRateMicroSvH = 0.08 + i * 0.0131,
                cps = 6.0 + i * 1.07,
                comment = if (i % 50 == 0) "c$i" else null,
            )
        }
        val track = ExportTrack("rt", "RC-110-000123", "RC-110", pts)
        val once = RcTrackWriter.toString(track)
        val back = RcTrackReader.read(once).track
        assertThat(RcTrackWriter.toString(back)).isEqualTo(once) // idempotent
        back.points.zip(pts).forEach { (b, o) ->
            assertThat(b.wallMs).isEqualTo(o.wallMs)
            assertThat(b.lat).isWithin(5e-8).of(o.lat)
            assertThat(b.lon).isWithin(5e-8).of(o.lon)
            assertThat(b.doseRateMicroSvH).isWithin(5e-5).of(o.doseRateMicroSvH)
            assertThat(b.cps).isWithin(5e-3).of(o.cps)
            assertThat(b.comment).isEqualTo(o.comment)
        }
    }
}

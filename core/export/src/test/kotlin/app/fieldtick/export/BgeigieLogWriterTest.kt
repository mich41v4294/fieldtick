package app.fieldtick.export

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.StringReader
import java.time.Instant

class BgeigieLogWriterTest {
    private val t0 = Instant.parse("2026-07-16T10:00:00Z").toEpochMilli()

    private fun pt(sec: Int, lat: Double, lon: Double, dose: Double, alt: Double? = 250.0, acc: Double? = 10.0) =
        ExportTrackPoint(wallMs = t0 + sec * 1000L, lat = lat, lon = lon, accuracyM = acc, altitudeM = alt, doseRateMicroSvH = dose, cps = dose * 3)

    private fun write(points: List<ExportTrackPoint>, serial: String? = "RC-110-000123"): Pair<List<String>, BgeigieLogWriter.Result> {
        val out = ByteArrayOutputStream()
        val r = BgeigieLogWriter.write(ExportTrack("t", serial, "RC-110", points), out)
        return out.toString(Charsets.UTF_8).trimEnd().split("\n") to r
    }

    @Test
    fun golden_rowsAreResampledTo5s_withChecksumsAndNmeaCoordinates() {
        // Two samples per 5 s bucket (0,2 / 5,7 / 10), a no-fix sample, a 0/0 sample, southern/western hemisphere.
        val pts = listOf(
            pt(0, -33.8688, -151.2093, 0.1), pt(2, -33.8688, -151.2093, 0.1),
            pt(5, -33.8688, -151.2093, 0.2), pt(7, 0.0, 0.0, 9.9),
            pt(10, -33.8688, -151.2093, 0.3, alt = null, acc = null),
            pt(12, Double.NaN, 1.0, 5.0),
        )
        val (lines, r) = write(pts)
        assertThat(r.rows).isEqualTo(3)
        assertThat(r.skippedNoFix).isEqualTo(2)
        val id = BgeigieLogWriter.deviceIdFor("RC-110-000123")
        assertThat(id).matches("9\\d{5}")
        assertThat(lines.take(3)).containsExactly("# NEW LOG", "# format=1.2.9nano", "# deadtime=off").inOrder()
        assertThat(lines.filter { it.startsWith("#") }.any { it.contains("334") }).isTrue()
        val rows = lines.filter { it.startsWith("$") }
        assertThat(rows).hasSize(3)
        // 33.8688 deg = 33 deg 52.1280 min; 151.2093 = 151 deg 12.5580 min.
        // Row 1: mean 0.1 -> 33 CPM (33.4), 5 s: 0.1*334/60*5 = 2.78 -> 3.
        assertThat(rows[0]).isEqualTo(BgeigieLogReader.withChecksum("BNRDD,$id,2026-07-16T10:00:02Z,33,3,3,A,3352.1280,S,15112.5580,W,250.0,A,0,2.00"))
        // Row 2 at 5 s: trailing window {0, 2, 5}.
        val mean2 = (0.1 + 0.1 + 0.2) / 3 * 334.0
        assertThat(rows[1].split(',')[3]).isEqualTo(Math.round(mean2).toString())
        assertThat(rows[1].split(',')[5]).isEqualTo("9") // 3 + round(0.2 * 334 / 12 = 5.57) = 3 + 6
    }

    @Test
    fun everyRow_hasValidChecksum_andRoundTripsThroughReader() {
        val pts = (0..120 step 5).map { pt(it, 48.1486, 17.1077, 0.12 + it * 0.001) } +
            listOf(pt(125, 0.0, 0.0, 1.0))
        val (lines, r) = write(pts)
        val text = lines.joinToString("\n")
        val res = BgeigieLogReader.read(StringReader(text))
        assertThat(res.badChecksumRows).isEqualTo(0)
        assertThat(res.malformedRows).isEqualTo(0)
        assertThat(res.points).hasSize(r.rows)
        assertThat(res.points).hasSize(25)
        assertThat(res.formatVersion).isEqualTo("1.2.9nano")
        assertThat(res.deviceId).isEqualTo(r.deviceId)
        assertThat(res.device).isEqualTo(BgeigieLogReader.Device.NANO)
        val p = res.points[10]
        assertThat(p.lat!!).isWithin(2e-6).of(48.1486)
        assertThat(p.lon!!).isWithin(2e-6).of(17.1077)
        assertThat(p.altitudeM).isEqualTo(250.0)
        assertThat(p.wallMs).isEqualTo(t0 + 50_000L)
        // CPM is the mean of the preceding 60 s (here 0..50 s of the ramp 0.12 + 0.001 * s) over 334, whole counts.
        assertThat(p.doseRateMicroSvH).isWithin(0.003).of(0.12 + 0.025)
    }

    @Test
    fun nmea_formatsAndCarriesRoundedMinutes() {
        assertThat(BgeigieLogWriter.nmea(46.3160, 2)).isEqualTo("4618.9600")
        assertThat(BgeigieLogWriter.nmea(6.97471833, 3)).isEqualTo("00658.4831")
        // 10.99999999 deg rounds to 60.0000 minutes: carry into the degrees.
        assertThat(BgeigieLogWriter.nmea(10.999999999, 2)).isEqualTo("1100.0000")
    }

    @Test
    fun noUsableFix_writesOnlyHeader_andDeviceIdFallbacks() {
        val (lines, r) = write(listOf(pt(0, 0.0, 0.0, 1.0)), serial = null)
        assertThat(r.rows).isEqualTo(0)
        assertThat(lines.none { it.startsWith("$") }).isTrue()
        assertThat(r.deviceId).isEqualTo("900000")
        assertThat(BgeigieLogWriter.deviceIdFor("RC-110-000123")).isEqualTo(BgeigieLogWriter.deviceIdFor(" RC-110-000123 "))
        assertThat(lines.joinToString()).doesNotContain("RC-110-000123")
    }

    @Test
    fun fileName_isDeviceIdPlusUtcMonthDay() {
        assertThat(BgeigieLogWriter.fileName("912345", t0)).isEqualTo("9123450716.LOG")
    }
}

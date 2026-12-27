package app.fieldtick.export

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.StringReader
import java.time.Instant

class BgeigieLogTest {
    private fun read(s: String) = BgeigieLogReader.read(StringReader(s))

    @Test
    fun checksum_matchesRealPublicSafecastLines() {
        // Lines quoted from the public Safecast/bGeigieNanoKit issue #16 (real device output).
        val lines = listOf(
            "BNRDD,2046,2013-07-05T13:46:26Z,41,4,301,A,3539.3570,N,13941.7177,E,59.70,A,14548996,0*74",
            "BNRDD,2046,2013-07-05T21:01:18Z,35,2,16375,A,3539.3450,N,13941.7213,E,61.00,A,6815751,0*47",
            "BNRDD,2046,2013-07-05T21:01:23Z,34,1,16376,A,3539.3461,N,13941.7210,E,61.30,A,7405575,0*44",
        )
        for (l in lines) {
            val (body, sum) = l.split('*')
            assertThat(BgeigieLogReader.checksum(body)).isEqualTo(sum.toInt(16))
        }
        val r = read(lines.joinToString("\n") { "\$" + it })
        assertThat(r.points).hasSize(3)
        assertThat(r.badChecksumRows).isEqualTo(0)
        assertThat(r.deviceId).isEqualTo("2046")
        // 41 CPM / 334 = 0.1228 µSv/h
        assertThat(r.points[0].doseRateMicroSvH).isWithin(1e-9).of(41.0 / 334.0)
        assertThat(r.points[0].cps).isWithin(1e-9).of(41.0 / 60.0)
        // 3539.3570 N = 35 + 39.3570/60 ; 13941.7177 E = 139 + 41.7177/60
        assertThat(r.points[0].lat).isWithin(1e-9).of(35.0 + 39.3570 / 60.0)
        assertThat(r.points[0].lon).isWithin(1e-9).of(139.0 + 41.7177 / 60.0)
        assertThat(r.points[0].wallMs).isEqualTo(Instant.parse("2013-07-05T13:46:26Z").toEpochMilli())
        assertThat(r.points[0].altitudeM).isEqualTo(59.7)
    }

    @Test
    fun syntheticFixture_countsEachRowKind() {
        val r = read(TestSupport.fixture("synthetic_bgeigie_nano.LOG"))
        assertThat(r.device).isEqualTo(BgeigieLogReader.Device.NANO)
        assertThat(r.formatVersion).isEqualTo("1.2.6nano")
        assertThat(r.voidCounterRows).isEqualTo(1) // first row: counter flag V
        assertThat(r.badChecksumRows).isEqualTo(1)
        assertThat(r.malformedRows).isEqualTo(1) // "garbage line"
        assertThat(r.points).hasSize(4)
        assertThat(r.noFixRows).isEqualTo(1) // GPS flag V keeps the reading without position
        val noFix = r.points.single { it.lat == null }
        assertThat(noFix.lon).isNull()
        assertThat(noFix.altitudeM).isNull()
        assertThat(noFix.doseRateMicroSvH).isWithin(1e-9).of(1.0) // 334 CPM
        assertThat(r.points.last().doseRateMicroSvH).isWithin(1e-9).of(2.0)
        assertThat(r.skippedRows).isEqualTo(3)
    }

    @Test
    fun hemispheres_andMiniFactor() {
        val l = BgeigieLogReader.withChecksum("BMRDD,12,2020-01-01T00:00:00Z,350,10,350,A,3351.0000,S,15112.0000,W,10.0,A,7,1.0")
        val p = read(l).points.single()
        assertThat(p.lat).isWithin(1e-9).of(-(33.0 + 51.0 / 60.0))
        assertThat(p.lon).isWithin(1e-9).of(-(151.0 + 12.0 / 60.0))
        assertThat(p.doseRateMicroSvH).isWithin(1e-9).of(1.0) // 350 CPM per µSv/h
    }

    @Test
    fun invalidCoordinates_areTreatedAsNoFix() {
        val rows = listOf(
            // minutes >= 60
            "BNRDD,1,2020-01-01T00:00:00Z,30,1,30,A,5075.0000,N,01400.0000,E,1.0,A,5,1.0",
            // lat out of range
            "BNRDD,1,2020-01-01T00:00:05Z,30,1,30,A,9500.0000,N,01400.0000,E,1.0,A,5,1.0",
            // null island with GPS flag A
            "BNRDD,1,2020-01-01T00:00:10Z,30,1,30,A,0000.0000,N,00000.0000,E,1.0,A,5,1.0",
            // bad hemisphere letter
            "BNRDD,1,2020-01-01T00:00:15Z,30,1,30,A,5000.0000,X,01400.0000,E,1.0,A,5,1.0",
        ).joinToString("\n") { BgeigieLogReader.withChecksum(it) }
        val r = read(rows)
        assertThat(r.points).hasSize(4)
        assertThat(r.points.all { it.lat == null && it.lon == null }).isTrue()
        assertThat(r.noFixRows).isEqualTo(4)
    }

    @Test
    fun malformedRows_areSkippedAndCounted() {
        val good = BgeigieLogReader.withChecksum("BNRDD,1,2020-01-01T00:00:00Z,30,1,30,A,5000.0000,N,01400.0000,E,1.0,A,5,1.0")
        val rows = listOf(
            good,
            "\$BNRDD,1,2020-01-01T00:00:05Z,30,1,30,A,5000.0000,N,01400.0000,E,1.0,A,5,1.0", // no checksum
            BgeigieLogReader.withChecksum("BNRDD,1,not-a-time,30,1,30,A,5000.0000,N,01400.0000,E,1.0,A,5,1.0"),
            BgeigieLogReader.withChecksum("BNRDD,1,2020-01-01T00:00:10Z,abc,1,30,A,5000.0000,N,01400.0000,E,1.0,A,5,1.0"),
            BgeigieLogReader.withChecksum("BNRDD,1,2020-01-01T00:00:10Z,-5,1,30,A,5000.0000,N,01400.0000,E,1.0,A,5,1.0"),
            BgeigieLogReader.withChecksum("BNRDD,1,2020-01-01T00:00:10Z,30,1,30,Q,5000.0000,N,01400.0000,E,1.0,A,5,1.0"),
            BgeigieLogReader.withChecksum("BNRDD,1,2020-01-01T00:00:10Z,30,1"), // too few fields
            "\$BNRDD,1,2020-01-01T00:00:10Z,30*ZZ", // non-hex checksum
        ).joinToString("\r\n")
        val r = read(rows)
        assertThat(r.points).hasSize(1)
        assertThat(r.malformedRows).isEqualTo(7)
        assertThat(r.badChecksumRows).isEqualTo(0)
    }

    @Test
    fun noRecords_throws() {
        assertThrows(IllegalArgumentException::class.java) { read("# NEW LOG\n# format=1.2.6nano\n") }
        assertThrows(IllegalArgumentException::class.java) { read("hello world\n") }
    }

    @Test
    fun isRecordLine_acceptsOnlySupportedFamilies() {
        assertThat(BgeigieLogReader.isRecordLine("\$BNRDD,1,2")).isTrue()
        assertThat(BgeigieLogReader.isRecordLine("\$BNXRDD,1,2")).isTrue()
        assertThat(BgeigieLogReader.isRecordLine("\$GPGGA,1,2")).isFalse()
        assertThat(BgeigieLogReader.isRecordLine("BNRDD,1,2")).isFalse()
    }
}

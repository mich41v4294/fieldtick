package app.fieldtick.export

import com.google.common.truth.Truth.assertThat
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.UUID

/**
 * Validation against real RadiaCode exports, which are **not** committed (they are other people's
 * GPS tracks). Run with `-Pfieldtick.realExports=<dir>`; skipped otherwise.
 */
class RealExportsTest {

    private fun dir(): File {
        val d = TestSupport.sysProp("fieldtick.realExports")
        assumeTrue("set -Pfieldtick.realExports to run", d != null && File(d).isDirectory)
        return File(d!!)
    }

    @Test
    fun tracks_importAndAndroidTsvRoundTripsByteForByte() {
        val files = dir().listFiles { f -> f.name.endsWith(".rctrk") }!!.sortedBy { it.name }
        assumeTrue(files.isNotEmpty())
        for (f in files) {
            val text = f.readText(Charsets.UTF_8)
            val r = RcTrackReader.read(text)
            println("${f.name}: ${r.format} points=${r.track.points.size} skipped=${r.skippedRows} serial=${r.track.deviceSerial} model=${r.track.deviceModel} name='${r.track.name}'")
            assertThat(r.track.points).isNotEmpty()
            assertThat(r.skippedRows).isEqualTo(0)
            val out = RcTrackWriter.toString(r.track)
            if (r.format == RcTrackReader.Format.ANDROID_TSV) {
                assertThat(out).isEqualTo(text)
            } else {
                assertThat(r.track.points.map { it.wallMs }).isInOrder()
                val again = RcTrackReader.read(out).track
                assertThat(again.points.size).isEqualTo(r.track.points.size)
                assertThat(RcTrackWriter.toString(again)).isEqualTo(out)
            }
            TestSupport.writeSample("real_" + f.nameWithoutExtension + ".gpx", GpxWriter.toString(r.track, emptyList()))
            TestSupport.writeSample("real_" + f.nameWithoutExtension + ".kml", KmlWriter.toString(r.track, emptyList()))
            TestSupport.writeSample("real_" + f.nameWithoutExtension + ".rctrk", out)
        }
    }

    @Test
    fun spectra_importReExportReimport() {
        val files = dir().listFiles { f -> f.name.endsWith(".xml") }!!.sortedBy { it.name }
            .filter { it.readText().contains("<ResultDataFile") }
        assumeTrue(files.isNotEmpty())
        for (f in files) {
            val s = f.inputStream().use { SpectrumXmlReader.read(it) }
            println("${f.name}: model=${s.model} serial=${s.serial} ch=${s.counts.size} total=${s.totalCounts} real=${s.realTimeS} live=${s.liveTimeS} cal=[${s.a0}, ${s.a1}, ${s.a2}] bg=${s.background?.totalCounts}")
            assertThat(s.counts.size).isEqualTo(1024)
            assertThat(s.totalCounts).isGreaterThan(0)
            val xml = SpectrumXmlWriter.toString(s)
            val back = SpectrumXmlReader.read(xml)
            assertThat(back).isEqualTo(s)
            TestSupport.writeSample("real_" + f.nameWithoutExtension + ".reexport.xml", xml)
            TestSupport.writeSample(
                "real_" + f.nameWithoutExtension + ".n42",
                N42Writer.toString(s.copy(firmware = "4.15"), "FieldTick test", UUID.nameUUIDFromBytes(f.name.toByteArray())),
            )
        }
    }
}

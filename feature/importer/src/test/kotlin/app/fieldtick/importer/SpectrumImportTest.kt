package app.fieldtick.importer

import app.fieldtick.export.ExportSpectrum
import app.fieldtick.export.N42Writer
import app.fieldtick.export.SpectrumXmlWriter
import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

/** Focused tests of the shared spectrum parser used by the Import Hub and the Saved-spectra import. */
class SpectrumImportTest {
    private val fg = ExportSpectrum(
        counts = longArrayOf(10, 20, 30), a0 = 0.0, a1 = 2.5, a2 = 0.0,
        realTimeS = 60.0, liveTimeS = 59.0, startWallMs = 1_000L, endWallMs = 61_000L,
        serial = "RC-110-000123", model = "RadiaCode-110", name = "Sample",
    )

    @Test
    fun radiaCodeXmlParses() {
        val parsed = SpectrumImport.parse(SpectrumXmlWriter.toString(fg).byteInputStream())
        assertThat(parsed.formatLabel).isEqualTo("RadiaCode / BecqMoni XML")
        assertThat(parsed.items).hasSize(1)
        assertThat(parsed.items.single().isBackground).isFalse()
        val sp = parsed.items.single().spectrum
        assertThat(sp.counts.toList()).containsExactly(10L, 20L, 30L).inOrder()
        assertThat(sp.serial).isEqualTo("RC-110-000123")
        assertThat(sp.name).isEqualTo("Sample")
        assertThat(sp.background).isNull()
    }

    @Test
    fun radiaCodeXmlKeepsNestedBackground() {
        val bg = fg.copy(name = "Background", counts = longArrayOf(1, 2))
        val parsed = SpectrumImport.parse(SpectrumXmlWriter.toString(fg.copy(background = bg)).byteInputStream())
        val sp = parsed.items.single().spectrum
        assertThat(sp.background).isNotNull()
        assertThat(sp.background!!.counts.toList()).containsExactly(1L, 2L).inOrder()
    }

    @Test
    fun n42ParsesForegroundAndBackgroundMeasurements() {
        val bg = fg.copy(name = "Background", counts = longArrayOf(1, 2))
        val parsed = SpectrumImport.parse(N42Writer.toString(fg.copy(background = bg)).byteInputStream())
        assertThat(parsed.formatLabel).isEqualTo("ANSI N42.42 XML")
        assertThat(parsed.items).hasSize(2)
        assertThat(parsed.items.map { it.isBackground }).containsExactly(false, true).inOrder()
        assertThat(parsed.items.first().spectrum.counts.toList()).containsExactly(10L, 20L, 30L).inOrder()
        assertThat(parsed.items.last().spectrum.counts.toList()).containsExactly(1L, 2L).inOrder()
    }

    @Test
    fun doctypeIsRejectedBeforeParsing() {
        val e = assertThrows(ImportException::class.java) {
            SpectrumImport.parse("<!DOCTYPE ResultDataFile [<!ENTITY x 'x'>]><ResultDataFile/>".byteInputStream())
        }
        assertThat(e.code).isEqualTo(ImportErrorCode.XML_ENTITY_FORBIDDEN)
    }

    @Test
    fun foreignXmlRootIsUnsupportedNotCorrupt() {
        val e = assertThrows(ImportException::class.java) {
            SpectrumImport.parse("<html><body>not a spectrum</body></html>".byteInputStream())
        }
        assertThat(e.code).isEqualTo(ImportErrorCode.UNSUPPORTED_FORMAT)
    }

    @Test
    fun oversizeFileIsRejected() {
        val big = ByteArray(ImportSizeCaps.XML_SPECTRUM_BYTES.toInt() + 1) { 'x'.code.toByte() }
        val e = assertThrows(ImportException::class.java) { SpectrumImport.parse(big.inputStream()) }
        assertThat(e.code).isEqualTo(ImportErrorCode.TOO_LARGE)
    }

    @Test
    fun corruptXmlIsReportedAsCorrupt() {
        val e = assertThrows(ImportException::class.java) {
            SpectrumImport.parse("<ResultDataFile><ResultData>".byteInputStream())
        }
        assertThat(e.code).isEqualTo(ImportErrorCode.CORRUPT_FILE)
    }

    @Test
    fun snapshotMappingNamesAndKeysSensibly() {
        val driver = SpectrumImport.inferDriver("RadiaCode / BecqMoni XML", fg)
        assertThat(driver).isEqualTo("radiacode")
        val snap = SpectrumImport.toSnapshot(fg, isBackground = false, sourceName = "file.xml", driverId = driver)
        assertThat(snap.name).isEqualTo("Sample")
        assertThat(snap.note).isEqualTo("Imported from file.xml")
        assertThat(snap.deviceKey).isEqualTo("RC-110-000123")
        assertThat(snap.totalCounts).isEqualTo(60L)
        // A nameless background gets a meaningful default name instead of the file name.
        val bgSnap = SpectrumImport.toSnapshot(fg.copy(name = ""), isBackground = true, sourceName = "file.xml", driverId = driver)
        assertThat(bgSnap.name).isEqualTo("Imported background")
        // An unidentifiable N42 file keeps its own format identity rather than posing as RadiaCode.
        val n42 = SpectrumImport.inferDriver("ANSI N42.42 XML", fg.copy(model = null, serial = null, name = "", note = ""))
        assertThat(n42).isEqualTo("ansi-n42")
        assertThat(SpectrumImport.storageKey("scinticore", "SC-9")).isEqualTo("scinticore:SC-9")
        assertThat(SpectrumImport.storageKey("scinticore", "")).isEqualTo("scinticore")
    }
}
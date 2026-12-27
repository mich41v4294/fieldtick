package app.fieldtick.export

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.StringWriter

class N42WriterIdentityTest {
    private fun xml(model: String?, serial: String? = null, manufacturer: String? = null, kind: String? = null): String {
        val s = ExportSpectrum(LongArray(8) { 1 }, 0.0, 3.0, 0.0, 10.0, startWallMs = 0, endWallMs = 10_000, serial = serial, model = model, manufacturer = manufacturer, detectorKind = kind)
        return StringWriter().also { N42Writer.write(s, it) }.toString()
    }

    @Test fun radiaCodeKeepsItsMakerAndCrystal() {
        val x = xml("RadiaCode-110", "RC-110-000042")
        assertThat(x).contains("<RadInstrumentManufacturerName>Scan-Electronics<")
        assertThat(x).contains("<RadDetectorKindCode>CsI<")
    }

    @Test fun otherBrandsAreNeverLabelledAsScanElectronicsOrCsI() {
        val x = xml("Atom Fast", "AF-1")
        assertThat(x).doesNotContain("Scan-Electronics")
        assertThat(x).doesNotContain("CsI")
        assertThat(x).contains("<RadInstrumentModelName>Atom Fast<")
        assertThat(x).contains("<RadDetectorKindCode>Other<")
    }

    @Test fun unknownDetectorGetsNeutralRequiredValuesAndDriverMetadataWins() {
        val u = xml(null)
        assertThat(u).contains("<RadInstrumentManufacturerName>Unknown<")
        assertThat(u).contains("<RadInstrumentModelName>Unknown<")
        val d = xml("Foo", manufacturer = "Acme", kind = "NaI")
        assertThat(d).contains("<RadInstrumentManufacturerName>Acme<")
        assertThat(d).contains("<RadDetectorKindCode>NaI<")
    }
}

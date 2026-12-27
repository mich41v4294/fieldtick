package app.fieldtick.export

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** A spectrum with the "energy = channel" marker (stored [0, 1]) must not be presented as an energy scale. */
class UncalibratedExportTest {
    private val uncal = Spectra.fg(name = "Audio input").copy(a0 = 0.0, a1 = 1.0, a2 = 0.0, a3 = 0.0)

    @Test fun markerIsRecognisedOnlyExactly() {
        assertThat(uncal.isUncalibrated).isTrue()
        assertThat(uncal.copy(a1 = 1.2).isUncalibrated).isFalse()
        assertThat(uncal.copy(a0 = 0.5).isUncalibrated).isFalse()
        assertThat(uncal.copy(a2 = 1e-6).isUncalibrated).isFalse()
        assertThat(Spectra.fg().isUncalibrated).isFalse()
    }

    @Test fun n42AndRadiaCodeXmlSayTheAxisIsChannels() {
        val n42 = N42Writer.toString(uncal)
        assertThat(n42).contains("Uncalibrated spectrum: the energy axis is the channel number, not keV")
        assertThat(n42).contains("<CoefficientValues>0 1 0</CoefficientValues>") // N42 requires a calibration reference
        assertThat(N42Writer.toString(Spectra.fg())).doesNotContain("Uncalibrated")
        val xml = SpectrumXmlWriter.toString(uncal)
        assertThat(xml).contains("Uncalibrated spectrum: the energy axis is the channel number, not keV")
        assertThat(SpectrumXmlWriter.toString(Spectra.fg())).doesNotContain("Uncalibrated")
    }
}

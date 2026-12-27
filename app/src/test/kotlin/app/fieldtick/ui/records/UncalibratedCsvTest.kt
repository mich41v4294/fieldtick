package app.fieldtick.ui.records

import app.fieldtick.export.ExportSpectrum
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.StringWriter

/** The CSV of an uncalibrated spectrum (stored [0, 1]) has no keV column and no calibration claim. */
class UncalibratedCsvTest {
    private fun spectrum(a0: Double, a1: Double) = ExportSpectrum(
        counts = longArrayOf(5, 7, 9), a0 = a0, a1 = a1, a2 = 0.0, realTimeS = 60.0, liveTimeS = 59.0, startWallMs = 0, endWallMs = 60_000, name = "Audio",
    )

    private fun csv(s: ExportSpectrum) = StringWriter().also { RecordsExports.writeSpectrumCsv(s, it) }.toString()

    @Test fun noEnergyColumnForAnUncalibratedSpectrum() {
        val text = csv(spectrum(0.0, 1.0))
        assertThat(text).doesNotContain("energy_center_kev")
        assertThat(text).contains("calibration=none")
        assertThat(text).doesNotContain("calibration_convention")
        assertThat(text).contains("# uncalibrated:")
        val rows = text.lines().filter { it.isNotBlank() && !it.startsWith("#") }
        assertThat(rows).containsExactly("channel,counts", "0,5", "1,7", "2,9").inOrder()
    }

    @Test fun calibratedSpectraKeepTheirEnergyColumn() {
        val text = csv(spectrum(0.0, 3.0))
        assertThat(text).contains("channel,energy_center_kev,counts")
        assertThat(text).contains("calibration=0;3;0")
    }
}

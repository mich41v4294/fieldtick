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
        assertThat(text).doesNotContain("total_energy_kev")
        val rows = text.lines().filter { it.isNotBlank() && !it.startsWith("#") }
        assertThat(rows).containsExactly("channel,counts", "0,5", "1,7", "2,9").inOrder()
    }

    @Test fun calibratedSpectraKeepTheirEnergyColumn() {
        val text = csv(spectrum(0.0, 3.0))
        assertThat(text).contains("channel,energy_center_kev,counts")
        assertThat(text).contains("calibration=0;3;0")
    }

    @Test fun calibratedSpectraCarryTheirTotalEnergy() {
        // Channel centres E(i + ½) = 1.5, 4.5, 7.5 keV: 5·1.5 + 7·4.5 + 9·7.5 = 106.5 keV over 59 s live time.
        val text = csv(spectrum(0.0, 3.0))
        assertThat(text).contains("# total_energy_kev=106.5,energy_rate_kev_s=1.805\r\n")
        val noLive = StringWriter().also { RecordsExports.writeSpectrumCsv(spectrum(0.0, 3.0).copy(liveTimeS = null), it) }.toString()
        assertThat(noLive).contains("# total_energy_kev=106.5,energy_rate_kev_s=1.775\r\n")
    }
}

package app.fieldtick.signal.spectrum

import app.fieldtick.signal.calibration.CalibrationFitter
import app.fieldtick.signal.calibration.CalibrationPoint
import app.fieldtick.signal.calibration.FitDegree
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/** Cubic calibrations and the stored (N42 lower-edge) ↔ internal (channel-centre) conversion. */
class EnergyCalibrationTest {
    private val stored = listOf(-6.0, 2.95, 2.0e-5)
    private val cubicStored = listOf(3.0, 1.4, 2.0e-5, 1.0e-8)

    @Test fun `fromStored puts each channel's counts at its centre, half a channel above the stored polynomial`() {
        val cal = EnergyCalibration.fromStored(stored)
        for (i in listOf(0, 1, 100, 511, 1023)) {
            val edge = stored[0] + stored[1] * (i + 0.5) + stored[2] * (i + 0.5) * (i + 0.5)
            assertWithMessage("channel $i").that(cal.energyKeV(i)).isWithin(1e-9).of(edge)
        }
        // ≈ a1/2 = 1.5 keV above reading the stored coefficients at the channel index.
        assertThat(cal.energyKeV(0) - stored[0]).isWithin(1e-9).of(stored[1] / 2 + stored[2] / 4)
    }

    @Test fun `toStored inverts fromStored exactly, for quadratics and cubics`() {
        for (c in listOf(stored, cubicStored, listOf(0.0, 2.5, 0.0))) {
            val back = EnergyCalibration.fromStored(c).toStored()
            assertThat(back.size).isEqualTo(if (c.size == 4) 4 else 3)
            for (i in c.indices) assertWithMessage("$c term $i").that(back[i]).isWithin(1e-12 * maxOf(1.0, kotlin.math.abs(c[i]))).of(c[i])
        }
    }

    @Test fun `a cubic is evaluated with its a3 term and inverted on the increasing branch`() {
        val cal = EnergyCalibration(3.0, 1.4, 2.0e-5, 1.0e-8)
        assertThat(cal.degree).isEqualTo(3)
        assertThat(cal.energyKeV(1000.0)).isWithin(1e-9).of(3.0 + 1400.0 + 20.0 + 10.0)
        assertThat(cal.keVPerChannel(1000.0)).isWithin(1e-12).of(1.4 + 2 * 2.0e-5 * 1000 + 3 * 1.0e-8 * 1e6)
        for (ch in listOf(0.0, 12.3, 500.0, 1023.0)) {
            assertWithMessage("ch $ch").that(cal.channel(cal.energyKeV(ch))!!).isWithin(1e-6).of(ch)
        }
        // A quadratic keeps the closed-form inverse.
        val q = EnergyCalibration(-6.0, 2.95, 2.0e-5)
        assertThat(q.channel(q.energyKeV(700.0))!!).isWithin(1e-9).of(700.0)
    }

    @Test fun `the monotonic check covers a cubic whose slope dips inside the channel range`() {
        // Slope 1 − 0.004·x + 3e-6·x²: positive at 0 and at 1023, negative around x ≈ 667.
        val dip = EnergyCalibration(0.0, 1.0, -0.002, 1.0e-6)
        assertThat(dip.keVPerChannel(0.0)).isGreaterThan(0.0)
        assertThat(dip.keVPerChannel(1023.0)).isGreaterThan(0.0)
        assertThat(dip.isIncreasing(1024)).isFalse()
        assertThat(CalibrationFitter.isIncreasing(dip, 1024)).isFalse()
        assertThat(EnergyCalibration(3.0, 1.4, 2.0e-5, 1.0e-8).isIncreasing(1024)).isTrue()
        assertThat(EnergyCalibration(-6.0, 2.95, 2.0e-5).isIncreasing(1024)).isTrue()
        // Below the dip the same cubic is fine.
        assertThat(dip.isIncreasing(200)).isTrue()
    }

    @Test fun `a spectrum with a cubic calibration finds its windows on the cubic axis`() {
        val cal = EnergyCalibration.fromStored(cubicStored)
        val data = SpectrumData.fromCounts(LongArray(1024) { 10 }, 60.0, cal)
        val range = data.channelRange(600.0, 700.0)!!
        assertThat(cal.energyKeV(range.first)).isAtLeast(600.0)
        assertThat(cal.energyKeV(range.last)).isAtMost(700.0)
        assertThat(cal.energyKeV(range.first - 1)).isLessThan(600.0)
    }

    @Test fun `the fit's stored coefficients and sigmas follow the convention change`() {
        val truth = EnergyCalibration(-4.0, 2.9, 3.0e-5)
        val points = listOf(59.5409, 238.632, 583.187, 661.657, 1460.822, 2614.511).map { e ->
            CalibrationPoint(truth.channel(e)!!, 0.2, e)
        }
        val fit = CalibrationFitter.fit(points, FitDegree.QUADRATIC, 1024)!!
        val storedFit = fit.storedCoefficients
        val back = EnergyCalibration.fromStored(storedFit)
        for (ch in listOf(10.0, 300.0, 900.0)) assertThat(back.energyKeV(ch)).isWithin(1e-6).of(fit.calibration.energyKeV(ch))
        // σ(a1), σ(a2) are unchanged by a shift of the axis only through the correlation terms; σ(a2) exactly.
        assertThat(fit.storedCoefficientSigma[2]).isWithin(1e-15).of(fit.coefficientSigma[2])
        assertThat(fit.storedCoefficientSigma.all { it.isFinite() && it >= 0 }).isTrue()
        // A linear fit stays two coefficients.
        val lin = CalibrationFitter.fit(points, FitDegree.LINEAR, 1024)!!
        assertThat(lin.storedCoefficients).hasSize(2)
        assertThat(lin.storedCoefficients[0]).isWithin(1e-9).of(lin.calibration.a0 - lin.calibration.a1 / 2)
    }
}

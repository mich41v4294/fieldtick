package app.fieldtick.signal.calibration

import app.fieldtick.signal.spectrum.EnergyCalibration
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.math.abs

/**
 * Energy calibration physics: a detector's curvature is not something two peaks can measure. These use synthetic
 * detectors with a clearly quadratic (and a cubic) axis, like a scintillator with a real non-linearity.
 */
class CalibrationKeptTermsTest {
    /** Channel-centre coefficients of a detector with strong curvature (like the simulator's). */
    private val quad = EnergyCalibration(5.58, 2.3397, 3.7e-4)
    private val channels = 1024

    private fun points(cal: EnergyCalibration, energies: List<Double>, sigmaCh: Double = 0.2) =
        energies.map { e -> CalibrationPoint(cal.channel(e)!!, sigmaCh, e) }

    @Test fun `two peaks on a quadratic detector keep its curvature and do not invent an offset`() {
        val pts = points(quad, listOf(609.3, 1460.8))
        val free = CalibrationFitter.fit(pts, FitDegree.LINEAR, channels)!! // old behaviour: the curve is dropped
        assertThat(free.calibration.a0).isLessThan(-20.0)

        val fit = CalibrationFitter.fit(pts, FitDegree.LINEAR, channels, base = quad)!!
        assertThat(fit.kept).isEqualTo(FitKept.CURVATURE)
        assertThat(fit.calibration.a2).isEqualTo(quad.a2)
        assertThat(fit.calibration.a0).isWithin(0.05).of(quad.a0)
        assertThat(fit.calibration.a1).isWithin(1e-4).of(quad.a1)
        for (ch in listOf(0.0, 100.0, 300.0, 700.0, 1000.0)) {
            assertThat(abs(fit.calibration.energyKeV(ch) - quad.energyKeV(ch))).isLessThan(0.3)
        }
        // Stored (lower-edge) coefficients carry the kept a2 too, so a detector write keeps three terms.
        assertThat(fit.storedCoefficients).hasSize(3)
        assertThat(fit.storedCoefficients[2]).isWithin(1e-12).of(quad.a2)
    }

    @Test fun `a gain drift on a quadratic detector is followed by two peaks within a few keV at the low end`() {
        // The detector warmed up: all energies of the old curve are 2 % higher at the same channel... i.e. gain 1.02.
        val drifted = EnergyCalibration(quad.a0, quad.a1 * 1.02, quad.a2 * 1.02)
        val pts = points(drifted, listOf(609.3, 1460.8))
        val fit = CalibrationFitter.fit(pts, FitDegree.LINEAR, channels, base = quad)!!
        for (ch in listOf(0.0, 50.0, 200.0, 500.0, 900.0)) {
            assertThat(abs(fit.calibration.energyKeV(ch) - drifted.energyKeV(ch))).isLessThan(6.0)
        }
        val naive = CalibrationFitter.fit(pts, FitDegree.LINEAR, channels)!!
        assertThat(abs(naive.calibration.energyKeV(0.0) - drifted.energyKeV(0.0))).isGreaterThan(20.0)
    }

    @Test fun `one peak corrects only the gain, keeps the offset and scales the curve`() {
        val gain = 1.03
        val drifted = EnergyCalibration(quad.a0, quad.a1 * gain, quad.a2 * gain)
        val peak = points(drifted, listOf(1460.8)).single()
        val fit = CalibrationFitter.fitGainOnly(peak, quad, channels)!!
        assertThat(fit.kept).isEqualTo(FitKept.GAIN_ONLY)
        assertThat(fit.calibration.a0).isEqualTo(quad.a0)
        assertThat(fit.calibration.a1 / quad.a1).isWithin(1e-9).of(gain)
        assertThat(fit.calibration.a2 / quad.a2).isWithin(1e-9).of(gain)
        for (ch in listOf(0.0, 100.0, 400.0, 570.0, 900.0)) {
            assertThat(abs(fit.calibration.energyKeV(ch) - drifted.energyKeV(ch))).isLessThan(1e-6)
        }
        // A single peak cannot be checked: the wizard says so, and the uncertainty grows away from the peak.
        assertThat(fit.warnings).containsAtLeast(FitWarning.FEW_POINTS, FitWarning.NARROW_RANGE)
        assertThat(fit.energySigmaKeV(peak.channel)).isGreaterThan(0.0)
        assertThat(fit.energySigmaKeV(100.0)).isLessThan(fit.energySigmaKeV(peak.channel))
        assertThat(fit.storedCoefficients).hasSize(3)
    }

    @Test fun `one peak on a linear detector scales a1 about a0`() {
        val lin = EnergyCalibration(-6.0, 2.95, 0.0)
        val peak = CalibrationPoint(lin.channel(661.7)!! / 1.02, 0.2, 661.7) // peak shows up at a lower channel: gain up
        val fit = CalibrationFitter.fitGainOnly(peak, lin, channels)!!
        assertThat(fit.degree).isEqualTo(FitDegree.LINEAR)
        assertThat(fit.calibration.a0).isEqualTo(-6.0)
        assertThat(fit.calibration.energyKeV(peak.channel)).isWithin(1e-9).of(661.7)
        assertThat(fit.coefficients).hasSize(2)
    }

    @Test fun `a cubic detector keeps both a2 and a3 in a linear fit`() {
        val cubic = EnergyCalibration(2.0, 2.1, 4.0e-4, -2.0e-8)
        val fit = CalibrationFitter.fit(points(cubic, listOf(661.7, 1460.8)), FitDegree.LINEAR, channels, base = cubic)!!
        assertThat(fit.calibration.a2).isEqualTo(cubic.a2)
        assertThat(fit.calibration.a3).isEqualTo(cubic.a3)
        assertThat(fit.calibration.a1).isWithin(1e-4).of(cubic.a1)
        assertThat(fit.coefficients).hasSize(4)
        assertThat(fit.storedCoefficients).hasSize(4)
    }

    @Test fun `a linear base behaves exactly as before`() {
        val lin = EnergyCalibration(-6.0, 2.95, 0.0)
        val pts = points(lin, listOf(238.6, 661.7, 1460.8))
        val with = CalibrationFitter.fit(pts, FitDegree.LINEAR, channels, base = lin)!!
        val without = CalibrationFitter.fit(pts, FitDegree.LINEAR, channels)!!
        assertThat(with.calibration).isEqualTo(without.calibration)
        assertThat(with.kept).isEqualTo(FitKept.NOTHING)
    }

    @Test fun `quadratic refit needs three widely spread peaks and then recovers the curvature`() {
        val spread = points(quad, listOf(186.0, 609.3, 1460.8))
        val fit = CalibrationFitter.fit(spread, FitDegree.QUADRATIC, channels, base = EnergyCalibration(0.0, 2.5, 0.0))!!
        assertThat(fit.calibration.a2).isWithin(1e-8).of(quad.a2)
        assertThat(fit.calibration.a1).isWithin(1e-4).of(quad.a1)
        assertThat(fit.kept).isEqualTo(FitKept.NOTHING)
        // Exactly determined: flagged as unverifiable.
        assertThat(fit.warnings).contains(FitWarning.FEW_POINTS)
    }

    @Test fun `session offers the quadratic only for three or more peaks spanning a factor four`() {
        fun session(vararg energies: Double): CalibrationSession {
            val s = CalibrationSession(channels, quad)
            // Peaks are injected through captures of a source whose lines match the energies.
            val counts = CalSynth.expected(energies.associateWith { 5000.0 }, 5.0, quad)
            for (src in ReferenceSource.entries) s.addCapture(src, counts, 1000.0)
            return s
        }
        val s = session(186.0, 609.3, 1460.8)
        val pts = s.points.map { it.energyKeV }
        assertThat(pts).isNotEmpty()
        assertThat(s.quadraticPossible()).isEqualTo(pts.size >= 3 && pts.max() / pts.min() >= 4.0)
        assertThat(CalibrationSession.MIN_QUADRATIC_POINTS).isEqualTo(3)
        assertThat(CalibrationSession(channels, quad, maxDegree = 1).quadraticPossible()).isFalse()
    }

    /** Field report: Bi-214 609 + K-40 1461 on a detector reporting 5.58 / 2.340 / 3.7e-4 gave a0 = −52 and counts at −24 keV. */
    @Test fun `field report two-peak case no longer puts channel 0 at minus fifty keV`() {
        val device = EnergyCalibration.fromStored(5.58, 2.340, 3.7e-4)
        val pts = points(device, listOf(609.3, 1460.8), sigmaCh = 0.5)

        val old = CalibrationFitter.fit(pts, FitDegree.LINEAR, channels)!! // what the wizard used to do
        assertThat(old.storedCoefficients[0]).isLessThan(-40.0)
        assertThat(old.warnings).contains(FitWarning.IMPLAUSIBLE_OFFSET)

        val fit = CalibrationFitter.fit(pts, FitDegree.LINEAR, channels, base = device)!!
        assertThat(fit.storedCoefficients[0]).isWithin(0.2).of(5.58)
        assertThat(fit.storedCoefficients[1]).isWithin(2e-3).of(2.340)
        assertThat(fit.storedCoefficients[2]).isWithin(1e-9).of(3.7e-4)
        assertThat(fit.warnings).doesNotContain(FitWarning.IMPLAUSIBLE_OFFSET)
        // Exactly determined: never reported as a good, checked fit.
        assertThat(fit.ndf).isEqualTo(0)
        assertThat(fit.good).isFalse()
        // Pb-214 242 keV lands where it belongs (the old fit read it 34 keV low).
        val ch = device.channel(241.99)!!
        assertThat(abs(fit.calibration.energyKeV(ch) - 241.99)).isLessThan(1.0)
        assertThat(abs(old.calibration.energyKeV(ch) - 241.99)).isGreaterThan(15.0)
        // The default for this peak set is the refine mode: no quadratic suggestion.
        val s = CalibrationSession(channels, device)
        assertThat(s.suggestedDegree()).isEqualTo(FitDegree.LINEAR)
    }
}

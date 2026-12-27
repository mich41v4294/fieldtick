package app.fieldtick.signal.calibration

import app.fieldtick.signal.spectrum.PeakFit
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.random.Random

class PeakFitTest {
    private val sigmaCh = 9.0
    private val centre = 300.3

    private fun spectrum(area: Double, bg: Double, rnd: Random): DoubleArray {
        val exp = DoubleArray(600) { ch ->
            val z = (ch - centre) / sigmaCh
            bg * (1 + 0.0005 * (ch - 300)) + area * kotlin.math.exp(-0.5 * z * z) / (sigmaCh * 2.5066282746)
        }
        return CalSynth.sample(exp, rnd)
    }

    @Test fun `recovers centroid width and area of a clear peak within the stated uncertainty`() {
        val rnd = Random(1)
        val pulls = ArrayList<Double>()
        var areaPulls = 0.0
        repeat(300) {
            val fit = PeakFit.fit(spectrum(6000.0, 20.0, rnd), 296.0, 30, fwhmSeed = 21.0)!!
            pulls += (fit.centroid - centre) / fit.centroidSigma
            areaPulls += (fit.area - 6000.0) / fit.areaSigma
            assertThat(abs(fit.centroid - centre)).isLessThan(6 * fit.centroidSigma)
            assertThat(fit.sigma).isWithin(1.0).of(sigmaCh)
            assertThat(fit.ndf).isEqualTo(61 - 5)
        }
        // The quoted uncertainty is honest: pulls have mean ~0 and spread ~1.
        val mean = pulls.average()
        val sd = sqrt(pulls.sumOf { (it - mean) * (it - mean) } / pulls.size)
        assertThat(abs(mean)).isLessThan(0.25)
        assertThat(sd).isWithin(0.2).of(1.0)
        assertThat(abs(areaPulls / 300)).isLessThan(0.25)
    }

    @Test fun `centroid uncertainty scales with statistics`() {
        val rnd = Random(2)
        val strong = PeakFit.fit(spectrum(20000.0, 20.0, rnd), 300.0, 30)!!
        val weak = PeakFit.fit(spectrum(800.0, 20.0, rnd), 300.0, 30)!!
        assertThat(strong.centroidSigma).isLessThan(weak.centroidSigma)
        assertThat(strong.centroidSigma).isLessThan(0.2)
        assertThat(weak.significance).isGreaterThan(4.0)
    }

    @Test fun `flat noise has no peak`() {
        val rnd = Random(3)
        var found = 0
        repeat(100) {
            val flat = CalSynth.sample(DoubleArray(600) { 30.0 }, rnd)
            val f = PeakFit.fit(flat, 300.0, 30, fwhmSeed = 21.0)
            if (f != null && f.significance > 4.0) found++
        }
        assertThat(found).isAtMost(3)
    }

    @Test fun `handles a peak on a sloped background and near the edge of the spectrum`() {
        val rnd = Random(4)
        val e = DoubleArray(200) { ch -> 200.0 - ch + 4000.0 * kotlin.math.exp(-0.5 * ((ch - 20.0) / 3.0) * ((ch - 20.0) / 3.0)) / (3 * 2.5066) }
        val fit = PeakFit.fit(CalSynth.sample(e, rnd), 21.0, 12, fwhmSeed = 7.0)!!
        assertThat(fit.centroid).isWithin(0.3).of(20.0)
        assertThat(fit.windowFirst).isEqualTo(9)
    }
}

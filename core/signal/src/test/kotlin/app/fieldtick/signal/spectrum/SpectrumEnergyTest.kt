package app.fieldtick.signal.spectrum

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.random.Random

/** Total deposited energy Σ counts × E(channel centre) and its rate ([SpectrumEnergy]). */
class SpectrumEnergyTest {

    /** Reference: stored (N42 lower-edge) coefficients evaluated at the channel centre `i + ½`, written out by hand. */
    private fun referenceKeV(counts: LongArray, stored: List<Double>): Double {
        var sum = 0.0
        for (i in counts.indices) {
            val x = i + 0.5
            var e = 0.0
            for (k in stored.indices.reversed()) e = e * x + stored[k]
            if (e >= 0) sum += counts[i] * e
        }
        return sum
    }

    private fun data(counts: LongArray, stored: List<Double>, liveTimeS: Double = 100.0) =
        SpectrumData.fromCounts(counts, liveTimeS, EnergyCalibration.fromStored(stored))

    @Test fun linearCalibrationUsesTheChannelCentre() {
        // Stored E(x) = 3x: centres 1.5, 4.5, 7.5 keV.
        val e = SpectrumEnergy.of(data(longArrayOf(5, 7, 9), listOf(0.0, 3.0)))!!
        assertThat(e.totalKeV).isWithin(1e-9).of(5 * 1.5 + 7 * 4.5 + 9 * 7.5)
        assertThat(e.rateKeVPerS).isWithin(1e-12).of(106.5 / 100.0)
        assertThat(e.skippedChannels).isEqualTo(0)
    }

    @Test fun quadraticAndCubicCalibrationsMatchTheStoredPolynomialAtChannelCentres() {
        val rnd = Random(7)
        val counts = LongArray(1024) { rnd.nextLong(0, 500) }
        val quadratic = listOf(-6.0, 2.95, 2.0e-5)
        val cubic = listOf(-4.0, 2.4, 3.0e-4, -1.5e-7)
        for (stored in listOf(quadratic, cubic)) {
            val viaData = SpectrumEnergy.of(data(counts, stored))!!.totalKeV
            val viaStored = SpectrumEnergy.ofStored(DoubleArray(counts.size) { counts[it].toDouble() }, stored, 100.0, null).totalKeV
            val ref = referenceKeV(counts, stored)
            // Same sum whether it starts from the internal (centre) calibration or from the stored coefficients: no double ½ shift.
            assertThat(viaData).isWithin(ref * 1e-12).of(ref)
            assertThat(viaStored).isWithin(ref * 1e-12).of(ref)
        }
        // The cubic term matters: dropping it changes the sum.
        assertThat(referenceKeV(counts, cubic)).isNotWithin(1.0).of(referenceKeV(counts, cubic.take(3)))
    }

    @Test fun channelsBelowZeroKeVAreLeftOut() {
        // Stored E(x) = −10 + 3x: centres −8.5, −5.5, −2.5, 0.5, 3.5 keV.
        val e = SpectrumEnergy.of(data(longArrayOf(100, 100, 0, 2, 4), listOf(-10.0, 3.0)))!!
        assertThat(e.totalKeV).isWithin(1e-9).of(2 * 0.5 + 4 * 3.5)
        // Two channels with counts were skipped; the empty negative one is not counted.
        assertThat(e.skippedChannels).isEqualTo(2)
    }

    @Test fun zeroAndEmptySpectraGiveZero() {
        val zero = SpectrumEnergy.of(data(LongArray(1024), listOf(0.0, 3.0)))!!
        assertThat(zero.totalKeV).isEqualTo(0.0)
        assertThat(zero.rateKeVPerS).isEqualTo(0.0)
        val empty = SpectrumEnergy.of(DoubleArray(0), EnergyCalibration.TYPICAL, 10.0, 10.0)
        assertThat(empty.totalKeV).isEqualTo(0.0)
        assertThat(empty.rateKeVPerS).isEqualTo(0.0)
    }

    @Test fun rateUsesLiveTimeThenRealTime() {
        assertThat(SpectrumEnergy.rate(600.0, liveTimeS = 50.0, realTimeS = 60.0)).isEqualTo(12.0)
        assertThat(SpectrumEnergy.rate(600.0, liveTimeS = null, realTimeS = 60.0)).isEqualTo(10.0)
        assertThat(SpectrumEnergy.rate(600.0, liveTimeS = 0.0, realTimeS = 60.0)).isEqualTo(10.0)
        assertThat(SpectrumEnergy.rate(600.0, liveTimeS = null, realTimeS = null)).isNull()
        assertThat(SpectrumEnergy.rate(600.0, liveTimeS = 0.0, realTimeS = 0.0)).isNull()
        val e = SpectrumEnergy.of(data(longArrayOf(1, 1), listOf(0.0, 2.0), liveTimeS = 4.0), realTimeS = 8.0)!!
        assertThat(e.rateKeVPerS).isWithin(1e-12).of((1.0 + 3.0) / 4.0)
    }

    @Test fun anUncalibratedSpectrumHasNoEnergy() {
        assertThat(SpectrumEnergy.of(data(longArrayOf(5, 7, 9), listOf(0.0, 1.0)))).isNull()
    }
}

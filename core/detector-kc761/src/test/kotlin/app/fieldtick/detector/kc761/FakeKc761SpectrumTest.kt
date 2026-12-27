package app.fieldtick.detector.kc761

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The simulator's spectrum is physics, not an arbitrary bump: lines sit at their true energies on the device's own cubic. */
class FakeKc761SpectrumTest {
    private val zero = Kc761Protocol.Cubic(0.0, 0.0, 0.0, 0.0)
    private val cubic = FakeKc761.DEFAULT_CALIBRATION.copy(gammaMiddle = Kc761Protocol.Cubic(a = 2e-9, b = 1e-6, c = 1.4, d = 5.0))

    /** Channel with the highest count in the energy window [fromKeV], [toKeV] (by the channels' lower edges). */
    private fun peakChannel(cal: Kc761Protocol.Calibration, counts: LongArray, fromKeV: Double, toKeV: Double): Int =
        counts.indices.filter { cal.energyKeV(0, it.toDouble()) in fromKeV..toKeV }.maxBy { counts[it] }

    @Test fun caesiumPeakIsAt662KeVUnderTheCubicAndLowerEdgeBinning() {
        val counts = FakeKc761.physicalSpectrum(cubic, 2048, Kc761SimSource.CS137)
        val ch = peakChannel(cubic, counts, 600.0, 720.0)
        // Lower-edge convention: the line lies inside [E(ch), E(ch + 1)] (within the statistical top of the bump, a couple of channels).
        assertThat(cubic.energyKeV(0, ch.toDouble() + 1.0)).isAtLeast(661.7 - 4.0)
        assertThat(cubic.energyKeV(0, ch.toDouble())).isAtMost(661.7 + 4.0)
        // The photopeak stands clear of the Compton shoulder below it.
        assertThat(counts[ch]).isGreaterThan(3 * counts[(ch - 60).coerceAtLeast(0)])
    }

    @Test fun potassiumLineAndNaturalBackground() {
        for (source in listOf(Kc761SimSource.K40, Kc761SimSource.BACKGROUND)) {
            val counts = FakeKc761.physicalSpectrum(FakeKc761.DEFAULT_CALIBRATION, 2048, source)
            val cal = FakeKc761.DEFAULT_CALIBRATION
            val ch = peakChannel(cal, counts, 1400.0, 1520.0)
            assertThat(cal.energyKeV(0, ch + 1.0)).isAtLeast(1460.8 - 4.0)
            assertThat(cal.energyKeV(0, ch.toDouble())).isAtMost(1460.8 + 4.0)
            assertThat(counts[ch]).isGreaterThan(counts[ch - 60])
        }
        // Background: a falling continuum plus the other natural lines, never an empty or flat spectrum.
        val bg = FakeKc761.physicalSpectrum(FakeKc761.DEFAULT_CALIBRATION, 2048, Kc761SimSource.BACKGROUND)
        assertThat(bg.sum()).isGreaterThan(10_000L)
        assertThat(bg[100]).isGreaterThan(bg[1500])
        assertThat(bg.all { it >= 0 }).isTrue()
    }

    @Test fun nonsensicalCalibrationGivesEmptyChannelsNotGarbage() {
        val flat = FakeKc761.DEFAULT_CALIBRATION.copy(gammaMiddle = zero)
        assertThat(FakeKc761.physicalSpectrum(flat, 1024, Kc761SimSource.BACKGROUND).sum()).isEqualTo(0L)
    }

    @Test fun theFakeUsesItAsItsSpectrum() {
        val fake = FakeKc761(kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Job()), calibration = cubic, source = Kc761SimSource.CS137)
        assertThat(fake.spectrum.toList()).isEqualTo(FakeKc761.physicalSpectrum(cubic, 2048, Kc761SimSource.CS137).toList())
        fake.stop()
    }
}

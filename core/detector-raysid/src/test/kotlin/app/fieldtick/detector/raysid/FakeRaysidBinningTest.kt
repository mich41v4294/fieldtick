package app.fieldtick.detector.raysid

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class FakeRaysidBinningTest {
    @Test fun theCs137PeakSitsAtItsEnergyInTheLowerEdgeConvention() {
        val fake = FakeRaysid(kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Job()))
        val s = fake.spectrum
        // Search above 400 keV so the falling continuum of the low channels cannot outweigh the peak.
        val lo = RaysidCalibration.channelOf(400.0, RaysidProtocol.EnergyRange.LOW).toInt(); val hi = (s.size - 1)
        val ch = (lo..hi).maxByOrNull { s[it] }!!
        // The counts of channel ch belong at its centre ch + 0.5; the peak must read 661.7 keV there.
        val e = RaysidCalibration.energyKeV(ch + 0.5, RaysidProtocol.EnergyRange.LOW)
        assertThat(Math.abs(e - 661.7)).isLessThan(RaysidCalibration.energyKeV(ch + 1.0, RaysidProtocol.EnergyRange.LOW) - RaysidCalibration.energyKeV(ch.toDouble(), RaysidProtocol.EnergyRange.LOW))
    }
}

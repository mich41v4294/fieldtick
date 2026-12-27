package app.fieldtick.signal.spectrum

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Stored coefficients [0, 1] mean "energy = channel number" (audio-input driver): nothing may read them as keV. */
class UncalibratedSpectrumTest {
    private val marker = EnergyCalibration.fromStored(listOf(0.0, 1.0))

    @Test fun onlyTheExactMarkerIsUncalibrated() {
        assertThat(marker.isChannelScale).isTrue()
        assertThat(EnergyCalibration.fromStored(listOf(0.0, 1.0, 0.0)).isChannelScale).isTrue()
        assertThat(EnergyCalibration.fromStored(listOf(0.0, 3.0)).isChannelScale).isFalse()
        assertThat(EnergyCalibration.fromStored(listOf(1.0, 1.0)).isChannelScale).isFalse()
        assertThat(EnergyCalibration.fromStored(listOf(0.0, 1.0, 1e-6)).isChannelScale).isFalse()
        assertThat(EnergyCalibration.TYPICAL.isChannelScale).isFalse()
    }

    @Test fun noHintsPeaksIdentificationOrKuthOnAChannelScaleSpectrum() {
        val real = RealisticSpectra.uraninite()
        val raw = SpectrumData(real.counts, real.variance, real.liveTimeS, marker)
        assertThat(raw.isUncalibrated).isTrue()
        // The same counts with their true calibration do produce results, so the guard is what suppresses them.
        assertThat(IsotopeClassifier.classify(real).confidence).isNotEqualTo(HintConfidence.INSUFFICIENT)
        assertThat(PeakSearch.find(real)).isNotEmpty()

        val hint = IsotopeClassifier.classify(raw)
        assertThat(hint.confidence).isEqualTo(HintConfidence.INSUFFICIENT)
        assertThat(hint.hint).isEqualTo(SourceHint.NONE)
        assertThat(PeakSearch.find(raw)).isEmpty()
        assertThat(SnipPeakFinder.find(raw)).isEmpty()
        val id = IsotopeAnalyzer.analyze(raw, RealisticSpectra.background().let { SpectrumData(it.counts, it.variance, it.liveTimeS, marker) })
        assertThat(id.chains).isEmpty()
        assertThat(id.peaks).isEmpty()
        assertThat(id.mainChain()).isNull()
        assertThat(KuthWindows.rates(raw, raw)).isNull()
    }
}

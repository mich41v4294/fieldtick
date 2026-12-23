package app.fieldtick.signal.spectrum

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Classifier behaviour on the realistic RC-110 spectra of [RealisticSpectra] (background-subtracted, as the app
 * does). These guard the uncertainty model documented on [IsotopeClassifier].
 */
class ClassifierCalibrationTest {
    private val bg = RealisticSpectra.background()
    private val seeds = listOf(2, 12, 22)

    private fun classify(s: SpectrumData) = IsotopeClassifier.classify(s.subtractBackground(bg)).also { h ->
        println("${h.hint} ${h.confidence} χ²/dof=${"%.2f".format(h.reducedChiSquare)} " +
            h.components.joinToString { "${it.series}=${"%.3f".format(it.share)}±${"%.3f".format(it.shareSigma)} (${"%.1f".format(it.significance)}σ)" })
    }

    @Test fun highStatisticsUraniniteIsHighConfidence() {
        for (seed in seeds) {
            val h = classify(RealisticSpectra.uraninite(seed = seed))
            assertThat(h.hint).isEqualTo(SourceHint.URANIUM)
            assertThat(h.confidence).isEqualTo(HintConfidence.HIGH)
            // The model (with U-235 and the continuum systematics) describes the spectrum.
            assertThat(h.reducedChiSquare).isLessThan(2.0)
            assertThat(h.component(Series.U238)!!.share).isGreaterThan(0.9)
        }
        // One minute of the same rock is still enough.
        assertThat(classify(RealisticSpectra.uraninite(liveS = 60.0, seed = 5)).confidence).isEqualTo(HintConfidence.HIGH)
    }

    @Test fun monaziteIsThoriumWithSomeUranium() {
        for (seed in seeds) {
            val h = classify(RealisticSpectra.monazite(seed = seed + 1))
            assertThat(h.hint).isEqualTo(SourceHint.THORIUM)
            assertThat(h.confidence).isEqualTo(HintConfidence.HIGH)
            assertThat(h.component(Series.U238)!!.share).isWithin(0.1).of(0.15)
        }
    }

    @Test fun cesiumCheckSourceIsHighConfidence() {
        for (seed in seeds) {
            val h = classify(RealisticSpectra.cs137(seed = seed + 3))
            assertThat(h.hint).isEqualTo(SourceHint.CESIUM_137)
            assertThat(h.confidence).isEqualTo(HintConfidence.HIGH)
            assertThat(h.reducedChiSquare).isLessThan(4.0)
        }
    }

    @Test fun kFeldsparIsPotassium() {
        for (seed in seeds) {
            val h = classify(RealisticSpectra.kFeldspar(seed = seed + 2))
            assertThat(h.hint).isEqualTo(SourceHint.POTASSIUM)
            assertThat(h.confidence).isAnyOf(HintConfidence.LOW, HintConfidence.MEDIUM)
            assertThat(h.component(Series.K40)!!.significance).isGreaterThan(6.0)
        }
    }

    @Test fun unmodelledSourceNeverReachesHigh() {
        val co60 = listOf(1173.2 to 1.0, 1332.5 to 1.0)
        for (seed in seeds) {
            val alone = classify(RealisticSpectra.withBackground(RealisticSpectra.Mix(extra = co60, scatter = 0.15), 300.0, 600.0, seed))
            assertThat(alone.confidence).isNoneOf(HintConfidence.HIGH, HintConfidence.MEDIUM)
            val kPlusCo = classify(RealisticSpectra.withBackground(RealisticSpectra.Mix(k = 1.0, scatter = 0.25, extra = co60.map { it.first to 0.3 }), 60.0, 1800.0, seed))
            assertThat(kPlusCo.confidence).isNoneOf(HintConfidence.HIGH, HintConfidence.MEDIUM)
            // Uranium ore contaminated with Co-60: the uranium is still seen, but only tentatively.
            val uPlusCo = classify(RealisticSpectra.withBackground(RealisticSpectra.Mix(u = 1.0, scatter = 0.35, extra = co60.map { it.first to 0.5 }), 1500.0, 600.0, seed))
            assertThat(uPlusCo.hint).isEqualTo(SourceHint.URANIUM)
            assertThat(uPlusCo.confidence).isEqualTo(HintConfidence.LOW)
            assertThat(uPlusCo.reducedChiSquare).isGreaterThan(10.0)
        }
    }

    @Test fun backgroundAloneIsNotConfidentlyAnything() {
        val h = classify(RealisticSpectra.lowCount(seed = 6))
        assertThat(h.confidence).isEqualTo(HintConfidence.INSUFFICIENT)
    }
}

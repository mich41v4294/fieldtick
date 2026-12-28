package app.fieldtick.spectrum

import app.fieldtick.signal.spectrum.EnergyResolution
import app.fieldtick.signal.spectrum.HintConfidence
import app.fieldtick.signal.spectrum.IsotopeLibrary
import app.fieldtick.signal.spectrum.Peak
import app.fieldtick.signal.spectrum.Series
import app.fieldtick.signal.spectrum.SourceHint
import app.fieldtick.spectrum.plot.markerLinesFor
import app.fieldtick.spectrum.plot.matchMarkers
import app.fieldtick.spectrum.plot.peakLabel
import app.fieldtick.spectrum.plot.supportedSeries
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Runs the production analysis on the synthetic scenarios used for screenshots. */
class AnalysisAndAdviceTest {
    private val bg = SpectrumSeries("bg", 1, SyntheticSpectra.background(), "bg")

    private fun analyze(data: app.fieldtick.signal.spectrum.SpectrumData, withBg: Boolean = true, subtract: Boolean = false) =
        SpectrumAnalysis.analyze(SpectrumSeries("s", 7, data, "s"), if (withBg) bg else null, subtract)

    @Test fun uraniniteIsUranium() {
        val r = analyze(SyntheticSpectra.uraninite())
        assertThat(r.hint!!.hint).isEqualTo(SourceHint.URANIUM)
        assertThat(r.hint!!.confidence).isAtLeast(HintConfidence.MEDIUM)
        assertThat(r.hintBackgroundSubtracted).isTrue()
        assertThat(r.peaksBackgroundSubtracted).isFalse()
        assertThat(r.basedOnVersion).isEqualTo(7)
        assertThat(r.peaks.mapNotNull { it.bestMatch?.energyKeV }).containsAtLeast(609.3, 1764.5)
    }

    @Test fun monaziteIsThorium() {
        val r = analyze(SyntheticSpectra.monazite())
        assertThat(r.hint!!.hint).isEqualTo(SourceHint.THORIUM)
        assertThat(r.peaks.mapNotNull { it.bestMatch?.energyKeV }).contains(2614.5)
    }

    @Test fun cs137CheckSource() {
        assertThat(analyze(SyntheticSpectra.cs137()).hint!!.hint).isEqualTo(SourceHint.CESIUM_137)
    }

    @Test fun subtractionFlagsAndSelfBackground() {
        val r = analyze(SyntheticSpectra.uraninite(), subtract = true)
        assertThat(r.peaksBackgroundSubtracted).isTrue()
        val noBg = analyze(SyntheticSpectra.uraninite(), withBg = false)
        assertThat(noBg.hintBackgroundSubtracted).isFalse()
    }

    @Test fun lowCountIsInsufficientAndAdvisesMeasuringLonger() {
        val data = SyntheticSpectra.lowCount()
        val r = analyze(data)
        assertThat(r.hint!!.confidence).isEqualTo(HintConfidence.INSUFFICIENT)
        assertThat(HintAdvice.message(r.hint, data.liveTimeS, data.totalCounts)).contains("few minutes")
    }

    @Test fun adviceExtrapolatesWithSqrtT() {
        val r = analyze(SyntheticSpectra.background(liveS = 120.0, seed = 9), withBg = false)
        val h = r.hint!!
        val lead = h.components.maxBy { it.share }.significance
        val extra = HintAdvice.extraTimeS(h, 120.0, lead * 2)
        // Doubling significance needs 4× the time → 3× more.
        assertThat(extra!!).isWithin(1e-6).of(360.0)
    }

    @Test fun noAdviceWhenConfident() {
        val data = SyntheticSpectra.monazite()
        val r = analyze(data)
        if (r.hint!!.confidence >= HintConfidence.MEDIUM) {
            assertThat(HintAdvice.message(r.hint, data.liveTimeS, data.totalCounts)).isNull()
        }
        assertThat(HintAdvice.message(null, 1.0, 1.0)).isNull()
    }

    @Test fun matchedPeaksLightUpMarkersInsteadOfDuplicateLabels() {
        val markers = markerLinesFor(setOf(Series.U238), EnergyResolution())
        val bi609 = IsotopeLibrary.lines.first { it.energyKeV == 609.3 }
        val tl583 = IsotopeLibrary.lines.first { it.energyKeV == 583.2 }
        val peaks = listOf(
            Peak(207.0, 611.0, 1000.0, 30.0, 33.0, 51.0, listOf(bi609)),
            Peak(200.0, 584.0, 500.0, 30.0, 16.0, 50.0, listOf(tl583)),
            Peak(340.0, 1001.0, 300.0, 30.0, 10.0, 65.0, emptyList()),
        )
        val m = matchMarkers(markers, peaks)
        assertThat(m.detected[markers.indexOfFirst { it.line == bi609 }]).isTrue()
        assertThat(m.detected.count { it }).isEqualTo(1)
        assertThat(m.peakNeedsLabel.toList()).containsExactly(false, true, true).inOrder()
        assertThat(peakLabel(peaks[1], m.peakLine[1])).isEqualTo("Tl-208 583")
        assertThat(peakLabel(peaks[2], m.peakLine[2])).isEqualTo("1001 keV")
    }

    private val allMarkers = markerLinesFor(MarkerSeries.toSet(), EnergyResolution())

    @Test fun uraniniteLightsNoThoriumMarker() {
        // The ~925 keV peak matches Ac-228 911 and Bi-214 934; the U hint must attribute it to Bi-214.
        val r = analyze(SyntheticSpectra.uraninite())
        val m = matchMarkers(allMarkers, r.peaks, supportedSeries(r.hint))
        val lit = allMarkers.filterIndexed { i, _ -> m.detected[i] }.map { it.line.series }.toSet()
        assertThat(lit).doesNotContain(Series.TH232)
        assertThat(lit).contains(Series.U238)
        assertThat(m.peakLine.filterNotNull().map { it.energyKeV }).contains(934.1)
        // Without the hint, the peak search's own context-aware ranking (Bi-214 1120/1764 confirm uranium, no
        // unambiguous thorium peak) also attributes the ~925 keV peak to Bi-214 934.
        val naive = matchMarkers(allMarkers, r.peaks, null)
        assertThat(allMarkers.filterIndexed { i, _ -> naive.detected[i] }.map { it.line.series }).doesNotContain(Series.TH232)
        assertThat(naive.peakLine.filterNotNull().map { it.energyKeV }).contains(934.1)
    }

    @Test fun monaziteKeepsThoriumAttribution() {
        val r = analyze(SyntheticSpectra.monazite())
        val m = matchMarkers(allMarkers, r.peaks, supportedSeries(r.hint))
        val lit = allMarkers.filterIndexed { i, _ -> m.detected[i] }.map { it.line.energyKeV }
        assertThat(lit).containsAtLeast(238.6, 583.2, 2614.5)
    }

    @Test fun hiddenPeaksLightNothingButKeepArraysAligned() {
        val r = analyze(SyntheticSpectra.monazite())
        val m = matchMarkers(allMarkers, r.peaks, supportedSeries(r.hint), lightMarkers = false)
        assertThat(m.detected.none { it }).isTrue()
        assertThat(m.peakLine.size).isEqualTo(r.peaks.size)
        assertThat(m.peakNeedsLabel.size).isEqualTo(r.peaks.size)
    }

    @Test fun insufficientDataLightsNothing() {
        val r = analyze(SyntheticSpectra.lowCount())
        val m = matchMarkers(allMarkers, r.peaks, supportedSeries(r.hint))
        assertThat(m.detected.none { it }).isTrue()
        assertThat(m.peakNeedsLabel.all { it }).isTrue()
    }

    @Test fun lowConfidenceAdviceEstimatesFromShareUncertainty() {
        val data = SyntheticSpectra.kFeldspar()
        val r = analyze(data)
        if (r.hint!!.confidence == HintConfidence.LOW) {
            assertThat(HintAdvice.message(r.hint, data.liveTimeS, data.totalCounts)).contains("min more")
        }
    }

    @Test fun markerLinesArePrimaryLinesOfSelectedSeries() {
        val m = markerLinesFor(setOf(Series.TH232, Series.AM241), EnergyResolution())
        assertThat(m.map { it.line.series }.toSet()).containsExactly(Series.TH232, Series.AM241)
        assertThat(m.all { it.line.primary }).isTrue()
        assertThat(m.first { it.line.energyKeV == 59.5 }.label).isEqualTo("Am-241 59.5")
        // Diagnostic lines outrank weak neighbours.
        assertThat(m.first { it.line.energyKeV == 2614.5 }.priority).isGreaterThan(m.first { it.line.energyKeV == 338.3 }.priority)
    }

    @Test fun formatting() {
        assertThat(Fmt.duration(45.0)).isEqualTo("45 s")
        assertThat(Fmt.duration(600.0)).isEqualTo("10 min")
        assertThat(Fmt.duration(750.0)).isEqualTo("12 min 30 s")
        assertThat(Fmt.duration(3900.0)).isEqualTo("1 h 05 min")
        assertThat(Fmt.clock(65.0)).isEqualTo("1:05")
        assertThat(Fmt.clock(3611.0)).isEqualTo("1:00:11")
        assertThat(Fmt.rate(1521.7)).isEqualTo("1\u202F522")
        // Never a comma: "1,522" reads as 1.522 in Czech/Slovak.
        assertThat(Fmt.rate(123_456.4)).isEqualTo("123\u202F456")
        assertThat(Fmt.rate(999.6)).isEqualTo("1\u202F000")
        assertThat(Fmt.groupThousands("-1234567")).isEqualTo("\u22121\u202F234\u202F567")
        assertThat(Fmt.groupThousands("123")).isEqualTo("123")
        assertThat(Fmt.rate(19.94)).isEqualTo("19.9")
        assertThat(Fmt.rate(0.456)).isEqualTo("0.46")
        assertThat(Fmt.date(0L, java.util.TimeZone.getTimeZone("UTC"))).isEqualTo("1 Jan 1970, 00:00")
    }

    @Test fun uiStateSubtractionAvailability() {
        val s = SpectrumSeries("s", 1, SyntheticSpectra.lowCount(), "s")
        assertThat(SpectrumUiState(spectrum = s).subtractionAvailable).isFalse()
        assertThat(SpectrumUiState(spectrum = s, background = bg).subtractionAvailable).isTrue()
        // Equality by id + version only.
        assertThat(SpectrumSeries("s", 1, SyntheticSpectra.background(), "x")).isEqualTo(s)
        assertThat(SpectrumSeries("s", 2, s.data, "s")).isNotEqualTo(s)
    }
}

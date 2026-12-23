package app.fieldtick.spectrum

import app.fieldtick.signal.spectrum.EnergyResolution
import app.fieldtick.signal.spectrum.IsotopeClassifier
import app.fieldtick.signal.spectrum.PeakSearch

/**
 * Analysis entry point for the integration layer. CPU-heavy (tens of ms on a phone): call it on
 * `Dispatchers.Default`, once per new spectrum version, never from composition.
 *
 * The isotope hint is computed on the background-subtracted spectrum whenever a compatible background is
 * available (it describes the rock, not rock + surroundings); peaks follow the view (subtracted only when
 * [subtractForPeaks]). Pass `background = null` when [spectrum] *is* the background.
 */
object SpectrumAnalysis {
    fun analyze(
        spectrum: SpectrumSeries,
        background: SpectrumSeries?,
        subtractForPeaks: Boolean,
        resolution: EnergyResolution = EnergyResolution(),
    ): SpectrumAnalysisResult {
        val raw = spectrum.data
        val bg = background?.data?.takeIf { it.channels == raw.channels && it.liveTimeS > 0 && raw.liveTimeS > 0 }
        val subtracted = bg?.let { raw.subtractBackground(it) }
        val hint = IsotopeClassifier.classify(subtracted ?: raw, resolution)
        val peakInput = if (subtractForPeaks && subtracted != null) subtracted else raw
        val peaks = PeakSearch.find(peakInput, resolution)
        return SpectrumAnalysisResult(
            hint = hint,
            peaks = peaks,
            hintBackgroundSubtracted = subtracted != null,
            peaksBackgroundSubtracted = peakInput !== raw,
            basedOnVersion = spectrum.version,
        )
    }
}

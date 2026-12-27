package app.fieldtick.spectrum

import app.fieldtick.signal.spectrum.EnergyResolution
import app.fieldtick.signal.spectrum.IsotopeAnalyzer
import app.fieldtick.signal.spectrum.IsotopeClassifier
import app.fieldtick.signal.spectrum.KuthSensitivity
import app.fieldtick.signal.spectrum.KuthWindows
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
        /** User calibration or the rough default for this detector; null = no K/U/Th estimate. */
        kuthSensitivity: KuthSensitivity? = null,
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
            identification = IsotopeAnalyzer.analyze(raw, bg, resolution),
            kuth = kuthSensitivity?.let { sens -> KuthWindows.rates(raw, bg)?.let(sens::solve) },
            kuthAvailable = kuthSensitivity != null,
        )
    }
}

/** English analysis note appended to exported spectra (N42 / XML remark, CSV note). Indicative only. */
object AnalysisNote {
    fun text(a: SpectrumAnalysisResult?): String? {
        val id = a?.identification ?: return null
        val parts = ArrayList<String>()
        parts += "Analysis (indicative, not a laboratory analysis): " + id.summary() +
            if (id.backgroundSubtracted) " Background subtracted." else " No background subtracted."
        val k = a.kuth
        if (k != null) {
            fun f(v: Double, s: Double) = String.format(java.util.Locale.ROOT, "%.2f +/- %.2f", v, s)
            val cal = if (k.calibration == app.fieldtick.signal.spectrum.KuthCalibrationKind.USER_REFERENCE) "user calibration" else "ROUGH built-in default"
            parts += "K/U/Th window method (${k.geometry.name}, $cal): K ${f(k.kPercent, k.kSigma)} %, eU ${f(k.uPpm, k.uSigma)} ppm, " +
                "eTh ${f(k.thPpm, k.thSigma)} ppm (equivalent values, secular equilibrium assumed)."
        }
        return parts.joinToString(" ")
    }
}

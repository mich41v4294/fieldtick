package app.fieldtick.signal.spectrum

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/** A peak found by [PeakSearch]. */
data class Peak(
    /** Interpolated centroid channel. */
    val channel: Double,
    val energyKeV: Double,
    val net: Double,
    val netSigma: Double,
    val significance: Double,
    /** Model FWHM at this energy, keV. */
    val fwhmKeV: Double,
    /**
     * Library lines within half a FWHM, most plausible first — ranked with the series context of the other
     * peaks in the same spectrum (see [IsotopeLibrary.match], [SeriesContext]).
     */
    val matches: List<GammaLine>,
) {
    val bestMatch: GammaLine? get() = matches.firstOrNull()
}

/**
 * Simple, robust peak search: at every channel a window of ±0.6 FWHM (model resolution) is compared with
 * a straight-line continuum from adjacent side bands; local maxima of the net significance above
 * [minSigma] (and with net ≥ [minPeakToContinuum] × continuum) are peaks. The centroid is refined by
 * parabolic interpolation of the significance.
 *
 * Broad continuum features (Compton edges, backscatter) can occasionally pass at very high statistics;
 * matching against the library helps tell them apart.
 */
object PeakSearch {
    fun find(
        spectrum: SpectrumData,
        resolution: EnergyResolution = EnergyResolution(),
        minSigma: Double = 4.0,
        minEnergyKeV: Double = 40.0,
        minPeakToContinuum: Double = 0.05,
        maxPeaks: Int = 25,
    ): List<Peak> {
        if (spectrum.isUncalibrated) return emptyList() // channel numbers, not energies
        val n = spectrum.channels
        val cal = spectrum.calibration
        val startCh = max(0, (cal.channel(minEnergyKeV) ?: 0.0).toInt())
        val sig = DoubleArray(n) { Double.NEGATIVE_INFINITY }
        val nets = DoubleArray(n)
        val sigmas = DoubleArray(n)
        val halfW = IntArray(n)
        for (c in startCh until n) {
            val e = cal.energyKeV(c)
            if (cal.keVPerChannel(c.toDouble()) <= 0) continue
            val h = RoiAnalysis.halfWidthChannels(spectrum, e, resolution.fwhmKeV(e))
            val w = max(h, 2)
            val bin = (c - h)..(c + h)
            val left = (c - h - w)..(c - h - 1)
            val right = (c + h + 1)..(c + h + w)
            if (left.first < 0 || right.last >= n) continue
            val op = RoiAnalysis.Operator(bin, left, right)
            val gross = bin.sumOf { spectrum.counts[it] }
            val grossVar = bin.sumOf { spectrum.variance[it] }
            val (cont, contVar) = op.continuum(spectrum.counts, spectrum.variance)
            val net = gross - cont
            val s = sqrt(max(grossVar + contVar, 1e-9))
            if (net < minPeakToContinuum * max(cont, 0.0)) continue
            sig[c] = net / s
            nets[c] = net
            sigmas[c] = s
            halfW[c] = h
        }
        val candidates = ArrayList<Peak>()
        for (c in startCh until n) {
            val s = sig[c]
            if (s < minSigma) continue
            val h = halfW[c]
            var isMax = true
            for (d in -h..h) {
                if (d == 0) continue
                val k = c + d
                if (k in 0 until n && (sig[k] > s || (sig[k] == s && d < 0))) { isMax = false; break }
            }
            if (!isMax) continue
            val sm = if (c > 0 && sig[c - 1].isFinite()) sig[c - 1] else s
            val sp = if (c < n - 1 && sig[c + 1].isFinite()) sig[c + 1] else s
            val denom = sm - 2 * s + sp
            val off = if (denom < 0) (0.5 * (sm - sp) / denom).coerceIn(-1.0, 1.0) else 0.0
            val ch = c + off
            val e = cal.energyKeV(ch)
            val fwhm = resolution.fwhmKeV(e)
            candidates += Peak(ch, e, nets[c], sigmas[c], s, fwhm, IsotopeLibrary.match(e, fwhm / 2))
        }
        // Keep the strongest within one FWHM of each other.
        val kept = ArrayList<Peak>()
        for (p in candidates.sortedByDescending { it.significance }) {
            if (kept.none { abs(it.energyKeV - p.energyKeV) < p.fwhmKeV }) kept += p
            if (kept.size >= maxPeaks) break
        }
        // Second pass: re-rank each peak's candidates with the series the *unambiguous* peaks support, so a
        // uranium ore's ~925 keV peak is Bi-214 934 rather than Ac-228 911 (and vice versa for thorium).
        val context = SeriesContext.fromMatches(kept.map { it.matches to it.significance })
        return kept
            .map { if (context == SeriesContext.NONE || it.matches.size < 2) it else it.copy(matches = IsotopeLibrary.match(it.energyKeV, it.fwhmKeV / 2, context.forPeak(it.significance))) }
            .sortedBy { it.energyKeV }
    }
}

package app.fieldtick.signal.spectrum

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sqrt

/** A peak found by [SnipPeakFinder] (Gaussian-fitted on the SNIP-corrected spectrum). */
data class FoundPeak(
    val energyKeV: Double,
    val energySigmaKeV: Double,
    val fwhmKeV: Double,
    /** Net area from [PeakFit] (counts above the local linear background) and its 1σ. */
    val area: Double,
    val areaSigma: Double,
    val candidates: List<AnalysisLine>,
) {
    val significance: Double get() = if (areaSigma > 0) area / areaSigma else 0.0
}

/**
 * Peak search: resolution-adaptive smoothing → SNIP baseline → local maxima of (smoothed − baseline) that exceed
 * 3σ of the smoothed value → Poisson-weighted Gaussian fit ([PeakFit.fit], refines the centroid and gives the
 * net area with its uncertainty). Peaks must have fit significance ≥ [minSigma] and a FWHM between half and twice
 * the model's. Library candidates are the lines within half a model FWHM of the fitted centroid.
 */
object SnipPeakFinder {
    fun find(
        spectrum: SpectrumData,
        resolution: EnergyResolution = EnergyResolution(),
        minSigma: Double = 4.0,
        minEnergyKeV: Double = 40.0,
        maxPeaks: Int = 25,
    ): List<FoundPeak> {
        if (spectrum.isUncalibrated) return emptyList()
        val n = spectrum.channels
        val cal = spectrum.calibration
        val sm = SpectrumSmoothing.adaptive(spectrum.counts, spectrum.variance, cal, resolution)
        val base = Snip.baseline(sm.values, Snip.halfWidths(n, cal, resolution))
        val fwhmCh = DoubleArray(n) { i ->
            val k = cal.keVPerChannel(i.toDouble())
            if (k > 0) resolution.fwhmKeV(cal.energyKeV(i)) / k else 0.0
        }
        val start = max(5, (cal.channel(minEnergyKeV) ?: 0.0).toInt())
        val fits = ArrayList<FoundPeak>()
        for (i in start until n - 5) {
            val f = fwhmCh[i]
            if (f < 2.0) continue
            val s = sm.values[i] - base[i]
            if (s < 3.0 * sqrt(max(sm.variance[i], 1e-9))) continue
            val r = max(1, (f / 2).toInt())
            var isMax = true
            for (d in -r..r) {
                val k = i + d
                if (d != 0 && k in 0 until n) {
                    val sk = sm.values[k] - base[k]
                    if (sk > s || (sk == s && d < 0)) { isMax = false; break }
                }
            }
            if (!isMax) continue
            val fit = PeakFit.fit(spectrum.counts, i.toDouble(), max(5, (1.2 * f).toInt()), f, spectrum.variance) ?: continue
            if (fit.significance < minSigma) continue
            if (fit.fwhm < 0.5 * f || fit.fwhm > 2.0 * f) continue
            if (abs(fit.centroid - i) > f) continue
            val e = cal.energyKeV(fit.centroid)
            val fw = resolution.fwhmKeV(e)
            fits += FoundPeak(
                e, fit.centroidSigma * cal.keVPerChannel(fit.centroid), fit.fwhm * cal.keVPerChannel(fit.centroid),
                fit.area, fit.areaSigma, AnalysisLibrary.match(e, fw / 2),
            )
        }
        val kept = ArrayList<FoundPeak>()
        for (p in fits.sortedByDescending { it.significance }) {
            if (kept.none { abs(it.energyKeV - p.energyKeV) < 0.5 * resolution.fwhmKeV(p.energyKeV) }) kept += p
            if (kept.size >= maxPeaks) break
        }
        return kept.sortedBy { it.energyKeV }
    }
}

/** How one gamma line of an identified chain is seen in the spectrum. */
data class LineEvidence(
    val chain: Chain,
    val nuclide: String,
    val energyKeV: Double,
    /** Net counts in the line window (continuum from side bands) and 1σ. */
    val net: Double,
    val netSigma: Double,
    /** Currie critical level and detection limit, counts (σ₀ from the continuum under the window). */
    val criticalLevel: Double,
    val detectionLimit: Double,
    /** Other chains' key lines within three quarters of a FWHM (the line cannot be told apart by position). */
    val overlapsWith: List<Chain>,
) {
    val detected: Boolean get() = net > criticalLevel
    val significance: Double get() = if (netSigma > 0) net / netSigma else 0.0
}

/** Evidence for one chain; see [IsotopeAnalyzer] for how [confidence] is derived. INDICATIVE. */
data class ChainEvidence(
    val chain: Chain,
    val confidence: HintConfidence,
    /** Fitted amplitude significance (amplitude / 1σ, Birge-scaled). */
    val significance: Double,
    /** Share of the fitted line signal inside the analysis windows (0..1). */
    val share: Double,
    /** Windows where this chain is expected at ≥ 2σ, and how many of them are consistent with the data. */
    val expectedWindows: Int,
    val supportedWindows: Int,
    val lines: List<LineEvidence>,
)

/** Result of [IsotopeAnalyzer.analyze]. INDICATIVE — not a laboratory analysis. */
data class IsotopeIdentification(
    /** Chains with at least LOW confidence, best first (confidence, then share). */
    val chains: List<ChainEvidence>,
    val peaks: List<FoundPeak>,
    val backgroundSubtracted: Boolean,
    val reducedChiSquare: Double,
    val totalCounts: Double,
    val liveTimeS: Double,
) {
    fun evidence(chain: Chain): ChainEvidence? = chains.firstOrNull { it.chain == chain }

    /** The dominant chain with its confidence, or null when the data do not support any. */
    fun mainChain(): MainChain? = chains.firstOrNull()?.let { MainChain(it.chain, it.confidence, chains.drop(1).map { c -> c.chain }) }

    /** English one-liner for export notes: "Likely: Th-232 chain (high), U-238 chain (medium)". */
    fun summary(): String =
        if (chains.isEmpty()) "No chain identified (insufficient data)"
        else "Likely: " + chains.joinToString(", ") { "${it.chain.label} (${it.confidence.name.lowercase()})" } + ". Indicative only."
}

/** The "main radiation chain" shown on labels and find details. Always indicative. */
data class MainChain(val chain: Chain, val confidence: HintConfidence, val alsoPresent: List<Chain> = emptyList()) {
    companion object {
        /**
         * Same answer for records stored before the new analysis existed (only the old [SourceHint] / confidence
         * names were persisted). Null for NONE / unknown / INSUFFICIENT.
         */
        fun fromStored(hint: String?, confidence: String?): MainChain? {
            val conf = HintConfidence.entries.firstOrNull { it.name == confidence } ?: return null
            if (conf == HintConfidence.INSUFFICIENT) return null
            return when (hint) {
                SourceHint.URANIUM.name -> MainChain(Chain.U238, conf)
                SourceHint.THORIUM.name -> MainChain(Chain.TH232, conf)
                SourceHint.POTASSIUM.name -> MainChain(Chain.K40, conf)
                SourceHint.CESIUM_137.name -> MainChain(Chain.CS137, conf)
                SourceHint.URANIUM_THORIUM.name -> MainChain(Chain.U238, conf, listOf(Chain.TH232))
                else -> null
            }
        }
    }
}

/**
 * Isotope identification by a joint fit of chain templates.
 *
 * Pipeline: (1) background subtraction, live-time normalised with propagated variance
 * ([SpectrumData.subtractBackground]) when a compatible background is supplied; (2) the spectrum is measured in
 * 15 energy windows around the strong lines, each with a straight continuum from side bands (the same linear
 * window operator as [IsotopeClassifier]); (3) a non-negative weighted least-squares fit of seven chain templates
 * (K-40, U-238 chain, Th-232 chain, Cs-137, Co-60, Am-241, I-131; lines from [AnalysisLibrary], Gaussian peaks of
 * the calibrated resolution, efficiency `(E/662)^-1.3`) to the window nets, so overlapping lines (583/609/662,
 * 338/352/364, 1120/1173, …) are separated by the lines they do *not* share; (4) per-line nets with Currie limits
 * for the key lines of every identified chain; (5) a [SnipPeakFinder] peak list.
 *
 * Confidence of a chain (all INDICATIVE; no certification claim):
 *  - listed only when its fitted amplitude is ≥ 3σ (≥ 4.5σ for man-made sources, which have no natural
 *    background and must show themselves);
 *  - an *expected* window is one where the chain's fitted contribution is ≥ 2σ of that window; it is *supported*
 *    unless the data fall > 3σ below the model there (a line that should be visible but is missing);
 *  - HIGH: ≥ 6σ, ≥ 2 expected windows, ≥ 80 % supported, χ² of those windows ≤ 4;
 *  - MEDIUM: ≥ 4σ with ≥ 2 expected windows and ≥ 60 % supported — or ≥ 6σ for a single-line source (K-40,
 *    Cs-137, Am-241), which can never exceed MEDIUM: one line cannot be cross-checked against another;
 *  - otherwise LOW. A poor global fit (χ²/dof > 4 → at most MEDIUM, > 10 → LOW) caps everything, as in
 *    [IsotopeClassifier].
 */
object IsotopeAnalyzer {
    private class Win(val bin: ClosedFloatingPointRange<Double>, val left: ClosedFloatingPointRange<Double>, val right: ClosedFloatingPointRange<Double>, val systematic: Double)

    private fun g(left: ClosedFloatingPointRange<Double>, right: ClosedFloatingPointRange<Double>, sys: Double, vararg bins: ClosedFloatingPointRange<Double>) = bins.map { Win(it, left, right, sys) }

    // Group layout follows IsotopeClassifier's (continuum systematics: 15 % in the backscatter region, 6 % around
    // 583–662, 3 % elsewhere) plus an Am-241 window (25 %: the continuum falls steeply near the threshold) and
    // Co-60 windows.
    private val windows: List<Win> =
        g(38.0..50.0, 100.0..118.0, 0.25, 52.0..68.0) +
            g(195.0..212.0, 385.0..410.0, 0.15, 220.0..262.0, 275.0..318.0, 325.0..375.0) +
            g(510.0..535.0, 700.0..730.0, 0.06, 555.0..595.0, 596.0..640.0, 645.0..690.0) +
            g(830.0..860.0, 1010.0..1060.0, 0.03, 880.0..940.0, 941.0..1000.0) +
            g(1040.0..1065.0, 1170.0..1200.0, 0.03, 1085.0..1160.0) +
            g(1040.0..1065.0, 1262.0..1285.0, 0.04, 1165.0..1225.0) +
            g(1262.0..1285.0, 1395.0..1415.0, 0.04, 1295.0..1365.0) +
            g(1300.0..1360.0, 1580.0..1640.0, 0.03, 1370.0..1570.0) +
            g(1600.0..1650.0, 1870.0..1950.0, 0.03, 1660.0..1860.0) +
            g(2300.0..2400.0, 2820.0..2950.0, 0.03, 2410.0..2810.0)

    private val chains = Chain.entries

    private const val MIN_SIG_NATURAL = 3.0
    private const val MIN_SIG_MAN_MADE = 4.5

    fun analyze(
        spectrum: SpectrumData,
        background: SpectrumData? = null,
        resolution: EnergyResolution = EnergyResolution(),
        efficiencyExponent: Double = -1.3,
        modelSystematic: Double = 0.10,
    ): IsotopeIdentification {
        val bg = background?.takeIf { it.channels == spectrum.channels && it.liveTimeS > 0 && spectrum.liveTimeS > 0 }
        val data = bg?.let { spectrum.subtractBackground(it) } ?: spectrum
        if (data.isUncalibrated) return IsotopeIdentification(emptyList(), emptyList(), bg != null, 0.0, data.totalCounts, data.liveTimeS)
        val peaks = SnipPeakFinder.find(data, resolution)
        val k = chains.size
        val templates = chains.map { template(it, data, resolution, efficiencyExponent) }

        val y = ArrayList<Double>()
        val v = ArrayList<Double>()
        val m = ArrayList<DoubleArray>()
        val used = ArrayList<IntRange>()
        for (w in windows) {
            val spec = RoiSpec(w.bin.start, w.bin.endInclusive, w.left, w.right)
            val r = RoiAnalysis.net(data, spec, w.systematic)
            if (!r.available) continue
            val bin = data.channelRange(spec.loKeV, spec.hiKeV) ?: continue
            val left = data.channelRange(w.left.start, w.left.endInclusive)
            val right = data.channelRange(w.right.start, w.right.endInclusive)
            val op = RoiAnalysis.Operator(bin, left, right)
            used += bin
            y += r.net
            v += max(r.netSigma * r.netSigma, 1.0)
            m += DoubleArray(k) { op.net(templates[it]) }
        }
        if (y.size < 2) return IsotopeIdentification(emptyList(), peaks, bg != null, 0.0, data.totalCounts, data.liveTimeS)

        val first = IsotopeClassifier.nnls(m, y, v, k)
        val v2 = v.indices.map { r -> v[r] + (modelSystematic * (0 until k).sumOf { m[r][it] * first.a[it] }).let { it * it } }
        val fit = IsotopeClassifier.nnls(m, y, v2, k)
        val dof = max(y.size - fit.active, 1)
        val redChi2 = fit.chi2 / dof
        val birge = redChi2.coerceIn(1.0, 4.0)
        for (row in fit.cov) for (j in row.indices) row[j] *= birge
        val totals = templates.map { t -> used.sumOf { b -> b.sumOf { t[it] } } }
        val contrib = DoubleArray(k) { fit.a[it] * totals[it] }
        val sum = contrib.sum()

        val found = ArrayList<ChainEvidence>()
        for ((ci, chain) in chains.withIndex()) {
            val a = fit.a[ci]
            val sigA = sqrt(max(fit.cov[ci][ci], 0.0))
            val z = if (a > 0 && sigA > 0) a / sigA else 0.0
            if (z < (if (chain.natural) MIN_SIG_NATURAL else MIN_SIG_MAN_MADE)) continue
            var expected = 0
            var supported = 0
            var chi = 0.0
            for (r in y.indices) {
                val sigR = sqrt(v2[r])
                val pc = a * m[r][ci]
                if (pc < 2.0 * sigR) continue
                expected++
                val pred = (0 until k).sumOf { m[r][it] * fit.a[it] }
                val pull = (y[r] - pred) / sigR
                chi += pull * pull
                if (pull > -3.0) supported++
            }
            val chainChi2 = if (expected > 0) chi / expected else 0.0
            val singleLine = AnalysisLibrary.keyLinesOf(chain).size == 1
            var conf = when {
                z >= 6 && !singleLine && expected >= 2 && supported >= 0.8 * expected && chainChi2 <= 4 -> HintConfidence.HIGH
                z >= 4 && !singleLine && expected >= 2 && supported >= 0.6 * expected -> HintConfidence.MEDIUM
                z >= 6 && singleLine && supported >= 1 -> HintConfidence.MEDIUM
                else -> HintConfidence.LOW
            }
            if (redChi2 > 4 && conf == HintConfidence.HIGH) conf = HintConfidence.MEDIUM
            if (redChi2 > 10) conf = HintConfidence.LOW
            found += ChainEvidence(chain, conf, z, if (sum > 0) contrib[ci] / sum else 0.0, expected, supported, emptyList())
        }
        val ordered = found.sortedWith(compareByDescending<ChainEvidence> { it.confidence.ordinal }.thenByDescending { it.share })
        val withLines = ordered.map { e -> e.copy(lines = lineEvidence(e.chain, data, resolution, efficiencyExponent)) }
        return IsotopeIdentification(withLines, peaks, bg != null, redChi2, data.totalCounts, data.liveTimeS)
    }

    /** Per-line nets with Currie limits for the key lines of [chain] that fall inside the calibrated range. */
    fun lineEvidence(chain: Chain, data: SpectrumData, resolution: EnergyResolution, efficiencyExponent: Double = -1.3): List<LineEvidence> {
        val strongest = AnalysisLibrary.keyLinesOf(chain).maxOfOrNull { AnalysisLibrary.weight(it, efficiencyExponent) } ?: return emptyList()
        return AnalysisLibrary.keyLinesOf(chain)
            .filter { AnalysisLibrary.weight(it, efficiencyExponent) >= 0.05 * strongest }
            .mapNotNull { l ->
                val e = l.energyKeV
                val fw = resolution.fwhmKeV(e)
                val spec = RoiAnalysis.defaultSpec(data, e - 0.6 * fw, e + 0.6 * fw, resolution)
                val bin = data.channelRange(spec.loKeV, spec.hiKeV) ?: return@mapNotNull null
                val left = spec.leftBand?.let { data.channelRange(it.start, it.endInclusive) }
                val right = spec.rightBand?.let { data.channelRange(it.start, it.endInclusive) }
                if (left == null && right == null) return@mapNotNull null
                val op = RoiAnalysis.Operator(bin, left, right)
                val gross = bin.sumOf { data.counts[it] }
                val grossVar = bin.sumOf { data.variance[it] }
                val (cont, contVar) = op.continuum(data.counts, data.variance)
                // σ₀: variance of the net when the true net is zero (bin variance at the continuum level).
                val bin0 = if (gross > 1e-9) grossVar * (max(cont, 0.0) / gross).coerceIn(0.0, 1.0) else grossVar
                val sigma0 = sqrt(max(bin0 + contVar, 1e-9))
                val overlaps = AnalysisLibrary.lines.filter { it.key && it.chain != chain && abs(it.energyKeV - e) < 0.75 * fw }.map { it.chain }.distinct()
                LineEvidence(chain, l.nuclide, e, gross - cont, sqrt(max(grossVar + contVar, 1e-9)), Currie.criticalLevel(sigma0), Currie.detectionLimit(sigma0), overlaps)
            }
    }

    /** Noise-free chain template (all lines of the chain, Gaussian peaks, relative efficiency). */
    internal fun template(chain: Chain, spectrum: SpectrumData, resolution: EnergyResolution, efficiencyExponent: Double): DoubleArray {
        val out = DoubleArray(spectrum.channels)
        val cal = spectrum.calibration
        for (line in AnalysisLibrary.linesOf(chain)) {
            val mu = line.energyKeV
            val s = resolution.sigmaKeV(mu)
            val amp = line.intensity * IsotopeClassifier.efficiency(mu, efficiencyExponent)
            val c0 = cal.channel(mu) ?: continue
            val kpc = cal.keVPerChannel(c0)
            if (kpc <= 0) continue
            val span = (5 * s / kpc).toInt() + 1
            for (ch in max(0, c0.toInt() - span)..minOf(spectrum.channels - 1, c0.toInt() + span)) {
                val z = (cal.energyKeV(ch) - mu) / s
                out[ch] += amp * cal.keVPerChannel(ch.toDouble()) * exp(-0.5 * z * z) / (s * 2.5066282746310002)
            }
        }
        return out
    }
}

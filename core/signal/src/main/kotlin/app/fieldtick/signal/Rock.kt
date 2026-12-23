package app.fieldtick.signal

import app.fieldtick.model.DetectorProfile
import app.fieldtick.model.Sample
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/** Phase of a rock measurement. */
enum class RockPhase {
    /** Discarding samples while the device's own filter forgets the pre-rock background. */
    WARMUP,
    MEASURING,

    /** Statistically settled (or max time reached, or stopped by the user). Result is final. */
    SETTLED,
}

/**
 * Device-independent score used to compare and rank finds, also across friends' detectors.
 * Never compare raw cps: an RC-110 counts ~2.5× an RC-103 in the same field.
 */
data class ComparableScore(
    /** Net dose rate at contact (rock − background), µSv/h. Primary ranking key. */
    val netMicroSvH: Double,
    val netMicroSvHSigma: Double,
    /** Gross / background (local, so only roughly comparable between sites). */
    val ratio: Double?,
    val ratioSigma: Double?,
) : Comparable<ComparableScore> {
    override fun compareTo(other: ComparableScore): Int = netMicroSvH.compareTo(other.netMicroSvH)
}

/** Result (running or final) of a rock measurement. All rates are means over the accumulation span. */
data class RockResult(
    val detectorModel: String,
    val detectorSerial: String,
    val cpsPerMicroSvH: Double,
    val startedAtWallMs: Long,
    /** Total time since start, including warm-up. */
    val durationMs: Long,
    /** Time actually accumulated (after warm-up). */
    val accumulatedMs: Long,
    val samples: Int,
    val grossCps: Double,
    val grossCpsSigma: Double,
    val backgroundKnown: Boolean,
    val backgroundCps: Double,
    val backgroundCpsSigma: Double,
    val netCps: Double,
    val netCpsSigma: Double,
    /** Gross / background; null when background unknown. */
    val ratio: Double?,
    val ratioSigma: Double?,
    val grossMicroSvH: Double,
    val netMicroSvH: Double,
    val netMicroSvHSigma: Double,
    val peakCps: Double,
    val peakMicroSvH: Double,
    val settled: Boolean,
    /** Net rate is at least `RockConfig.significantSigma` above a *known* background. */
    val significant: Boolean,
    /** The data stream had a gap (> 5 s) during accumulation; uncertainties only credit the time with data. */
    val interrupted: Boolean = false,
) {
    /** Net rate significance, σ. */
    val netSignificance: Double get() = if (netCpsSigma > 0) netCps / netCpsSigma else 0.0

    /** Relative 1σ uncertainty of the gross rate. */
    val grossRelativeUncertainty: Double get() = if (grossCps > 0) grossCpsSigma / grossCps else Double.POSITIVE_INFINITY

    val score: ComparableScore get() = ComparableScore(netMicroSvH, netMicroSvHSigma, ratio, ratioSigma)
}

/** Running state of a rock measurement. */
data class RockProgress(
    val phase: RockPhase,
    /** 0..1, reaches 1 when settled. */
    val progress: Float,
    val elapsedMs: Long,
    /** Null during warm-up. */
    val result: RockResult?,
)

/** Outcome of comparing two finds. */
enum class RockComparison { FIRST_HOTTER, SECOND_HOTTER, INDISTINGUISHABLE }

/** Ranking/comparison helpers that work across detector models. */
object RockRanking {
    /**
     * Hottest first, by net µSv/h at contact. Results measured without a known background (their "net" is
     * really gross) are ranked after all results that have one.
     */
    fun rank(results: List<RockResult>): List<RockResult> =
        results.sortedWith(compareByDescending<RockResult> { it.backgroundKnown }.thenByDescending { it.score.netMicroSvH })

    /** Compare two scores: hotter only if the difference is at least [sigmas]·σ_combined. */
    fun compare(a: ComparableScore, b: ComparableScore, sigmas: Double = 2.0): RockComparison {
        val d = a.netMicroSvH - b.netMicroSvH
        val s = sqrt(a.netMicroSvHSigma * a.netMicroSvHSigma + b.netMicroSvHSigma * b.netMicroSvHSigma)
        return when {
            abs(d) <= sigmas * s -> RockComparison.INDISTINGUISHABLE
            d > 0 -> RockComparison.FIRST_HOTTER
            else -> RockComparison.SECOND_HOTTER
        }
    }
}

/**
 * Measures a rock held against the detector until the result is statistically settled.
 *
 * The background is frozen at construction (take it before the rock is placed). Samples are discarded
 * during a warm-up of `clamp(T_eff, warmupMinMs, warmupMaxMs)` so the device's own filter has
 * forgotten the pre-rock reading. The gross rate is the mean of the remaining samples, its counting time
 * [Stats.combinedTimeS] of the filter length and the span. The measurement settles when, after
 * `minDurationMs`, the gross relative uncertainty is ≤ `targetRelativeUncertainty`, or at `maxDurationMs`.
 * Settling deliberately ignores the background's own uncertainty (it cannot be reduced by waiting longer),
 * but the reported net σ includes it.
 *
 * Net µSv/h uses the device's dose rate (energy-calibrated by the detector); if the device reports no
 * dose rate it falls back to `netCps / cpsPerMicroSvH`.
 */
class RockMeasurement(
    val profile: DetectorProfile,
    val background: BackgroundEstimate,
    private val startElapsedMs: Long,
    private val startWallMs: Long,
    private val config: RockConfig = RockConfig(),
) {
    private var n = 0
    private var first = 0L
    private var last = 0L
    private var creditedMs = 0L
    private var interrupted = false
    private var sumCps = 0.0
    private var sumDose = 0.0
    private val teffs = ArrayList<Double>()
    private var peakCps = 0.0
    private var peakDose = 0.0
    private var measuring = false

    var progress: RockProgress = RockProgress(RockPhase.WARMUP, 0f, 0, null)
        private set

    val isSettled: Boolean get() = progress.phase == RockPhase.SETTLED

    fun update(sample: Sample, teffS: Double): RockProgress {
        if (isSettled || sample.elapsedMs < startElapsedMs) return progress
        val elapsed = sample.elapsedMs - startElapsedMs
        if (sample.cps > peakCps) peakCps = sample.cps
        if (sample.doseRateMicroSvH > peakDose) peakDose = sample.doseRateMicroSvH
        if (!measuring) {
            val warmup = (teffS * 1000).toLong().coerceIn(config.warmupMinMs, config.warmupMaxMs)
            if (elapsed < warmup) {
                progress = RockProgress(RockPhase.WARMUP, (elapsed.toFloat() / config.minDurationMs).coerceIn(0f, 0.2f), elapsed, null)
                return progress
            }
            measuring = true
            first = sample.elapsedMs
        }
        if (n > 0) {
            val dt = sample.elapsedMs - last
            creditedMs += minOf(dt, MAX_CREDIT_STEP_MS)
            if (dt > GAP_MS) interrupted = true
        }
        n++
        last = sample.elapsedMs
        sumCps += sample.cps
        sumDose += sample.doseRateMicroSvH
        teffs += teffS
        val r = result(elapsed, settled = false)
        val rel = r.grossRelativeUncertainty
        val precisionFrac = if (rel.isFinite() && rel > 0) (config.targetRelativeUncertainty / rel).let { it * it } else 0.0
        val p = max(
            minOf(elapsed.toDouble() / config.minDurationMs, precisionFrac),
            elapsed.toDouble() / config.maxDurationMs,
        ).coerceIn(0.0, 1.0)
        progress = if (p >= 1.0) {
            RockProgress(RockPhase.SETTLED, 1f, elapsed, r.copy(settled = true))
        } else {
            // Never let the bar move backwards (e.g. at the warm-up → measuring hand-over).
            RockProgress(RockPhase.MEASURING, maxOf(p.toFloat(), progress.progress).coerceAtMost(0.99f), elapsed, r)
        }
        return progress
    }

    /** Stop now (user action). Returns the final result, or null if still warming up. */
    fun finish(): RockResult? {
        val r = progress.result ?: return null
        if (!isSettled) progress = RockProgress(RockPhase.SETTLED, progress.progress, progress.elapsedMs, r)
        return r
    }

    private fun result(elapsed: Long, settled: Boolean): RockResult {
        val gross = sumCps / n
        val grossDose = sumDose / n
        val teff = Stats.median(teffs.toDoubleArray())
        val spanS = creditedMs / 1000.0
        // Only counts collected since the start can be credited.
        val sinceStartS = (first - startElapsedMs + creditedMs) / 1000.0
        val t = max(minOf(Stats.combinedTimeS(teff, spanS), sinceStartS), 1e-3)
        val grossSigma = sqrt(max(gross, Stats.MIN_RATE) / t)
        val bgKnown = background.isKnown
        val bg = if (bgKnown) background.cps else 0.0
        val bgSigma = if (bgKnown) background.cpsSigma else 0.0
        val net = gross - bg
        val netSigma = sqrt(grossSigma * grossSigma + bgSigma * bgSigma)
        val ratio = if (bgKnown) gross / bg else null
        val ratioSigma = if (bgKnown && gross > 0) ratio!! * sqrt((grossSigma / gross).let { it * it } + (bgSigma / bg).let { it * it }) else null
        val hasDose = grossDose > 0.0
        val microSvPerCps = if (hasDose && gross > 0) grossDose / gross else 1.0 / profile.cpsPerMicroSvH
        val netDose = if (hasDose) grossDose - (if (bgKnown) background.doseRateMicroSvH else 0.0) else net / profile.cpsPerMicroSvH
        val netDoseSigma = netSigma * microSvPerCps
        return RockResult(
            detectorModel = profile.model,
            detectorSerial = profile.serial,
            cpsPerMicroSvH = profile.cpsPerMicroSvH,
            startedAtWallMs = startWallMs,
            durationMs = elapsed,
            accumulatedMs = creditedMs,
            samples = n,
            grossCps = gross,
            grossCpsSigma = grossSigma,
            backgroundKnown = bgKnown,
            backgroundCps = bg,
            backgroundCpsSigma = bgSigma,
            netCps = net,
            netCpsSigma = netSigma,
            ratio = ratio,
            ratioSigma = ratioSigma,
            grossMicroSvH = if (hasDose) grossDose else gross / profile.cpsPerMicroSvH,
            netMicroSvH = netDose,
            netMicroSvHSigma = netDoseSigma,
            peakCps = peakCps,
            peakMicroSvH = peakDose,
            settled = settled,
            significant = bgKnown && netSigma > 0 && net / netSigma >= config.significantSigma,
            interrupted = interrupted,
        )
    }

    private companion object {
        const val MAX_CREDIT_STEP_MS = 2_000L
        const val GAP_MS = 5_000L
    }
}

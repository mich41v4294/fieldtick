package app.fieldtick.signal

import app.fieldtick.model.chart.Series
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/*
 * Check-source log: the statistics behind "is this detector still reading the same on the same source?".
 *
 * A check run counts a background, then a source in a fixed geometry, until the NET rate (source - background)
 * has a target relative uncertainty. The history of net rates per detector and source is compared with a reference
 * (the weighted mean of the first runs, decay-corrected when the user gave a half-life). Everything here is a pure
 * function of readings; wording and storage live elsewhere. See docs/measurement/CHECK_SOURCE.md.
 */

/** Tuning of one check run. Defaults match the settings screen; [targetRelativeUncertainty] is a fraction (0.03 = 3 %). */
data class CheckSourceConfig(
    /** Stop counting the source once the 1σ relative uncertainty of the *net* rate is at or below this. */
    val targetRelativeUncertainty: Double = 0.03,
    /** Background phase: not shorter than this (accumulated time) … */
    val backgroundMinMs: Long = 60_000,
    /** … and ends at the latest after this (wall time), whatever its precision. */
    val backgroundMaxMs: Long = 180_000,
    /** Source phase: minimum accumulated time before the target is checked (a few counts are not a rate). */
    val sourceMinMs: Long = 20_000,
    /** Source phase: time cap (wall time since the source was placed). */
    val sourceMaxMs: Long = 600_000,
    /** Warm-up of each phase = the device filter length clamped to this range (see [RockConfig.warmupMinMs]). */
    val warmupMinMs: Long = 2_000,
    val warmupMaxMs: Long = 20_000,
)

/** A mean count rate with its 1σ counting uncertainty. */
data class RateEstimate(
    val cps: Double,
    val sigma: Double,
    /** Mean dose rate reported by the detector, µSv/h (0 = none). */
    val doseMicroSvH: Double,
    val samples: Int,
    /** Time with data behind the estimate (warm-up excluded). */
    val accumulatedMs: Long,
    /** Median device filter length, s. */
    val filterS: Double,
) {
    val relativeUncertainty: Double get() = if (cps > 0.0) sigma / cps else Double.POSITIVE_INFINITY
}

/**
 * Mean rate of device-filtered readings, with the same counting-time model as [RockMeasurement]: readings are
 * discarded while the device filter forgets the previous situation (a rock placed, a source moved), the mean of
 * the rest is the rate, and its counting time is [Stats.combinedTimeS] of the filter length and the credited span.
 */
class RateCounter(
    private val startElapsedMs: Long,
    private val warmupMinMs: Long = 2_000,
    private val warmupMaxMs: Long = 20_000,
    private val config: SignalConfig = SignalConfig(),
) {
    private var n = 0
    private var first = 0L
    private var last = Long.MIN_VALUE
    private var creditedMs = 0L
    private var sumCps = 0.0
    private var sumDose = 0.0
    private val teffs = ArrayList<Double>()
    private var measuring = false

    /** True until the warm-up is over and the first reading was counted. */
    val warmingUp: Boolean get() = n == 0

    /** Time with data counted so far. */
    val accumulatedMs: Long get() = creditedMs

    /** Offers one reading; false when it was not counted (before the start, a repeat, warm-up). */
    fun add(elapsedMs: Long, cps: Double, cpsErrPct: Double, doseMicroSvH: Double): Boolean {
        if (elapsedMs < startElapsedMs || elapsedMs <= last || !cps.isFinite() || cps < 0.0) return false
        val teff = Stats.effectiveTimeS(cps, cpsErrPct, config.fallbackWindowS, config.minEffectiveWindowS, config.maxEffectiveWindowS)
        if (!measuring) {
            val warmup = (teff * 1000).toLong().coerceIn(warmupMinMs, warmupMaxMs)
            if (elapsedMs - startElapsedMs < warmup) return false
            measuring = true
            first = elapsedMs
        }
        if (n > 0) creditedMs += min(elapsedMs - last, MAX_CREDIT_STEP_MS)
        n++
        last = elapsedMs
        sumCps += cps
        if (doseMicroSvH.isFinite()) sumDose += max(doseMicroSvH, 0.0)
        teffs += teff
        return true
    }

    fun estimate(): RateEstimate? {
        if (n == 0) return null
        val mean = sumCps / n
        val teff = Series.median(teffs.toDoubleArray())
        val spanS = creditedMs / 1000.0
        val sinceStartS = (first - startElapsedMs + creditedMs) / 1000.0
        val t = max(min(Stats.combinedTimeS(teff, spanS), sinceStartS), 1e-3)
        return RateEstimate(mean, sqrt(max(mean, Stats.MIN_RATE) / t), sumDose / n, n, creditedMs, teff)
    }

    private companion object {
        const val MAX_CREDIT_STEP_MS = 2_000L
    }
}

/** Net rate of a source over a background, with uncertainties propagated in quadrature. */
data class NetRate(
    val cps: Double,
    val sigma: Double,
    /** Net dose rate (µSv/h) and its σ; null when the detector reports none or the source term has no counts. */
    val doseMicroSvH: Double?,
    val doseSigma: Double?,
) {
    val relativeUncertainty: Double get() = if (cps > 0.0) sigma / cps else Double.POSITIVE_INFINITY
}

enum class CheckStopReason {
    /** The net rate reached the target relative uncertainty. */
    TARGET_REACHED,

    /** The background's own uncertainty keeps the net rate above the target however long the source is counted. */
    LIMITED_BY_BACKGROUND,

    /** The time cap came first. */
    TIME_CAP,
    STOPPED_BY_USER,
}

object CheckSourceMath {
    /** `net = source - background`, `σ = √(σ_s² + σ_b²)`; dose likewise (σ scaled by the source's dose per count). */
    fun net(source: RateEstimate, background: RateEstimate): NetRate {
        val net = source.cps - background.cps
        val sigma = sqrt(source.sigma * source.sigma + background.sigma * background.sigma)
        val hasDose = source.doseMicroSvH > 0.0 && background.doseMicroSvH > 0.0 && source.cps > 0.0
        val dose = if (hasDose) source.doseMicroSvH - background.doseMicroSvH else null
        val doseSigma = if (hasDose) sigma * (source.doseMicroSvH / source.cps) else null
        return NetRate(net, sigma, dose, doseSigma)
    }

    /** Multiplier that brings a rate measured [deltaMs] after the epoch back to the epoch: `2^(Δt / T½)`. 1 for no half-life. */
    fun decayCorrection(halfLifeDays: Double?, deltaMs: Long): Double {
        if (halfLifeDays == null || !halfLifeDays.isFinite() || halfLifeDays <= 0.0) return 1.0
        return 2.0.pow(deltaMs.toDouble() / MS_PER_DAY / halfLifeDays)
    }

    /** Fraction of the activity lost per year for [halfLifeDays] (0.0228 for Cs-137). */
    fun annualDecayFraction(halfLifeDays: Double): Double = 1.0 - 2.0.pow(-365.25 / halfLifeDays)

    const val MS_PER_DAY = 86_400_000.0
}

/** When a counting phase is complete. */
object CheckSourceStopRule {
    /** The background phase ends at its precision target (after the minimum time) or at its cap. */
    fun backgroundDone(bg: RateEstimate?, elapsedMs: Long, config: CheckSourceConfig): Boolean {
        if (elapsedMs >= config.backgroundMaxMs) return true
        bg ?: return false
        return bg.accumulatedMs >= config.backgroundMinMs && bg.relativeUncertainty <= config.targetRelativeUncertainty
    }

    /**
     * The source phase ends when the net relative uncertainty reaches the target, when the background term makes the
     * target unreachable and counting the source longer can no longer help (source σ at most half the background σ:
     * the net σ is then within 12 % of its floor), or at the time cap. Null = keep counting.
     */
    fun sourceDecision(src: RateEstimate?, bg: RateEstimate, elapsedMs: Long, config: CheckSourceConfig): CheckStopReason? {
        val capped = elapsedMs >= config.sourceMaxMs
        if (src == null || src.accumulatedMs < config.sourceMinMs) return if (capped) CheckStopReason.TIME_CAP else null
        val net = CheckSourceMath.net(src, bg)
        if (net.cps > 0.0 && net.relativeUncertainty <= config.targetRelativeUncertainty) return CheckStopReason.TARGET_REACHED
        if (net.cps > 0.0 && bg.sigma / net.cps > config.targetRelativeUncertainty && src.sigma <= 0.5 * bg.sigma) {
            return CheckStopReason.LIMITED_BY_BACKGROUND
        }
        return if (capped) CheckStopReason.TIME_CAP else null
    }
}

enum class CheckPhase { BACKGROUND, AWAIT_SOURCE, SOURCE, DONE }

/** Final outcome of a check run. */
data class CheckResult(
    val source: RateEstimate,
    val background: RateEstimate,
    val backgroundReused: Boolean,
    val net: NetRate,
    val stopReason: CheckStopReason,
    /** Wall time the source phase took. */
    val sourceElapsedMs: Long,
)

data class CheckProgress(
    val phase: CheckPhase,
    /** 0..1 of the current phase (1 when [CheckPhase.DONE]). */
    val fraction: Float,
    val phaseElapsedMs: Long,
    val background: RateEstimate?,
    val source: RateEstimate?,
    /** Live net rate; null until both phases have a reading. */
    val net: NetRate?,
    val result: CheckResult?,
)

/**
 * One guided check run: background (or a [reusedBackground]) → the user places the source ([beginSource]) → source,
 * until the stop rule fires. Feed it every reading with [add]; it never reads a clock.
 */
class CheckSourceRunner(
    private val config: CheckSourceConfig = CheckSourceConfig(),
    startElapsedMs: Long,
    private val reusedBackground: RateEstimate? = null,
) {
    private var bgCounter = RateCounter(startElapsedMs, config.warmupMinMs, config.warmupMaxMs)
    private var srcCounter: RateCounter? = null
    private var phaseStart = startElapsedMs
    private var lastElapsed = startElapsedMs
    private var background: RateEstimate? = reusedBackground

    var progress: CheckProgress = CheckProgress(
        if (reusedBackground != null) CheckPhase.AWAIT_SOURCE else CheckPhase.BACKGROUND, 0f, 0, reusedBackground, null, null, null,
    )
        private set

    /** Offers a reading (elapsed ms on the detector's clock, filtered cps, its error in %, dose rate in µSv/h). */
    fun add(elapsedMs: Long, cps: Double, cpsErrPct: Double, doseMicroSvH: Double): CheckProgress {
        lastElapsed = max(lastElapsed, elapsedMs)
        when (progress.phase) {
            CheckPhase.BACKGROUND -> {
                bgCounter.add(elapsedMs, cps, cpsErrPct, doseMicroSvH)
                background = bgCounter.estimate()
                val el = elapsedMs - phaseStart
                if (CheckSourceStopRule.backgroundDone(background, el, config) && background != null) {
                    progress = CheckProgress(CheckPhase.AWAIT_SOURCE, 0f, 0, background, null, null, null)
                } else {
                    val bg = background
                    val precision = if (bg != null && bg.relativeUncertainty.isFinite()) (config.targetRelativeUncertainty / bg.relativeUncertainty).let { it * it } else 0.0
                    val timeFrac = (bg?.accumulatedMs ?: 0L).toDouble() / config.backgroundMinMs
                    val p = max(min(timeFrac, precision), el.toDouble() / config.backgroundMaxMs).coerceIn(0.0, 0.99)
                    progress = CheckProgress(CheckPhase.BACKGROUND, p.toFloat(), el, bg, null, null, null)
                }
            }
            CheckPhase.SOURCE -> {
                val counter = srcCounter ?: return progress
                counter.add(elapsedMs, cps, cpsErrPct, doseMicroSvH)
                val bg = background ?: return progress
                val src = counter.estimate()
                val el = elapsedMs - phaseStart
                val reason = CheckSourceStopRule.sourceDecision(src, bg, el, config)
                progress = if (reason != null && src != null) finalProgress(src, bg, reason, el) else sourceProgress(src, bg, el)
            }
            CheckPhase.AWAIT_SOURCE, CheckPhase.DONE -> Unit
        }
        return progress
    }

    /** The source is in place at [elapsedMs]; only readings from now on count. No-op unless awaiting the source. */
    fun beginSource(elapsedMs: Long) {
        if (progress.phase != CheckPhase.AWAIT_SOURCE) return
        phaseStart = elapsedMs
        srcCounter = RateCounter(elapsedMs, config.warmupMinMs, config.warmupMaxMs)
        progress = CheckProgress(CheckPhase.SOURCE, 0f, 0, background, null, null, null)
    }

    /** Ends the source phase now (user action). Null when there is nothing to report yet. */
    fun finish(): CheckResult? {
        val src = srcCounter?.estimate() ?: return null
        val bg = background ?: return null
        if (progress.phase == CheckPhase.DONE) return progress.result
        progress = finalProgress(src, bg, CheckStopReason.STOPPED_BY_USER, lastElapsed - phaseStart)
        return progress.result
    }

    private fun sourceProgress(src: RateEstimate?, bg: RateEstimate, el: Long): CheckProgress {
        val net = src?.let { CheckSourceMath.net(it, bg) }
        val precision = net?.takeIf { it.cps > 0.0 }?.let { (config.targetRelativeUncertainty / it.relativeUncertainty).let { r -> r * r } } ?: 0.0
        val timeFrac = (src?.accumulatedMs ?: 0L).toDouble() / config.sourceMinMs
        val p = max(min(timeFrac, precision), el.toDouble() / config.sourceMaxMs).coerceIn(0.0, 0.99)
        return CheckProgress(CheckPhase.SOURCE, max(p.toFloat(), progress.fraction), el, bg, src, net, null)
    }

    private fun finalProgress(src: RateEstimate, bg: RateEstimate, reason: CheckStopReason, el: Long): CheckProgress {
        val net = CheckSourceMath.net(src, bg)
        val result = CheckResult(src, bg, reusedBackground != null, net, reason, el)
        return CheckProgress(CheckPhase.DONE, 1f, el, bg, src, net, result)
    }
}

// ---- history ------------------------------------------------------------------------------------------------------

/** One stored run as the history analysis sees it. */
data class CheckPoint(
    val id: Long,
    val wallMs: Long,
    val netCps: Double,
    val netSigma: Double,
)

/**
 * How a history is judged. A run is flagged when it differs from the expected value by more than [sigmaLimit] combined
 * σ **or** by more than [percentLimit] percent (0 disables the percent test); the evaluation records which test fired.
 */
data class DriftSettings(
    /** Runs that make up the reference (the first N of the detector × source history). */
    val referenceRuns: Int = 3,
    val sigmaLimit: Double = 3.0,
    val percentLimit: Double = 10.0,
)

/** Reference net rate of a source on one detector, valid at [epochWallMs] (before any decay). */
data class CheckReference(
    val epochWallMs: Long,
    val netCps: Double,
    val netSigma: Double,
    val runs: Int,
)

enum class DriftState {
    /** One of the runs the reference is built from. */
    REFERENCE_RUN,

    /** Fewer than [DriftSettings.referenceRuns] runs exist: nothing to compare with yet. */
    NO_REFERENCE,

    /** No usable reference (zero or negative net rate), so no comparison is possible. */
    INDETERMINATE,
    WITHIN_LIMITS,
    BELOW,
    ABOVE,
}

data class RunEvaluation(
    val point: CheckPoint,
    val state: DriftState,
    /** Reference rate decayed to this run's time, cps (null = no reference). */
    val expectedCps: Double?,
    /** Expected-value σ, cps. */
    val expectedSigma: Double?,
    /** (run − expected) / expected × 100; null without a reference. */
    val deviationPercent: Double?,
    /** (run − expected) / √(σ_run² + σ_expected²); null without a reference. */
    val z: Double?,
    /** The deviation exceeds [DriftSettings.sigmaLimit] σ, i.e. is beyond the expected statistical spread. */
    val beyondSpread: Boolean,
    /** The deviation exceeds [DriftSettings.percentLimit] percent. */
    val beyondPercent: Boolean,
) {
    val flagged: Boolean get() = state == DriftState.BELOW || state == DriftState.ABOVE
}

object CheckSourceHistory {
    /**
     * Weighted mean (weights 1/σ²) of the first [DriftSettings.referenceRuns] runs, each decay-corrected to the first
     * run's time, with `σ = 1/√Σ(1/σᵢ²)`. Null with fewer runs than needed or when the mean is not positive.
     * [points] must be ordered by time.
     */
    fun reference(points: List<CheckPoint>, halfLifeDays: Double?, settings: DriftSettings): CheckReference? {
        val n = settings.referenceRuns.coerceAtLeast(1)
        if (points.size < n) return null
        val used = points.take(n)
        val epoch = used.first().wallMs
        val values = used.map { it.netCps * CheckSourceMath.decayCorrection(halfLifeDays, it.wallMs - epoch) }
        val sigmas = used.map { it.netSigma * CheckSourceMath.decayCorrection(halfLifeDays, it.wallMs - epoch) }
        val weighted = sigmas.all { it > 0.0 && it.isFinite() }
        val mean: Double
        val sigma: Double
        if (weighted) {
            val w = sigmas.map { 1.0 / (it * it) }
            mean = values.indices.sumOf { values[it] * w[it] } / w.sum()
            sigma = 1.0 / sqrt(w.sum())
        } else {
            mean = values.average()
            sigma = sqrt(sigmas.sumOf { it * it }) / n
        }
        return if (mean > 0.0 && mean.isFinite()) CheckReference(epoch, mean, sigma, n) else null
    }

    /** Judges every run of one detector × source history against its reference. */
    fun evaluate(points: List<CheckPoint>, halfLifeDays: Double?, settings: DriftSettings): List<RunEvaluation> {
        val sorted = points.sortedBy { it.wallMs }
        val n = settings.referenceRuns.coerceAtLeast(1)
        val ref = reference(sorted, halfLifeDays, settings)
        return sorted.mapIndexed { i, p ->
            when {
                sorted.size < n -> empty(p, DriftState.NO_REFERENCE)
                ref == null -> empty(p, DriftState.INDETERMINATE)
                i < n -> RunEvaluation(p, DriftState.REFERENCE_RUN, expected(ref, p, halfLifeDays), expectedSigma(ref, p, halfLifeDays), null, null, false, false)
                else -> judge(p, ref, halfLifeDays, settings)
            }
        }
    }

    private fun judge(p: CheckPoint, ref: CheckReference, halfLifeDays: Double?, s: DriftSettings): RunEvaluation {
        val expected = expected(ref, p, halfLifeDays)
        val expectedSigma = expectedSigma(ref, p, halfLifeDays)
        val dev = p.netCps - expected
        val combined = sqrt(p.netSigma * p.netSigma + expectedSigma * expectedSigma)
        val z = if (combined > 0.0) dev / combined else 0.0
        val pct = dev / expected * 100.0
        val beyondSpread = abs(z) > s.sigmaLimit
        val beyondPercent = s.percentLimit > 0.0 && abs(pct) > s.percentLimit
        val state = when {
            !beyondSpread && !beyondPercent -> DriftState.WITHIN_LIMITS
            dev < 0 -> DriftState.BELOW
            else -> DriftState.ABOVE
        }
        return RunEvaluation(p, state, expected, expectedSigma, pct, z, beyondSpread, beyondPercent)
    }

    private fun empty(p: CheckPoint, state: DriftState) = RunEvaluation(p, state, null, null, null, null, false, false)

    private fun expected(ref: CheckReference, p: CheckPoint, halfLifeDays: Double?): Double =
        ref.netCps / CheckSourceMath.decayCorrection(halfLifeDays, p.wallMs - ref.epochWallMs)

    private fun expectedSigma(ref: CheckReference, p: CheckPoint, halfLifeDays: Double?): Double =
        ref.netSigma / CheckSourceMath.decayCorrection(halfLifeDays, p.wallMs - ref.epochWallMs)
}

/** When a check-source reminder is due. */
object CheckSourceReminder {
    /**
     * True when the newest run (any source, any detector) is at least [intervalDays] old, or there is none but a source
     * exists, and the previous reminder was at least [intervalDays] ago.
     */
    fun due(newestRunWallMs: Long?, lastReminderWallMs: Long?, intervalDays: Int, nowWallMs: Long): Boolean {
        val interval = intervalDays.coerceAtLeast(1) * CheckSourceMath.MS_PER_DAY.toLong()
        val lastRunOk = newestRunWallMs == null || nowWallMs - newestRunWallMs >= interval
        val remindedOk = lastReminderWallMs == null || nowWallMs - lastReminderWallMs >= interval
        return lastRunOk && remindedOk
    }
}

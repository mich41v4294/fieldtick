package app.fieldtick.signal

import app.fieldtick.model.Sample
import app.fieldtick.model.Trend
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Trend with the statistic behind it. */
data class TrendState(
    val trend: Trend,
    /** Significance of the change over the lookback, σ (signed). */
    val sigma: Double,
    /** Relative change over the lookback (0.1 = +10 %). */
    val relativeChange: Double,
)

/**
 * RISING / FALLING / STEADY over `trendLookbackMs`, gated by significance.
 *
 * The change `Δ = cps(now) − cps(now − L)` of two boxcar-filtered readings (filter length T) has
 * variance `rate·min(L,T)/T²` per reading — only the counts that entered/left the filter differ — so
 * overlapping readings are handled correctly instead of being treated as independent.
 * Enter at `trendEnterSigma` (and `trendMinRelativeChange`), keep until below `trendExitSigma`, and hold
 * each state for at least `trendMinHoldMs`.
 */
class TrendEstimator(private val config: SignalConfig = SignalConfig()) {
    private class Entry(val t: Long, val cps: Double, val teffS: Double)

    private val history = ArrayDeque<Entry>()
    private var current = Trend.STEADY
    private var changedAt = Long.MIN_VALUE

    var state: TrendState = TrendState(Trend.STEADY, 0.0, 0.0)
        private set

    fun reset() {
        history.clear()
        current = Trend.STEADY
        changedAt = Long.MIN_VALUE
        state = TrendState(Trend.STEADY, 0.0, 0.0)
    }

    fun update(sample: Sample, teffS: Double): TrendState {
        val now = sample.elapsedMs
        history.addLast(Entry(now, sample.cps, teffS))
        val target = now - config.trendLookbackMs
        // Keep exactly one entry at or before the lookback point.
        while (history.size >= 2 && history[1].t <= target) history.removeFirst()
        val ref = history.first()
        if (ref.t > target || !sample.cps.isFinite()) {
            state = TrendState(current, 0.0, 0.0)
            return state
        }
        val lagS = (now - ref.t) / 1000.0
        val varNow = max(sample.cps, Stats.MIN_RATE) * min(lagS, teffS) / (teffS * teffS)
        val varRef = max(ref.cps, Stats.MIN_RATE) * min(lagS, ref.teffS) / (ref.teffS * ref.teffS)
        val delta = sample.cps - ref.cps
        val z = delta / sqrt(varNow + varRef) / max(config.sigmaInflation, 1e-9)
        val rel = delta / max(ref.cps, Stats.MIN_RATE)

        val candidate = when {
            z >= config.trendEnterSigma && rel >= config.trendMinRelativeChange -> Trend.RISING
            z <= -config.trendEnterSigma && rel <= -config.trendMinRelativeChange -> Trend.FALLING
            current == Trend.RISING && z > config.trendExitSigma -> Trend.RISING
            current == Trend.FALLING && z < -config.trendExitSigma -> Trend.FALLING
            else -> Trend.STEADY
        }
        if (candidate != current && (changedAt == Long.MIN_VALUE || now - changedAt >= config.trendMinHoldMs)) {
            current = candidate
            changedAt = now
        }
        state = TrendState(current, z, rel)
        return state
    }
}

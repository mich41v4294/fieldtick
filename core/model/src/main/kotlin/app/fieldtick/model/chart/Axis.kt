package app.fieldtick.model.chart

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

/** Axis helpers shared by the charts: round steps, tick values, log fractions (pure Kotlin; labels stay in the UI). */
object Axis {
    /**
     * Smallest 1, 2, 2.5 or 5 × 10ⁿ that is >= [raw], allowing [tolerance] (relative to the mantissa) above a
     * candidate; 1.0 for a non-positive or non-finite input.
     */
    fun niceStep(raw: Double, tolerance: Double = 1e-9): Double {
        if (!(raw > 0) || !raw.isFinite()) return 1.0
        val base = 10.0.pow(floor(log10(raw)))
        val m = raw / base
        val nice = when {
            m <= 1.0 + tolerance -> 1.0
            m <= 2.0 + tolerance -> 2.0
            m <= 2.5 + tolerance -> 2.5
            m <= 5.0 + tolerance -> 5.0
            else -> 10.0
        }
        return nice * base
    }

    /** Ceiling to 1, 2, 2.5 or 5 × 10ⁿ with no tolerance. */
    fun niceCeil(v: Double): Double = niceStep(v, 0.0)

    /**
     * Round-number ticks (step 1, 2, 5 × 10ⁿ) covering [lo]..[hi] with about [divisions] steps; empty when the range is
     * empty or not finite. A tick up to [hi] + step × [slack] still counts.
     */
    fun niceTicks(lo: Double, hi: Double, divisions: Int, slack: Double = 1e-6): List<Double> {
        if (!lo.isFinite() || !hi.isFinite() || hi <= lo) return emptyList()
        val raw = (hi - lo) / divisions.coerceAtLeast(1)
        val mag = 10.0.pow(floor(log10(raw)))
        val step = doubleArrayOf(1.0, 2.0, 5.0, 10.0).map { it * mag }.first { it >= raw }
        val out = ArrayList<Double>()
        var v = ceil(lo / step) * step
        while (v <= hi + step * slack) {
            out += v
            v += step
        }
        return out
    }

    /** Candidate steps for time ticks in milliseconds: from a minute (session chart) or ten seconds (elevation profile). */
    val TIME_STEPS_MS: DoubleArray = doubleArrayOf(
        60e3, 2 * 60e3, 5 * 60e3, 10 * 60e3, 15 * 60e3, 30 * 60e3, 3_600e3, 2 * 3_600e3, 3 * 3_600e3, 6 * 3_600e3, 12 * 3_600e3, 24 * 3_600e3,
    )
    val TIME_STEPS_FINE_MS: DoubleArray = doubleArrayOf(
        10e3, 30e3, 60e3, 2 * 60e3, 5 * 60e3, 10 * 60e3, 15 * 60e3, 30 * 60e3, 3_600e3, 2 * 3_600e3, 3 * 3_600e3, 6 * 3_600e3, 12 * 3_600e3,
    )

    /**
     * The first of [candidates] that gives at most [count] steps over [spanMs], else the last. With [wholeSteps] the
     * step count is truncated first (4.9 steps count as 4), as the session chart always did.
     */
    fun timeStepMs(spanMs: Double, count: Int, candidates: DoubleArray = TIME_STEPS_MS, wholeSteps: Boolean = false): Double =
        candidates.firstOrNull { (if (wholeSteps) floor(spanMs / it) else spanMs / it) <= count } ?: candidates.last()

    /** Position of [v] between [lo] and [hi] on a log scale (0 at [lo], 1 at [hi]); unclamped, all three must be positive. */
    fun logFraction(v: Double, lo: Double, hi: Double): Double = (log10(v) - log10(lo)) / (log10(hi) - log10(lo))
}

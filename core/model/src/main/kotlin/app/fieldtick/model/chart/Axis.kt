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
        return linearTicks(lo, hi, step, slack)
    }

    /**
     * The multiples of [step] in [lo]..[hi] (the first one at or above [lo]); a tick up to [hi] + [step] × [slack] still
     * counts. Empty for a non-positive or non-finite step or range.
     */
    fun linearTicks(lo: Double, hi: Double, step: Double, slack: Double = 1e-6): List<Double> {
        if (!lo.isFinite() || !hi.isFinite() || !(step > 0) || !step.isFinite() || hi < lo) return emptyList()
        val out = ArrayList<Double>()
        // Each tick is k × step (not a running sum), so 0.1-style steps do not drift: 8 × 0.1 is 0.8, the eighth sum is 0.7999….
        var k = ceil(lo / step)
        val last = hi / step + slack
        while (k <= last) {
            out += k * step
            k += 1.0
        }
        return out
    }

    /** One tick per decade from [lo] up to [hi] (both positive, [lo] a power of ten), as drawn by the log charts. */
    fun logTicks(lo: Double, hi: Double): List<Double> {
        if (!(lo > 0) || !lo.isFinite() || !hi.isFinite()) return emptyList()
        val out = ArrayList<Double>()
        var v = lo
        while (v <= hi * 1.0001) {
            out += v
            v *= 10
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

    /**
     * Time ticks between [from] and [to] (ms), aligned to round minutes or hours of the local clock ([zoneOffsetMs] is
     * the zone's offset from UTC): about [count] of them, [candidates] and [wholeSteps] as in [timeStepMs]. A range that
     * is empty gives just [from].
     */
    fun timeTicks(
        from: Double,
        to: Double,
        count: Int,
        zoneOffsetMs: Double = 0.0,
        candidates: DoubleArray = TIME_STEPS_MS,
        wholeSteps: Boolean = false,
    ): List<Double> {
        if (!(to > from)) return listOf(from)
        val step = timeStepMs(to - from, count, candidates, wholeSteps)
        val out = ArrayList<Double>()
        var t = ceil((from + zoneOffsetMs) / step) * step - zoneOffsetMs
        while (t <= to + 1e-6) {
            out += t
            t += step
        }
        return out
    }

    /** The power of ten at or below [v] (positive): 0.3 gives 0.1, 700 gives 100. */
    fun decadeFloor(v: Double): Double = 10.0.pow(floor(log10(v)))

    /** The power of ten at or above [v] (positive): 0.3 gives 1, 700 gives 1000, 100 gives 100. */
    fun decadeCeil(v: Double): Double = 10.0.pow(ceil(log10(v)))

    /** Position of [v] between [lo] and [hi] on a log scale (0 at [lo], 1 at [hi]); unclamped, all three must be positive. */
    fun logFraction(v: Double, lo: Double, hi: Double): Double = (log10(v) - log10(lo)) / (log10(hi) - log10(lo))

    /** The value at [fraction] (0 at [lo], 1 at [hi]) of a log scale; the inverse of [logFraction], clamped to 0..1. */
    fun logValue(fraction: Double, lo: Double, hi: Double): Double {
        val a = log10(lo)
        return 10.0.pow(a + (log10(hi) - a) * fraction.coerceIn(0.0, 1.0))
    }
}

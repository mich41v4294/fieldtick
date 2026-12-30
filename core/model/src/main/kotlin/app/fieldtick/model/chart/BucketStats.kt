package app.fieldtick.model.chart

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * The bucket of [t] when the axis starts at [from] and every bucket is [width] wide: bucket 0 starts at [from], a value
 * exactly on a bucket edge belongs to the later bucket. Not clamped (a [t] before [from] gives a negative index).
 */
fun bucket(t: Double, from: Double, width: Double): Long = floor((t - from) / width).toLong()

/**
 * Running statistics of one chart bucket: the mean, the lowest and highest edge, the highest value and where it was seen.
 * Samples that are NaN or infinite are ignored, so one bad reading never poisons a bucket. Shared by the live chart,
 * the session dose chart and the elevation profile (each decides what a bucket is and what it draws).
 */
class BucketStats {
    /** Number of samples added (a [weight] counts as that many). */
    var n: Int = 0
        private set

    /** Sum of the samples' values, each times its weight; [mean] divides it by [n]. */
    var sum: Double = 0.0
        private set

    /** Lowest [lo] seen (the bucket's lower edge, e.g. the lowest value minus its error). */
    var lo: Double = Double.POSITIVE_INFINITY
        private set

    /** Highest [hi] seen (the bucket's upper edge). */
    var hi: Double = Double.NEGATIVE_INFINITY
        private set

    /** The highest value seen (not the edge), so a short spike survives averaging. */
    var peak: Double = Double.NEGATIVE_INFINITY
        private set

    /** The [tag] of the first sample that set the [peak] (e.g. its index), -1 when none was tagged. */
    var peakTag: Int = -1
        private set

    /** Number of calls of [add] that were accepted (unweighted), the divisor of [meanTime]. */
    var points: Int = 0
        private set

    private var timeSum = 0.0

    /** The time of the first sample added, [Double.NaN] while empty. */
    var firstTime: Double = Double.NaN
        private set

    val isEmpty: Boolean get() = n == 0
    val mean: Double get() = if (n == 0) Double.NaN else sum / n
    val meanTime: Double get() = if (points == 0) Double.NaN else timeSum / points

    /**
     * Adds a sample of [value] counting [weight] times (for a pre-averaged column: its sample count), spanning
     * [lo]..[hi] (default: just the value), seen at [t] and labelled [tag]. Ignored when [value] is not finite.
     */
    fun add(value: Double, weight: Int = 1, lo: Double = value, hi: Double = value, t: Double = 0.0, tag: Int = -1) {
        if (!value.isFinite()) return
        if (points == 0) firstTime = t
        points++
        n += weight
        sum += value * weight
        timeSum += t
        this.lo = min(this.lo, lo)
        this.hi = max(this.hi, hi)
        if (value > peak) {
            peak = value
            peakTag = tag
        }
    }

    /** Back to empty, ready for the next bucket. */
    fun clear() {
        n = 0; sum = 0.0; points = 0; timeSum = 0.0; firstTime = Double.NaN
        lo = Double.POSITIVE_INFINITY; hi = Double.NEGATIVE_INFINITY; peak = Double.NEGATIVE_INFINITY; peakTag = -1
    }
}

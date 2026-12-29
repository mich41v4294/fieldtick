package app.fieldtick.live

import app.fieldtick.model.chart.Axis
import app.fieldtick.model.chart.BucketStats
import app.fieldtick.model.chart.bucket
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

/** One drawable chart point after windowing and downsampling. Values in the chart's metric. */
data class ChartPoint(
    val wallMs: Long,
    val value: Double,
    /** Lower/upper edge of the ±1σ band. */
    val lo: Double,
    val hi: Double,
    /** Highest raw value merged into this point (drives level colouring of the segment). */
    val peak: Double,
)

/** A gap-free run of points; the chart never draws a line across a gap. */
typealias ChartRun = List<ChartPoint>

/** Pure chart maths: windowing, gap splitting, min/max downsampling, scales and ticks. */
object ChartMath {

    /** A pause longer than this (or than 4× the typical interval) breaks the line. */
    const val DEFAULT_GAP_MS = 5_000L

    /**
     * Select points in [fromMs, toMs], split at gaps, and downsample each run so the whole
     * window has at most [buckets] points (≈ 1 per pixel column). Each bucket keeps the mean
     * value, the widest σ band and the peak, so short spikes survive downsampling.
     */
    fun prepare(
        history: List<HistoryPoint>,
        fromMs: Long,
        toMs: Long,
        buckets: Int,
        value: (HistoryPoint) -> Double,
        errPct: (HistoryPoint) -> Double,
        gapMs: Long = DEFAULT_GAP_MS,
    ): List<ChartRun> {
        if (history.isEmpty() || buckets <= 0 || toMs <= fromMs) return emptyList()
        // History is oldest-first: binary-search the window start.
        var start = lowerBound(history, fromMs)
        if (start > 0) start-- // keep one point left of the window so the line reaches the edge
        val bucketMs = (toMs - fromMs).toDouble() / buckets
        val runs = ArrayList<ChartRun>()
        var run = ArrayList<ChartPoint>()
        var prevMs = Long.MIN_VALUE
        // Accumulator for the current bucket.
        var bIndex = Long.MIN_VALUE
        val stats = BucketStats()
        fun flush() {
            if (!stats.isEmpty) run.add(ChartPoint(stats.meanTime.toLong(), stats.mean, stats.lo, stats.hi, stats.peak))
            stats.clear()
        }
        for (i in start until history.size) {
            val p = history[i]
            if (p.wallMs > toMs) break
            val v = value(p)
            if (!v.isFinite()) continue
            if (prevMs != Long.MIN_VALUE && p.wallMs - prevMs > gapMs) {
                flush()
                if (run.isNotEmpty()) runs.add(run)
                run = ArrayList()
                bIndex = Long.MIN_VALUE
            }
            prevMs = p.wallMs
            val idx = bucket(p.wallMs.toDouble(), fromMs.toDouble(), bucketMs)
            if (idx != bIndex) { flush(); bIndex = idx }
            val ep = errPct(p)
            val e = if (ep.isFinite()) v * ep.coerceAtLeast(0.0) / 100.0 else 0.0
            stats.add(v, lo = v - e, hi = v + e, t = p.wallMs.toDouble())
        }
        flush()
        if (run.isNotEmpty()) runs.add(run)
        return runs
    }

    private fun lowerBound(h: List<HistoryPoint>, t: Long): Int {
        var lo = 0; var hi = h.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (h[mid].wallMs < t) lo = mid + 1 else hi = mid
        }
        return lo
    }

    /** Smallest positive value worth showing on a log axis for this metric. */
    fun logFloor(minPositive: Double): Double = if (minPositive > 0) 10.0.pow(floor(log10(minPositive))) else 0.01

    /**
     * Vertical scale. Linear starts at 0 (counts are never negative, and a zero baseline keeps
     * "×3" visually ×3); log spans whole decades.
     */
    data class Scale(val min: Double, val max: Double, val log: Boolean, val step: Double = (max - min) / 4) {
        /** 0 at the bottom, 1 at the top; clamped. */
        fun fraction(v: Double): Float {
            val f = if (log) {
                Axis.logFraction(v.coerceAtLeast(min), min, max)
            } else (v - min) / (max - min)
            return f.coerceIn(0.0, 1.0).toFloat()
        }

        fun contains(v: Double) = v >= min && v <= max
    }

    /**
     * Build a scale for the visible data: [dataMax] is the largest band edge, [extra] are values
     * that should stay visible if they are close (background line).
     */
    fun scale(dataMin: Double, dataMax: Double, log: Boolean, extra: List<Double> = emptyList()): Scale {
        val hiRaw = (listOf(dataMax) + extra).filter { it.isFinite() }.maxOrNull() ?: 1.0
        return if (log) {
            val positiveMin = (listOf(dataMin) + extra).filter { it > 0 && it.isFinite() }.minOrNull() ?: 0.01
            val lo = logFloor(positiveMin)
            var hi = 10.0.pow(ceil(log10(hiRaw.coerceAtLeast(lo * 10))))
            if (hi <= lo) hi = lo * 10
            Scale(lo, hi, true)
        } else {
            val step = Axis.niceStep(hiRaw * 1.08 / 4)
            val top = ceil(hiRaw * 1.08 / step - 1e-9).coerceAtLeast(1.0) * step
            Scale(0.0, top, false, step)
        }
    }

    /** Axis label for a tick: as many decimals as the step needs, "0" for zero. */
    fun tickLabel(v: Double, scale: Scale, locale: java.util.Locale = java.util.Locale.getDefault()): String {
        if (v == 0.0) return "0"
        val step = if (scale.log) v else scale.step
        var decimals = (-floor(log10(step))).toInt()
        // 0.25 / 2.5-style steps need one more digit (25, 250 do not).
        val mant = step / 10.0.pow(floor(log10(step)))
        if (kotlin.math.abs(mant - 2.5) < 1e-6) decimals += 1
        decimals = decimals.coerceAtLeast(0)
        return String.format(locale, "%.${decimals}f", v)
    }

    /** Gridline values: 4 equal steps on linear, every decade on log. */
    fun ticks(scale: Scale): List<Double> =
        if (scale.log) Axis.logTicks(scale.min, scale.max) else Axis.linearTicks(scale.min, scale.max, scale.step)
}

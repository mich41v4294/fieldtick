package app.fieldtick.sessions.chart

import app.fieldtick.data.db.ChartPoint
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** One drawable column of the min/avg/max envelope. */
data class EnvelopePoint(val tMs: Long, val min: Double, val avg: Double, val max: Double, val n: Int)

/**
 * Pure helpers that turn SQL-downsampled [ChartPoint]s into what the chart draws: pixel-column
 * merging, gap splitting (no line across a link outage), axis ranges and ticks.
 */
object ChartEnvelope {

    /** Converts SQL buckets (dose rate or cps), dropping non-finite rows, sorted by time. */
    fun fromChartPoints(points: List<ChartPoint>, cps: Boolean = false): List<EnvelopePoint> = points
        .asSequence()
        .map {
            if (cps) EnvelopePoint(it.wallMs, it.cpsMin, it.cpsAvg, it.cpsMax, it.n)
            else EnvelopePoint(it.wallMs, it.doseMin, it.doseAvg, it.doseMax, it.n)
        }
        .filter { it.min.isFinite() && it.avg.isFinite() && it.max.isFinite() && it.n > 0 }
        .sortedBy { it.tMs }
        .toList()

    /**
     * Merges points into at most [columns] equal time columns over [fromMs, toMs]: min of mins,
     * max of maxes, average weighted by sample count. Empty columns are omitted (they are gaps).
     */
    fun downsample(points: List<EnvelopePoint>, columns: Int, fromMs: Long, toMs: Long): List<EnvelopePoint> {
        if (points.isEmpty() || columns <= 0) return emptyList()
        if (points.size <= columns || toMs <= fromMs) return points
        val span = (toMs - fromMs).toDouble()
        val out = ArrayList<EnvelopePoint>(columns)
        var col = -1
        var t = 0L
        var mn = 0.0
        var mx = 0.0
        var sum = 0.0
        var n = 0
        fun emit() {
            if (col >= 0 && n > 0) out += EnvelopePoint(t, mn, sum / n, mx, n)
        }
        for (p in points) {
            val c = (((p.tMs - fromMs) / span) * columns).toInt().coerceIn(0, columns - 1)
            if (c != col) {
                emit()
                col = c; t = p.tMs; mn = p.min; mx = p.max; sum = 0.0; n = 0
            }
            mn = min(mn, p.min)
            mx = max(mx, p.max)
            sum += p.avg * p.n
            n += p.n
        }
        emit()
        return out
    }

    /** Typical spacing between consecutive points (median), ms; 0 for < 2 points. */
    fun typicalStepMs(points: List<EnvelopePoint>): Long {
        if (points.size < 2) return 0
        val d = LongArray(points.size - 1) { points[it + 1].tMs - points[it].tMs }
        d.sort()
        return d[d.size / 2]
    }

    /**
     * Splits into continuous runs wherever two neighbours are more than [gapFactor]× the typical
     * spacing apart (and at least [minGapMs]), so outages are not bridged by a line.
     */
    fun segments(points: List<EnvelopePoint>, gapFactor: Double = 2.5, minGapMs: Long = 15_000): List<List<EnvelopePoint>> {
        if (points.isEmpty()) return emptyList()
        val gap = max((typicalStepMs(points) * gapFactor).toLong(), minGapMs)
        val out = ArrayList<List<EnvelopePoint>>()
        var cur = ArrayList<EnvelopePoint>()
        var prev: EnvelopePoint? = null
        for (p in points) {
            if (prev != null && p.tMs - prev.tMs > gap) {
                out += cur
                cur = ArrayList()
            }
            cur += p
            prev = p
        }
        out += cur
        return out
    }

    /** Linear Y axis: 0 → a "nice" ceiling above the data and [include] (e.g. background), never 0. */
    fun linearRange(points: List<EnvelopePoint>, vararg include: Double?): Pair<Double, Double> {
        var hi = points.maxOfOrNull { it.max } ?: 0.0
        for (v in include) if (v != null && v.isFinite()) hi = max(hi, v)
        if (hi <= 0) hi = 0.1
        return 0.0 to niceCeil(hi * 1.08)
    }

    /** Log Y axis bounds (decades) covering the data, at least one decade. */
    fun logRange(points: List<EnvelopePoint>, vararg include: Double?): Pair<Double, Double> {
        val vals = points.flatMap { listOf(it.min, it.max) }.filter { it > 0 } +
            include.filterNotNull().filter { it > 0 && it.isFinite() }
        if (vals.isEmpty()) return 0.01 to 1.0
        val lo = 10.0.pow(floor(log10(vals.min())))
        var hi = 10.0.pow(ceil(log10(vals.max())))
        if (hi <= lo) hi = lo * 10
        return lo to hi
    }

    /** 1, 2, 2.5, 5 × 10ⁿ ceiling. */
    fun niceCeil(v: Double): Double {
        if (v <= 0 || !v.isFinite()) return 1.0
        val e = 10.0.pow(floor(log10(v)))
        val f = v / e
        val n = when {
            f <= 1.0 -> 1.0
            f <= 2.0 -> 2.0
            f <= 2.5 -> 2.5
            f <= 5.0 -> 5.0
            else -> 10.0
        }
        return n * e
    }

    /** Up to ~[count] evenly spaced nice ticks in [0, max]. */
    fun linearTicks(max: Double, count: Int = 4): List<Double> {
        if (max <= 0 || !max.isFinite()) return listOf(0.0)
        val step = niceCeil(max / count)
        val out = ArrayList<Double>()
        var v = 0.0
        while (v <= max * 1.0001) {
            out += v
            v += step
        }
        return out
    }

    /** Decade ticks between [lo] and [hi]. */
    fun logTicks(lo: Double, hi: Double): List<Double> {
        val out = ArrayList<Double>()
        var v = lo
        while (v <= hi * 1.0001) {
            out += v
            v *= 10
        }
        return out
    }

    /** Time ticks (aligned to round minutes/hours) between [fromMs] and [toMs], about [count]. */
    fun timeTicks(fromMs: Long, toMs: Long, count: Int = 4, zoneOffsetMs: Long = 0): List<Long> {
        if (toMs <= fromMs) return listOf(fromMs)
        val span = toMs - fromMs
        val candidates = longArrayOf(
            60_000, 2 * 60_000, 5 * 60_000, 10 * 60_000, 15 * 60_000, 30 * 60_000,
            3_600_000, 2 * 3_600_000, 3 * 3_600_000, 6 * 3_600_000, 12 * 3_600_000, 24 * 3_600_000,
        )
        val step = candidates.firstOrNull { span / it <= count } ?: candidates.last()
        val first = ((fromMs + zoneOffsetMs + step - 1) / step) * step - zoneOffsetMs
        val out = ArrayList<Long>()
        var t = first
        while (t <= toMs) {
            out += t
            t += step
        }
        return out
    }

    /** The point closest in time to [tMs] (for scrubbing), or null. */
    fun nearest(points: List<EnvelopePoint>, tMs: Long): EnvelopePoint? {
        if (points.isEmpty()) return null
        var lo = 0
        var hi = points.size - 1
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (points[mid].tMs < tMs) lo = mid + 1 else hi = mid
        }
        val a = points[lo]
        val b = points.getOrNull(lo - 1) ?: return a
        return if (kotlin.math.abs(a.tMs - tMs) <= kotlin.math.abs(b.tMs - tMs)) a else b
    }

    /** The hottest column (max of maxes). */
    fun peak(points: List<EnvelopePoint>): EnvelopePoint? = points.maxByOrNull { it.max }
}

package app.fieldtick.wear.logic

import kotlin.math.max
import kotlin.math.min

/** One sparkline sample. [tMs] is monotonic (elapsedRealtime). */
data class SparkPoint(val tMs: Long, val doseRate: Float, val cps: Float)

/**
 * Fixed-capacity ring buffer of received frames for the watch sparkline. Not thread-safe by
 * itself: callers synchronise (see LiveStore).
 */
class SparklineBuffer(val capacity: Int = 720) {
    init {
        require(capacity > 0)
    }

    private val t = LongArray(capacity)
    private val dose = FloatArray(capacity)
    private val cps = FloatArray(capacity)
    private var head = 0 // next write slot
    var size = 0
        private set

    /** Adds a sample; samples older than the newest one are ignored (out-of-order delivery). */
    fun add(tMs: Long, doseRate: Float, cpsValue: Float) {
        if (size > 0 && tMs < t[(head - 1 + capacity) % capacity]) return
        t[head] = tMs
        dose[head] = doseRate
        cps[head] = cpsValue
        head = (head + 1) % capacity
        if (size < capacity) size++
    }

    fun clear() {
        head = 0
        size = 0
    }

    /** Samples with `t >= fromMs`, oldest first. */
    fun since(fromMs: Long): List<SparkPoint> {
        val out = ArrayList<SparkPoint>(min(size, 512))
        for (i in 0 until size) {
            val idx = (head - size + i + capacity) % capacity
            val ti = t[idx]
            if (ti >= fromMs) out += SparkPoint(ti, dose[idx], cps[idx])
        }
        return out
    }

    /** Samples with `nowMs - windowMs <= t <= nowMs`, oldest first. */
    fun window(nowMs: Long, windowMs: Long): List<SparkPoint> {
        val from = nowMs - windowMs
        val out = ArrayList<SparkPoint>(min(size, 512))
        for (i in 0 until size) {
            val idx = (head - size + i + capacity) % capacity
            val ti = t[idx]
            if (ti in from..nowMs) out += SparkPoint(ti, dose[idx], cps[idx])
        }
        return out
    }
}

/** Y-axis range for a sparkline, with a minimum span so counting noise doesn't look dramatic. */
data class SparkRange(val lo: Float, val hi: Float) {
    fun normalise(v: Float): Float = if (hi <= lo) 0.5f else ((v - lo) / (hi - lo)).coerceIn(0f, 1f)

    companion object {
        /**
         * Smallest span of the LIVE sparkline, relative to the mean: 100 %. Counting noise at background (±10–20 %)
         * then fills a small band instead of the whole height, so it doesn't look like waves; a real ×2 rise still
         * uses most of it.
         */
        const val LIVE_MIN_REL_SPAN = 1.0f

        /**
         * @param minAbsSpan smallest allowed hi-lo in value units
         * @param minRelSpan smallest allowed hi-lo relative to the mean (e.g. 0.3 = 30 %)
         * @param baseline optional value (e.g. background) that should be visible on the chart
         */
        fun of(values: List<Float>, minAbsSpan: Float, minRelSpan: Float, baseline: Float? = null): SparkRange? {
            val finite = values.filter { it.isFinite() }
            if (finite.isEmpty()) return null
            var lo = finite.min()
            var hi = finite.max()
            if (baseline != null && baseline.isFinite() && baseline > 0f) {
                lo = min(lo, baseline)
                hi = max(hi, baseline)
            }
            val mean = finite.average().toFloat()
            val wanted = max(minAbsSpan, kotlin.math.abs(mean) * minRelSpan)
            if (hi - lo < wanted) {
                val mid = (hi + lo) / 2f
                lo = mid - wanted / 2f
                hi = mid + wanted / 2f
            }
            if (lo < 0f && finite.all { it >= 0f }) {
                hi -= lo
                lo = 0f
            }
            return SparkRange(lo, hi)
        }
    }
}

/** Sparkline window choices cycled by the crown/bezel on the LIVE page. */
enum class SparkWindow(val ms: Long) {
    S30(30_000), S60(60_000), M5(300_000);

    fun next(): SparkWindow = entries[(ordinal + 1).coerceAtMost(entries.lastIndex)]
    fun previous(): SparkWindow = entries[(ordinal - 1).coerceAtLeast(0)]

    companion object {
        val DEFAULT = S60
        fun fromOrdinal(i: Int): SparkWindow = entries.getOrElse(i) { DEFAULT }
    }
}

/** Splits samples into continuous runs, breaking where consecutive samples are > [gapMs] apart. */
/** Splits a segment at points whose [value] is unknown (NaN dose): they break the line instead of drawing nowhere. */
fun List<SparkPoint>.finiteRuns(value: (SparkPoint) -> Float): List<List<SparkPoint>> {
    val out = ArrayList<List<SparkPoint>>()
    var cur = ArrayList<SparkPoint>()
    for (p in this) {
        if (value(p).isFinite()) {
            cur += p
        } else if (cur.isNotEmpty()) {
            out += cur
            cur = ArrayList()
        }
    }
    if (cur.isNotEmpty()) out += cur
    return out
}

fun List<SparkPoint>.segments(gapMs: Long): List<List<SparkPoint>> {
    if (isEmpty()) return emptyList()
    val out = ArrayList<List<SparkPoint>>()
    var cur = ArrayList<SparkPoint>()
    for (p in this) {
        if (cur.isNotEmpty() && p.tMs - cur.last().tMs > gapMs) {
            out += cur
            cur = ArrayList()
        }
        cur += p
    }
    out += cur
    return out
}

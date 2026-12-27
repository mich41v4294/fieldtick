package app.fieldtick.data.doselog

import app.fieldtick.data.SessionMath
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Where a session's dose figure comes from. */
enum class DoseSource {
    /** The detector's own accumulated-dose counter (counts through link outages). */
    DEVICE,

    /** Integrated from the recorded dose-rate samples (gaps in the data contribute nothing). */
    INTEGRATED,
}

/** One dose-rate reading, as far as the dose log cares. */
data class DoseSample(val wallMs: Long, val elapsedMs: Long, val rateMicroSvH: Double)

/** One reading of the detector's accumulated-dose counter, µSv. */
data class CounterReading(val wallMs: Long, val microSv: Double)

/**
 * Cumulative dose over wall-clock time (non-decreasing). Between two points the dose is assumed to grow linearly; a
 * data gap is two points with the same value, so it is flat.
 */
class DoseCurve(val wallMs: LongArray, val cumMicroSv: DoubleArray) {
    init {
        require(wallMs.size == cumMicroSv.size) { "size mismatch" }
    }

    val total: Double get() = if (cumMicroSv.isEmpty()) 0.0 else cumMicroSv.last()
    val isEmpty: Boolean get() = wallMs.size < 2

    /** Cumulative dose at [t] (clamped to the first/last point). */
    fun valueAt(t: Long): Double {
        if (wallMs.isEmpty()) return 0.0
        if (t <= wallMs.first()) return cumMicroSv.first()
        if (t >= wallMs.last()) return cumMicroSv.last()
        var lo = 0
        var hi = wallMs.size - 1
        while (hi - lo > 1) {
            val mid = (lo + hi) ushr 1
            if (wallMs[mid] <= t) lo = mid else hi = mid
        }
        val span = wallMs[hi] - wallMs[lo]
        if (span <= 0) return cumMicroSv[hi]
        return cumMicroSv[lo] + (cumMicroSv[hi] - cumMicroSv[lo]) * (t - wallMs[lo]).toDouble() / span
    }
}

/** Result of reading the detector counter over one session. */
data class CounterResult(
    val microSv: Double,
    /** Counter resets or wraparounds seen (a drop in the counter). */
    val resets: Int,
    val firstWallMs: Long,
    val lastWallMs: Long,
    /** Cumulative counter dose at each reading (for the day split). */
    val curve: DoseCurve,
)

object DoseMath {
    /** Same gap rule as the live recorder: readings further apart than this are not integrated. */
    const val DEFAULT_MAX_GAP_MS = 10_000L

    /** Event kind the survey engine writes with the detector counter (payload `{"uSv":1.23}`). */
    const val DEVICE_DOSE_EVENT = "device_dose"

    /**
     * Dose curve from dose-rate samples by the trapezoid rule, with the recorder's gap handling ([SessionMath]):
     * variable intervals are weighted by their length, intervals ≤ 0 or longer than [maxGapMs] and non-finite
     * rates add nothing.
     */
    fun curve(samples: List<DoseSample>, maxGapMs: Long = DEFAULT_MAX_GAP_MS): DoseCurve {
        val s = samples.sortedBy { it.wallMs }
        if (s.isEmpty()) return DoseCurve(LongArray(0), DoubleArray(0))
        val t = LongArray(s.size)
        val c = DoubleArray(s.size)
        t[0] = s[0].wallMs
        for (i in 1 until s.size) {
            val p = s[i - 1]
            val q = s[i]
            val d = SessionMath.doseIncrement(p.elapsedMs, p.wallMs, p.rateMicroSvH, q.elapsedMs, q.wallMs, q.rateMicroSvH, maxGapMs)
            t[i] = q.wallMs
            c[i] = c[i - 1] + if (d.isFinite() && d > 0) d else 0.0
        }
        return DoseCurve(t, c)
    }

    /**
     * Dose over a session from the detector counter: the sum of the increases between consecutive readings.
     * A decrease is a reset (the dose since the reset is the new value, so that value is added) or, when
     * [wrapAtMicroSv] is given and the counter fell from near the top of its range to near zero, a wraparound
     * (the dose is `new + wrap - old`). Non-finite or negative readings are ignored. Null with fewer than two usable
     * readings (nothing to subtract).
     */
    fun counter(readings: List<CounterReading>, wrapAtMicroSv: Double? = null): CounterResult? {
        val r = readings.filter { it.microSv.isFinite() && it.microSv >= 0.0 }.sortedBy { it.wallMs }
        if (r.size < 2) return null
        val t = LongArray(r.size)
        val c = DoubleArray(r.size)
        t[0] = r[0].wallMs
        var resets = 0
        for (i in 1 until r.size) {
            val a = r[i - 1].microSv
            val b = r[i].microSv
            val inc = when {
                b >= a -> b - a
                wrapAtMicroSv != null && wrapAtMicroSv > 0 && a > wrapAtMicroSv * 0.75 && b < wrapAtMicroSv * 0.25 -> {
                    resets++
                    b + wrapAtMicroSv - a
                }
                else -> {
                    resets++
                    b
                }
            }
            t[i] = r[i].wallMs
            c[i] = c[i - 1] + inc
        }
        return CounterResult(c.last(), resets, r.first().wallMs, r.last().wallMs, DoseCurve(t, c))
    }

    /** `{"uSv":1.23}`; built by hand so it works off-device. */
    fun counterPayload(microSv: Double): String = "{\"uSv\":${if (microSv.isFinite()) microSv else 0.0}}"

    /** Reads an event payload written with [counterPayload]; null when malformed or not a finite non-negative number. */
    fun parseCounterPayload(payload: String): Double? = try {
        JSONObject(payload).optDouble("uSv", Double.NaN).takeIf { it.isFinite() && it >= 0.0 }
    } catch (_: Exception) {
        null
    }

    /**
     * The counter is preferred when it covers (nearly) the whole session: its readings span at least 80 % of the
     * session, or all but two minutes of it. Otherwise (the counter arrived late, or not at all) the integrated value is used.
     */
    fun counterCoversSession(c: CounterResult, startMs: Long, endMs: Long): Boolean {
        val duration = (endMs - startMs).coerceAtLeast(0)
        val span = c.lastWallMs - c.firstWallMs
        return span >= duration * 0.8 || span >= duration - 120_000L
    }

    /**
     * Splits [totalMicroSv] of a session running [startMs]..[endMs] over local calendar days in [zone]. Each day's
     * share follows [shape] (a dose curve of the session) where there is one, else the time spent in the day, so a
     * session across midnight, a DST change or a time-zone move is attributed to the days it was actually in.
     * Days are real local days (23 or 25 hours on a DST change).
     */
    fun splitByDay(totalMicroSv: Double, startMs: Long, endMs: Long, zone: ZoneId, shape: DoseCurve?): Map<LocalDate, Double> {
        if (!totalMicroSv.isFinite() || totalMicroSv <= 0.0) return emptyMap()
        val first = Instant.ofEpochMilli(startMs).atZone(zone).toLocalDate()
        val last = Instant.ofEpochMilli(maxOf(startMs, endMs)).atZone(zone).toLocalDate()
        if (first == last) return mapOf(first to totalMicroSv)
        val useShape = shape != null && !shape.isEmpty && shape.total > 0.0
        val out = LinkedHashMap<LocalDate, Double>()
        var day = first
        val end = maxOf(startMs, endMs)
        val span = (end - startMs).toDouble()
        while (!day.isAfter(last)) {
            val from = maxOf(startMs, day.atStartOfDay(zone).toInstant().toEpochMilli())
            val to = minOf(end, day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli())
            val share = when {
                useShape -> (shape!!.valueAt(to) - shape.valueAt(from)) / shape.total
                span > 0 -> (to - from).toDouble() / span
                else -> 0.0
            }
            if (share > 0.0) out[day] = totalMicroSv * share
            day = day.plusDays(1)
        }
        return out
    }
}

package app.fieldtick.engine

import app.fieldtick.model.AlarmLevel
import app.fieldtick.signal.SignalSnapshot
import kotlin.math.sqrt

/**
 * Chart history: snapshots aggregated into [bucketMs] buckets (mean cps with its σ, max cps, mean dose
 * rate, last ratio/σ, worst alarm level), keeping the most recent [maxBuckets] (30 min at 1 s).
 * Not thread-safe (engine thread only).
 */
class HistoryBuffer(private val bucketMs: Long = 1_000, private val maxBuckets: Int = 1_800) {
    private class Acc(val index: Long) {
        var n = 0
        var elapsed = 0L
        var wall = 0L
        var sumCps = 0.0
        var sumVar = 0.0
        var maxCps = 0.0
        var sumDose = 0.0
        /** Samples with a known (finite) dose rate; an unknown dose is left out of the mean, not counted as 0. */
        var nDose = 0
        var ratio: Double? = null
        var sigma: Double? = null
        var alarm = AlarmLevel.NONE
    }

    private val done = ArrayDeque<HistoryPoint>()
    private var cur: Acc? = null
    private var cachedPoints: List<HistoryPoint>? = null

    fun clear() {
        done.clear()
        cur = null
        cachedPoints = null
    }

    fun add(s: SignalSnapshot, alarm: AlarmLevel) {
        val idx = Math.floorDiv(s.elapsedMs, bucketMs)
        val c = cur
        if (c == null || idx != c.index) {
            if (c != null) push(c)
            cur = Acc(idx)
        }
        val a = cur!!
        a.n++
        a.elapsed = s.elapsedMs
        a.wall = s.wallMs
        a.sumCps += s.cps
        a.sumVar += s.cpsSigma * s.cpsSigma
        if (s.cps > a.maxCps) a.maxCps = s.cps
        if (s.doseRateMicroSvH.isFinite()) {
            a.sumDose += s.doseRateMicroSvH
            a.nDose++
        }
        a.ratio = s.ratio
        a.sigma = s.sigma
        if (alarm > a.alarm) a.alarm = alarm
        cachedPoints = null
    }

    private fun push(a: Acc) {
        done.addLast(a.toPoint())
        while (done.size >= maxBuckets) done.removeFirst()
    }

    private fun Acc.toPoint() = HistoryPoint(
        elapsedMs = elapsed,
        wallMs = wall,
        cps = sumCps / n,
        // Device readings within a second are strongly correlated (filtered); use the mean σ, not σ/√n.
        cpsSigma = sqrt(sumVar / n),
        maxCps = maxCps,
        doseRateMicroSvH = if (nDose > 0) sumDose / nDose else Double.NaN,
        ratio = ratio,
        sigma = sigma,
        alarm = alarm,
    )

    /** Oldest first, including the bucket in progress. */
    fun points(): List<HistoryPoint> {
        cachedPoints?.let { return it }
        val out = ArrayList<HistoryPoint>(done.size + 1)
        out.addAll(done)
        cur?.let { out.add(it.toPoint()) }
        cachedPoints = out
        return out
    }
}

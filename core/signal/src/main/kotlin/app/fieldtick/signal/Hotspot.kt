package app.fieldtick.signal

import app.fieldtick.model.Sample
import kotlin.math.max
import kotlin.math.min

/** Rate and counting time of the short-window statistic. */
data class WindowStatistic(
    /** Mean device count rate over the window, cps. */
    val cps: Double,
    /** Effective counting time behind [cps], seconds. */
    val countingTimeS: Double,
    /** Number of samples averaged. */
    val samples: Int,
)

/**
 * Builds the short sliding-window statistic from device-filtered samples.
 *
 * Device readings are already averages over an effective time `T` (from their error %), i.e. each sample
 * covers the interval `[t − T, t]`, and consecutive samples share counts. The window therefore:
 * - averages the newest sample with earlier samples from the last `max(0, W − T)` only (so the covered time
 *   is ≈ W; when the device filter is already longer than W the newest sample alone is used);
 * - skips earlier samples whose interval lies inside the newest one (a filter that just restarted and is
 *   growing — averaging those would double-weight the counts that made the device restart);
 * - computes the counting time of the average exactly for boxcar intervals:
 *   `1/T' = (1/n²)·ΣᵢΣⱼ overlap(i,j)/(Tᵢ·Tⱼ)` — never the naive sum, which would be over-confident.
 */
class SlidingWindow(private val windowMs: Long) {
    private class Entry(val t: Long, val cps: Double, val teffS: Double) {
        val startMs: Double get() = t - teffS * 1000.0
    }

    private val entries = ArrayDeque<Entry>()

    fun add(sample: Sample, teffS: Double) {
        entries.addLast(Entry(sample.elapsedMs, sample.cps, teffS))
        while (entries.isNotEmpty() && entries.first().t < sample.elapsedMs - windowMs) entries.removeFirst()
    }

    fun clear() = entries.clear()

    /** Statistic for the newest sample. */
    fun statistic(): WindowStatistic? {
        val last = entries.lastOrNull() ?: return null
        val spanMs = max(0.0, windowMs - last.teffS * 1000.0)
        val used = ArrayList<Entry>(8)
        used += last
        for (i in entries.size - 2 downTo 0) {
            val e = entries[i]
            if (e.t < last.t - spanMs) break
            if (e.startMs >= last.startMs - 1.0) continue // contained in the newest interval
            used += e
        }
        var sum = 0.0
        var v = 0.0
        for (a in used) {
            sum += a.cps
            for (b in used) {
                val overlapMs = min(a.t.toDouble(), b.t.toDouble()) - max(a.startMs, b.startMs)
                if (overlapMs > 0) v += overlapMs / 1000.0 / (a.teffS * b.teffS)
            }
        }
        val n = used.size
        v /= (n.toDouble() * n)
        val t = if (v > 0) 1.0 / v else last.teffS
        return WindowStatistic(sum / n, t, n)
    }
}

/** Peak values seen inside a hotspot. */
data class HotspotPeak(
    val elapsedMs: Long,
    val cps: Double,
    val doseRateMicroSvH: Double,
    val sigma: Double,
    /** cps / background at the peak. */
    val ratio: Double,
)

enum class HotspotEventType { ENTERED, EXITED }

/** Emitted once when a hotspot starts and once when it ends. */
data class HotspotEvent(
    val type: HotspotEventType,
    val elapsedMs: Long,
    /** Peak so far (on ENTERED: the triggering sample). */
    val peak: HotspotPeak,
    /** Time since the hotspot started (0 on ENTERED). */
    val durationMs: Long,
)

/** Current hotspot detector state. */
data class HotspotState(
    val active: Boolean,
    /** Short-window significance in σ above background; null when background is unknown. */
    val sigma: Double?,
    /** Short-window mean cps. */
    val windowCps: Double,
    val startedAtMs: Long?,
    val peak: HotspotPeak?,
) {
    companion object {
        val IDLE = HotspotState(false, null, 0.0, null, null)
    }
}

data class HotspotUpdate(val state: HotspotState, val event: HotspotEvent?)

/**
 * Significance-based anomaly detector.
 *
 * Enters when the short-window significance reaches [thresholdSigma] (default 4σ from `AlarmConfig`) on
 * `hotspotConfirmSamples` consecutive samples,
 * leaves when it has stayed below `hotspotExitSigma` for `hotspotExitHoldMs`, and cannot re-enter
 * during `hotspotRefractoryMs` after leaving. Tracks the peak while inside.
 */
class HotspotDetector(
    private val config: SignalConfig = SignalConfig(),
    thresholdSigma: Double = 4.0,
) {
    /**
     * Entry threshold in σ. May be changed at any time (settings). Values that are not finite or below
     * [MIN_THRESHOLD_SIGMA] (which would make background itself a permanent "hotspot") fall back to 4σ.
     */
    var thresholdSigma: Double = sanitize(thresholdSigma)
        set(value) {
            field = sanitize(value)
        }

    private val window = SlidingWindow(config.hotspotWindowMs)
    private var active = false
    private var startedAt = 0L
    private var peak: HotspotPeak? = null
    private var belowSince: Long? = null
    private var refractoryUntil = Long.MIN_VALUE
    private var aboveCount = 0

    var state: HotspotState = HotspotState.IDLE
        private set

    /**
     * Leave an active hotspot now (e.g. the stream was interrupted) and return its EXITED event, or null if
     * none was active. [elapsedMs] is the time of the last sample seen inside it.
     */
    fun forceExit(elapsedMs: Long): HotspotEvent? = if (active) exit(elapsedMs) else null

    /** Clears all short-term state (does not emit an event; call [forceExit] first if one is needed). */
    fun reset() {
        window.clear()
        active = false
        peak = null
        belowSince = null
        refractoryUntil = Long.MIN_VALUE
        aboveCount = 0
        state = HotspotState.IDLE
    }

    /** Feed one sample with its effective counting time and the background in force. */
    fun update(sample: Sample, teffS: Double, background: BackgroundEstimate): HotspotUpdate {
        window.add(sample, teffS)
        val now = sample.elapsedMs
        val stat = window.statistic()
        if (!background.isKnown || stat == null) {
            val ev = if (active) exit(now) else null
            state = HotspotState(false, null, stat?.cps ?: sample.cps, null, null)
            return HotspotUpdate(state, ev)
        }
        val z = Stats.significance(stat.cps, stat.countingTimeS, background.cps, background.cpsSigma, config.sigmaInflation)
        var event: HotspotEvent? = null
        if (!active) {
            aboveCount = if (z >= thresholdSigma) aboveCount + 1 else 0
            if (aboveCount >= config.hotspotConfirmSamples && now >= refractoryUntil) {
                active = true
                startedAt = now
                belowSince = null
                peak = HotspotPeak(now, sample.cps, sample.doseRateMicroSvH, z, sample.cps / background.cps)
                event = HotspotEvent(HotspotEventType.ENTERED, now, peak!!, 0)
            }
        } else {
            val p = peak!!
            if (sample.cps > p.cps || z > p.sigma) {
                peak = if (sample.cps > p.cps) {
                    HotspotPeak(now, sample.cps, sample.doseRateMicroSvH, max(z, p.sigma), sample.cps / background.cps)
                } else {
                    p.copy(sigma = z)
                }
            }
            if (z < config.hotspotExitSigma) {
                val since = belowSince ?: now.also { belowSince = it }
                if (now - since >= config.hotspotExitHoldMs) event = exit(now)
            } else {
                belowSince = null
            }
        }
        state = HotspotState(active, z, stat.cps, if (active) startedAt else null, if (active) peak else null)
        return HotspotUpdate(state, event)
    }

    companion object {
        const val MIN_THRESHOLD_SIGMA = 1.0
        private fun sanitize(v: Double) = if (v.isFinite() && v >= MIN_THRESHOLD_SIGMA) v else 4.0
    }

    private fun exit(now: Long): HotspotEvent {
        val ev = HotspotEvent(HotspotEventType.EXITED, now, peak!!, now - startedAt)
        active = false
        peak = null
        belowSince = null
        refractoryUntil = now + config.hotspotRefractoryMs
        aboveCount = 0
        return ev
    }
}

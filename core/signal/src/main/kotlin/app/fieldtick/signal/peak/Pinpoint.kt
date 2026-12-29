package app.fieldtick.signal.peak

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

enum class PinpointTrend { HOTTER, COLDER, STEADY }

/** What the pinpoint screen shows for the latest reading. */
data class PinpointState(
    /** Current net rate as a share of the episode peak's net rate, 0 and up (above 1 = hotter than the old peak). */
    val fraction: Double,
    /** Highest [fraction] since the last reset (the peak hold); may exceed 1. */
    val holdFraction: Double,
    /** Highest reading since the last reset, cps. */
    val holdCps: Double,
    val trend: PinpointTrend,
    /** The reading is within 90 % of the best seen: this is about as close as it gets. */
    val atPeak: Boolean,
    /** Number of readings since the start or reset. */
    val readings: Int,
) {
    /** Whole percent for text, 0..999. */
    val percent: Int get() = (fraction * 100).toInt().coerceIn(0, 999)
    val holdPercent: Int get() = (holdFraction * 100).toInt().coerceIn(0, 999)

    /** Bar fill 0..1. */
    val barFill: Float get() = fraction.toFloat().coerceIn(0f, 1f)
}

/**
 * The pinpoint mode: the current reading against the peak of the episode that triggered it, with a peak hold and a
 * hotter/colder cue. Pure: feed readings, read the state.
 *
 * "Percent" is of the **net** rate (reading minus background) so a quiet background does not count as 20 % of a source.
 * The reference is fixed at the episode peak until the user walks into something hotter, which then shows above 100 %
 * (and the hold follows it); [reset] forgets the hold.
 */
class PinpointTracker(
    /** The episode peak, cps (the highest reading of the alarm). */
    private val episodePeakCps: Double,
    private val backgroundCps: Double,
    /** Window of the "now" average and of the one before it, ms. */
    private val trendWindowMs: Long = 2_000,
) {
    private class Pt(val wallMs: Long, val cps: Double, val sigma: Double)

    private val recent = ArrayDeque<Pt>()
    private var holdCps = Double.NEGATIVE_INFINITY
    private var count = 0

    private val refNet: Double get() = max(episodePeakCps - backgroundCps, MIN_NET_CPS)

    fun reset() {
        recent.clear()
        holdCps = Double.NEGATIVE_INFINITY
        count = 0
    }

    fun onReading(wallMs: Long, cps: Double, sigmaCps: Double): PinpointState? {
        if (!cps.isFinite() || !sigmaCps.isFinite()) return null
        recent.addLast(Pt(wallMs, cps, max(sigmaCps, 1e-6)))
        while (recent.isNotEmpty() && wallMs - recent.first().wallMs > 2 * trendWindowMs + 500) recent.removeFirst()
        count++
        if (cps > holdCps) holdCps = cps
        val net = max(0.0, cps - backgroundCps)
        val fraction = net / refNet
        val holdFraction = max(0.0, holdCps - backgroundCps) / refNet
        return PinpointState(
            fraction = fraction,
            holdFraction = holdFraction,
            holdCps = holdCps,
            trend = trend(wallMs),
            atPeak = holdFraction > 0 && fraction >= 0.9 * holdFraction,
            readings = count,
        )
    }

    private fun trend(now: Long): PinpointTrend {
        val a = recent.filter { now - it.wallMs <= trendWindowMs }
        val b = recent.filter { now - it.wallMs > trendWindowMs && now - it.wallMs <= 2 * trendWindowMs }
        if (a.size < 2 || b.size < 2) return PinpointTrend.STEADY
        fun mean(l: List<Pt>) = l.sumOf { it.cps } / l.size
        // Readings are filtered by the device, so neighbours are correlated: use the single-reading sigma, not the
        // sigma of a mean (conservative, avoids flicker between hotter and colder).
        val s = sqrt(a.sumOf { it.sigma * it.sigma } / a.size + b.sumOf { it.sigma * it.sigma } / b.size)
        val d = mean(a) - mean(b)
        val minStep = TREND_MIN_SHARE * refNet
        return when {
            d > max(TREND_SIGMA * s, minStep) -> PinpointTrend.HOTTER
            d < -max(TREND_SIGMA * s, minStep) -> PinpointTrend.COLDER
            else -> PinpointTrend.STEADY
        }
    }

    companion object {
        private const val MIN_NET_CPS = 0.5
        private const val TREND_SIGMA = 1.5
        private const val TREND_MIN_SHARE = 0.03

        /** The synth intensity (0..1) for the audio pitch: the share of the peak, eased. */
        fun audioIntensity(state: PinpointState): Double = min(1.0, max(0.0, state.fraction)).let { it * it * (3 - 2 * it) }
    }
}

package app.fieldtick.audiopulse

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min

/** Input level over one interval, raw samples (before filtering). */
data class LevelStats(
    val peak: Float,
    val rms: Float,
    /** Samples at or beyond ±0.999 full scale. */
    val clippedSamples: Int,
    val frames: Int,
) {
    val peakDbfs: Double get() = dbfs(peak.toDouble())
    val rmsDbfs: Double get() = dbfs(rms.toDouble())
    val clippedFraction: Double get() = if (frames == 0) 0.0 else clippedSamples.toDouble() / frames

    companion object {
        fun dbfs(v: Double): Double = if (v <= 1e-9) -180.0 else 20 * log10(v)
    }
}

/**
 * What the setup screen draws: a rolling min/max overview of the conditioned signal and the most
 * recent pulse at full resolution, both with the threshold in the same units.
 */
class ScopeSnapshot(
    /** Rolling overview, oldest first: column i spans `overviewMs / columns` ms. */
    val overviewMin: FloatArray,
    val overviewMax: FloatArray,
    val overviewMs: Int,
    /** The last counted pulse, from [pulsePreMs] before its onset; empty before the first pulse. */
    val pulse: FloatArray,
    val pulseSampleRate: Int,
    val pulsePreMs: Double,
    /** Threshold in the conditioned signal's units (NaN while unknown), for both views. */
    val threshold: Float,
    val polarity: Polarity,
)

/**
 * Collects [ScopeSnapshot] data on the audio thread with almost no cost: a min/max per overview
 * column, and a small ring buffer copied out when a pulse is counted. [snapshot] may be called from
 * the UI thread.
 */
class Scope(
    private val sampleRate: Int,
    private val overviewMs: Int = 2_000,
    private val columns: Int = 240,
    private val pulsePreMs: Double = 1.0,
    pulsePostMs: Double = 4.0,
) {
    private val perColumn = max(1, (sampleRate.toLong() * overviewMs / 1000 / columns).toInt())
    private val mins = FloatArray(columns)
    private val maxs = FloatArray(columns)
    private var col = 0
    private var inCol = 0
    private var curMin = Float.POSITIVE_INFINITY
    private var curMax = Float.NEGATIVE_INFINITY

    private val pre = max(1, (pulsePreMs * sampleRate / 1000).toInt())
    private val post = max(1, (pulsePostMs * sampleRate / 1000).toInt())
    private val ring = FloatArray(Integer.highestOneBit(pre + post + 2) * 2)
    private val mask = ring.size - 1
    private var frame = -1L
    private var captureAt = -1L
    private var captureOnset = 0L
    private var pulse = FloatArray(0)
    private val lock = Any()

    fun process(y: Float) {
        frame++
        ring[(frame and mask.toLong()).toInt()] = y
        curMin = min(curMin, y)
        curMax = max(curMax, y)
        if (++inCol >= perColumn) {
            synchronized(lock) {
                mins[col] = curMin; maxs[col] = curMax
                col = (col + 1) % columns
            }
            inCol = 0; curMin = Float.POSITIVE_INFINITY; curMax = Float.NEGATIVE_INFINITY
        }
        if (captureAt >= 0 && frame >= captureAt) {
            val out = FloatArray(pre + post)
            for (i in out.indices) out[i] = ring[((captureOnset - pre + i) and mask.toLong()).toInt()]
            synchronized(lock) { pulse = out }
            captureAt = -1
        }
    }

    /** A pulse was counted at [onsetFrame] (frames of this scope's stream). */
    fun onPulse(onsetFrame: Long) {
        if (captureAt >= 0) return
        captureOnset = onsetFrame
        captureAt = max(frame + 1, onsetFrame + post - 1)
    }

    fun snapshot(threshold: Float, polarity: Polarity): ScopeSnapshot = synchronized(lock) {
        val mn = FloatArray(columns)
        val mx = FloatArray(columns)
        for (i in 0 until columns) {
            val j = (col + i) % columns
            mn[i] = mins[j]; mx[i] = maxs[j]
        }
        ScopeSnapshot(mn, mx, overviewMs, pulse.copyOf(), sampleRate, pulsePreMs, threshold, polarity)
    }

    fun discontinuity(lostFrames: Long) { frame += lostFrames; captureAt = -1 }
}

/** Running raw-input level for one interval. */
class LevelMeter {
    private var peak = 0f
    private var sumSq = 0.0
    private var clipped = 0
    private var n = 0

    fun add(x: Float) {
        val a = abs(x)
        if (a > peak) peak = a
        sumSq += x.toDouble() * x
        if (a >= PulseHeightAnalyzer.CLIP_LEVEL) clipped++
        n++
    }

    /** Returns the stats so far and starts over. */
    fun take(): LevelStats {
        val s = LevelStats(peak, if (n == 0) 0f else kotlin.math.sqrt(sumSq / n).toFloat(), clipped, n)
        peak = 0f; sumSq = 0.0; clipped = 0; n = 0
        return s
    }
}

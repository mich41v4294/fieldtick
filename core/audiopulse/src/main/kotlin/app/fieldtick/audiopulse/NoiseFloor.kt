package app.fieldtick.audiopulse

import kotlin.math.max
import kotlin.math.sqrt

/**
 * Robust running estimate of the noise σ of a signal.
 *
 * The signal is cut into short chunks ([chunkMs]); each chunk's RMS is computed over
 * the samples **not gated** by the pulse detector (pulse bodies and their dead time), and σ is a low
 * **percentile** of the chunk values over the last [windowMs], scaled back to σ for Gaussian noise.
 * Pulses therefore barely move it even at high rates and before the detector is armed (at 2000 cps,
 * ≈ 30 % of 0.5 ms chunks are still pulse-free, and only those make the 20th percentile), while a
 * sustained rise of the background (wind, a noisy amplifier) does raise it within a fraction of the
 * window, which raises a k·σ threshold with it.
 */
class NoiseFloor(sampleRate: Int, chunkMs: Double = 0.5, windowMs: Double = 1_000.0, private val percentile: Double = 0.2) {
    private val chunkLen = max(16, (sampleRate * chunkMs / 1000).toInt())
    /** Gaussian quantile correction: the p-quantile of a chunk's sample σ is ≈ σ·(1 + z_p/√(2(n−1))). */
    private val correction = 1.0 / (1 + inverseNormal(percentile) / sqrt(2.0 * (chunkLen - 1)))
    private val ring = FloatArray(max(8, (windowMs / chunkMs).toInt()))
    private val scratch = FloatArray(ring.size)
    private var ringCount = 0
    private var ringPos = 0
    private var inChunk = 0
    private var sum = 0.0
    private var sumSq = 0.0
    private var used = 0
    private var sinceRecalc = 0
    private val recalcEvery = max(1, ring.size / 50)

    /** Current σ estimate (full-scale units); NaN until the first chunks are in. */
    var sigma: Float = Float.NaN
        private set

    /** True once enough chunks have been seen for a stable estimate (≈ 8 chunks). */
    val ready: Boolean get() = ringCount >= 8

    /** Adds one sample; [gated] samples (inside pulses) don't contribute to the chunk RMS. */
    fun add(x: Float, gated: Boolean) {
        if (!gated) { sum += x; sumSq += x.toDouble() * x; used++ }
        if (++inChunk < chunkLen) return
        if (used >= chunkLen / 4) {
            // RMS around zero, not around the chunk mean: the detector compares absolute levels, so
            // hum or other slow components that reach the threshold must raise it. (The detector's
            // baseline restorer has already removed the slow AC-coupling shift.)
            ring[ringPos] = sqrt(sumSq / used).toFloat()
            ringPos = (ringPos + 1) % ring.size
            if (ringCount < ring.size) ringCount++
            if (++sinceRecalc >= recalcEvery || ringCount <= 8) { recalc(); sinceRecalc = 0 }
        }
        inChunk = 0; sum = 0.0; sumSq = 0.0; used = 0
    }

    private fun recalc() {
        System.arraycopy(ring, 0, scratch, 0, ringCount)
        java.util.Arrays.sort(scratch, 0, ringCount)
        sigma = (scratch[(ringCount * percentile).toInt()] * correction).toFloat()
    }

    fun reset() {
        ringCount = 0; ringPos = 0; inChunk = 0; sum = 0.0; sumSq = 0.0; used = 0; sigma = Float.NaN
    }
}

/**
 * Detects a dead input: exact digital silence or a noise floor far below any real analogue front end.
 *
 * Android delivers zeros, not an error, when the microphone privacy toggle is off, when another app
 * holds the microphone (concurrent capture policy) and with some unplugged adapters. Zero counts from
 * such an input must never read as "0 cps, all clear": the driver stops emitting readings while
 * [silent] is true, so the app's no-data watchdog fires.
 *
 * @param floor RMS below which a block counts as dead (default −110 dBFS: below the noise of any real
 *   16-bit capture chain, whose dither and thermal noise sit around −90…−100 dBFS).
 * @param holdMs how long the input must stay dead before [silent] turns on (and live before it turns off).
 */
class SilenceDetector(private val sampleRate: Int, private val floor: Float = 3.2e-6f, private val holdMs: Long = 1_500) {
    private var deadFrames = 0L
    private var liveFrames = 0L

    var silent: Boolean = false
        private set

    /** Feeds one block (raw samples, before any filtering). */
    fun add(samples: FloatArray, size: Int) {
        if (size == 0) return
        var sum = 0.0
        for (i in 0 until size) sum += samples[i].toDouble() * samples[i]
        val rms = sqrt(sum / size)
        val hold = holdMs * sampleRate / 1000
        if (rms < floor) {
            deadFrames += size; liveFrames = 0
            if (deadFrames >= hold) silent = true
        } else {
            liveFrames += size; deadFrames = 0
            if (liveFrames >= hold / 3) silent = false
        }
    }

    fun reset() { deadFrames = 0; liveFrames = 0; silent = false }
}

/** Standard normal quantile (Acklam's rational approximation, |error| < 1.2e-9). */
internal fun inverseNormal(p: Double): Double {
    require(p > 0 && p < 1)
    val a = doubleArrayOf(-3.969683028665376e+01, 2.209460984245205e+02, -2.759285104469687e+02, 1.383577518672690e+02, -3.066479806614716e+01, 2.506628277459239e+00)
    val b = doubleArrayOf(-5.447609879822406e+01, 1.615858368580409e+02, -1.556989798598866e+02, 6.680131188771972e+01, -1.328068155288572e+01)
    val c = doubleArrayOf(-7.784894002430293e-03, -3.223964580411365e-01, -2.400758277161838e+00, -2.549732539343734e+00, 4.374664141464968e+00, 2.938163982698783e+00)
    val d = doubleArrayOf(7.784695709041462e-03, 3.224671290700398e-01, 2.445134137142996e+00, 3.754408661907416e+00)
    val pl = 0.02425
    return when {
        p < pl -> { val q = sqrt(-2 * kotlin.math.ln(p)); (((((c[0] * q + c[1]) * q + c[2]) * q + c[3]) * q + c[4]) * q + c[5]) / ((((d[0] * q + d[1]) * q + d[2]) * q + d[3]) * q + 1) }
        p > 1 - pl -> -inverseNormal(1 - p)
        else -> { val q = p - 0.5; val r = q * q; (((((a[0] * r + a[1]) * r + a[2]) * r + a[3]) * r + a[4]) * r + a[5]) * q / (((((b[0] * r + b[1]) * r + b[2]) * r + b[3]) * r + b[4]) * r + 1) }
    }
}

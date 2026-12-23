package app.fieldtick.audio.synth

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Pre-computed, band-limited click waveforms used for Geiger ticks.
 *
 * Each click is a Ricker ("Mexican hat") wavelet, the negated second derivative of a Gaussian.
 * It has zero mean in theory, and the discretised table is DC-corrected with a Hann-weighted
 * offset so the sum of its samples is exactly zero. A click therefore never leaves a DC step
 * behind, so it can't "pop". Its energy is centred on [peakHz], far below Nyquist, so it's
 * band-limited without any filtering. The table is about 1 ms long.
 *
 * Pure Kotlin and immutable after construction, so it's safe to share between threads.
 */
class ClickShape(sampleRate: Int, val peakHz: Double, amplitude: Float = 1f) {

    /** The click samples, peak-normalised to [amplitude]. Do not mutate. */
    val samples: FloatArray

    init {
        require(sampleRate in 8_000..384_000) { "sampleRate $sampleRate out of range" }
        require(peakHz > 100 && peakHz < sampleRate / 4.0) { "peakHz $peakHz out of range" }
        // Ricker support: at |t| = 3.2 / (π f) the wavelet is below 1e-3 of its peak.
        val halfSpanS = 3.2 / (PI * peakHz)
        val half = max(4, (halfSpanS * sampleRate).roundToInt())
        val n = 2 * half + 1
        val raw = DoubleArray(n)
        val a = PI * peakHz
        for (i in 0 until n) {
            val t = (i - half).toDouble() / sampleRate
            val x = (a * t) * (a * t)
            raw[i] = (1 - 2 * x) * exp(-x)
        }
        // Remove the residual DC with a Hann-shaped correction, so the edges stay at zero.
        val hann = DoubleArray(n) { 0.5 - 0.5 * cos(2 * PI * (it + 1) / (n + 1)) }
        val dc = raw.sum() / hann.sum()
        for (i in 0 until n) raw[i] -= dc * hann[i]
        val peak = raw.maxOf { abs(it) }
        samples = FloatArray(n) { (raw[it] / peak * amplitude).toFloat() }
    }

    /** Click length in samples. */
    val length: Int get() = samples.size
}

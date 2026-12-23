package app.fieldtick.signal

import app.fieldtick.model.Sample
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Small, dependency-free statistics helpers used throughout `:core:signal`.
 *
 * Everything here is a pure function. Rates are in counts per second, times in seconds.
 */
object Stats {

    /** Smallest rate used as a Poisson mean so that maths on "zero background" stays finite. */
    const val MIN_RATE: Double = 1e-3

    /**
     * Effective counting time (seconds) behind a device-filtered reading.
     *
     * The RadiaCode reports a filtered count rate and its relative 1σ error. For a counting
     * measurement `err = 1/√N`, so the number of counts behind the reading is `N ≈ (100/err%)²`
     * and the time they were collected over is `N / cps`. When the error is missing/invalid (or the
     * rate is zero) [fallbackS] is used. The result is clamped to `[minS, maxS]`.
     */
    fun effectiveTimeS(cps: Double, cpsErrPct: Double, fallbackS: Double, minS: Double, maxS: Double): Double {
        val t = if (cpsErrPct.isFinite() && cpsErrPct > 0.0 && cps.isFinite() && cps > 0.0) {
            val n = (100.0 / cpsErrPct).let { it * it }
            n / cps
        } else {
            fallbackS
        }
        return t.coerceIn(minS, maxS)
    }

    /** [effectiveTimeS] for a [Sample] using the given [SignalConfig]. */
    fun effectiveTimeS(sample: Sample, config: SignalConfig): Double = effectiveTimeS(
        sample.cps, sample.cpsErrPct, config.fallbackWindowS, config.minEffectiveWindowS, config.maxEffectiveWindowS,
    )

    /**
     * Effective counting time of the *average* of boxcar-filtered readings (filter length [filterS])
     * taken over a span of [spanS]: the convolution of two boxcars is a trapezoid whose
     * variance-equivalent length is `M² / (M − m/3)` with `M = max`, `m = min`. Always ≥ max(filterS, spanS)
     * would be over-optimistic; this is exact for boxcars and slightly conservative otherwise.
     */
    fun combinedTimeS(filterS: Double, spanS: Double): Double {
        val a = max(filterS, 0.0)
        val b = max(spanS, 0.0)
        val big = max(a, b)
        val small = min(a, b)
        if (big <= 0.0) return 0.0
        return big * big / (big - small / 3.0)
    }

    /**
     * Signed significance (in σ) of observing [observedCounts] when [expectedCounts] were expected,
     * using the Poisson likelihood-ratio signed root
     * `z = sign(n−μ)·√(2(n·ln(n/μ) − (n − μ)))`.
     *
     * Unlike `(n−μ)/√μ` this stays well calibrated in the heavy upper tail at low counts (a few tens
     * of counts), which matters for small detectors at low background.
     */
    fun poissonSignedZ(observedCounts: Double, expectedCounts: Double): Double {
        val mu = max(expectedCounts, MIN_RATE)
        val n = max(observedCounts, 0.0)
        val term = if (n > 0.0) n * ln(n / mu) - (n - mu) else mu
        val z = sqrt(max(2.0 * term, 0.0))
        return if (n >= mu) z else -z
    }

    /**
     * Significance (σ) of a measured [rate] over [countingTimeS] against a background [bg] (cps) known
     * to ±[bgSigma] cps. The Poisson z is deflated by `√(μ / (μ + (T·σ_bg)²))` to account for the
     * background's own uncertainty, then divided by [inflation] (a field-tuning safety factor ≥ 1).
     */
    fun significance(rate: Double, countingTimeS: Double, bg: Double, bgSigma: Double, inflation: Double = 1.0): Double {
        if (!rate.isFinite() || !bg.isFinite() || countingTimeS <= 0.0) return 0.0
        val mu = max(bg, MIN_RATE) * countingTimeS
        val n = max(rate, 0.0) * countingTimeS
        val z0 = poissonSignedZ(n, mu)
        val extra = bgSigma * countingTimeS
        val deflate = sqrt(mu / (mu + extra * extra))
        return z0 * deflate / max(inflation, 1e-9)
    }

    /** Median of [values] (copy-sorted); NaN when empty. */
    fun median(values: DoubleArray): Double {
        if (values.isEmpty()) return Double.NaN
        val s = values.sortedArray()
        val m = s.size / 2
        return if (s.size % 2 == 1) s[m] else (s[m - 1] + s[m]) / 2.0
    }

    /** Median absolute deviation scaled to a Gaussian σ (×1.4826); 0 when fewer than 2 values. */
    fun madSigma(values: DoubleArray): Double {
        if (values.size < 2) return 0.0
        val med = median(values)
        return 1.4826 * median(DoubleArray(values.size) { abs(values[it] - med) })
    }
}

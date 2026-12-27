package app.fieldtick.signal.spectrum

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Result of [PeakFit.fit]: a Gaussian on a linear background, fitted by Poisson-weighted least squares.
 *
 * Channel `i` is centred at `i` (same convention as [EnergyCalibration]). All uncertainties are 1σ from the
 * fit covariance, scaled by `√(χ²/ndf)` when the fit is worse than Poisson noise alone predicts.
 */
data class PeakFitResult(
    /** Centroid, channels. */
    val centroid: Double,
    val centroidSigma: Double,
    /** Gaussian σ, channels. */
    val sigma: Double,
    val sigmaUncertainty: Double,
    /** Net peak area (counts above the linear background). */
    val area: Double,
    val areaSigma: Double,
    /** Background at the centroid, counts per channel. */
    val background: Double,
    /** Background slope, counts per channel per channel. */
    val backgroundSlope: Double,
    val chi2: Double,
    /** Degrees of freedom (points − 5). */
    val ndf: Int,
    /** First and last channel of the fitted window. */
    val windowFirst: Int,
    val windowLast: Int,
) {
    val fwhm: Double get() = FWHM_PER_SIGMA * sigma
    val reducedChi2: Double get() = if (ndf > 0) chi2 / ndf else Double.NaN

    /** Net area over its uncertainty. */
    val significance: Double get() = if (areaSigma > 0) area / areaSigma else 0.0

    companion object {
        const val FWHM_PER_SIGMA = 2.3548200450309493
    }
}

/**
 * Shared peak-fit API of the spectrum analysis (see `docs/design/SPECTRUM_ANALYSIS.md`): used by the energy
 * calibration wizard, and available to peak finding / library matching for centroid refinement.
 *
 * Model per channel `i` in the window: `y(i) = b0 + b1·(i − c0) + A/(σ√2π)·exp(−(i − μ)²/2σ²)` where `c0` is
 * the window centre. Parameters `μ, σ, A, b0, b1` are found by Levenberg–Marquardt on the Poisson-weighted
 * residuals (weights `1/max(model, 1)`, re-evaluated every iteration, which is the usual iterative
 * approximation of the Poisson maximum likelihood).
 */
object PeakFit {
    private const val PARAMS = 5

    /**
     * Fits the peak near channel [seed] using channels `seed ± halfWidth`.
     *
     * @param counts counts per channel (any non-negative values; background-subtracted data may be negative,
     *   then pass [variance]).
     * @param variance per-channel variance; null = Poisson (`max(count, 1)`).
     * @param fwhmSeed expected FWHM in channels, if known (starting value for σ); null = `halfWidth / 2.5`.
     * @return null when the window does not hold a plausible peak (singular covariance, non-finite uncertainties,
     *   σ outside 0.4..halfWidth channels, centroid outside the window, non-positive area, or fewer than 9 usable
     *   channels). The best point after at most 80 LM iterations is returned even if the strict step criterion
     *   was not met; the χ²-scaled uncertainties cover a fit that stopped early.
     */
    fun fit(
        counts: DoubleArray,
        seed: Double,
        halfWidth: Int,
        fwhmSeed: Double? = null,
        variance: DoubleArray? = null,
    ): PeakFitResult? {
        val first = max(0, (seed - halfWidth).toInt())
        val last = min(counts.size - 1, (seed + halfWidth).toInt())
        val n = last - first + 1
        if (n < PARAMS + 4 || halfWidth < 4) return null
        val x = DoubleArray(n) { (first + it).toDouble() }
        val y = DoubleArray(n) { counts[first + it] }
        val c0 = (first + last) / 2.0

        // ---- starting values ---------------------------------------------------------------------
        val edge = max(2, n / 8)
        val left = y.take(edge).average()
        val right = y.takeLast(edge).average()
        val slope0 = (right - left) / (x[n - 1 - edge / 2] - x[edge / 2]).coerceAtLeast(1.0)
        val b00 = (left + right) / 2
        var mi = 0
        var best = Double.NEGATIVE_INFINITY
        for (i in 1 until n - 1) {
            val s = (y[i - 1] + y[i] + y[i + 1]) / 3.0 - (b00 + slope0 * (x[i] - c0))
            if (s > best) { best = s; mi = i }
        }
        if (best <= 0) return null
        val sigma0 = ((fwhmSeed ?: (halfWidth / 2.5 * PeakFitResult.FWHM_PER_SIGMA)) / PeakFitResult.FWHM_PER_SIGMA).coerceIn(0.8, halfWidth / 2.0)
        val p = doubleArrayOf(x[mi], sigma0, best * sigma0 * SQRT_2PI, b00, slope0)

        fun model(q: DoubleArray, xi: Double): Double {
            val d = (xi - q[0]) / q[1]
            return q[3] + q[4] * (xi - c0) + q[2] / (q[1] * SQRT_2PI) * exp(-0.5 * d * d)
        }
        fun weight(i: Int, m: Double): Double {
            val v = if (variance != null) variance[first + i] else max(m, 1.0)
            return 1.0 / max(v, 1e-9)
        }
        fun chi2(q: DoubleArray): Double {
            var s = 0.0
            for (i in 0 until n) { val m = model(q, x[i]); val r = y[i] - m; s += r * r * weight(i, m) }
            return s
        }

        // ---- Levenberg–Marquardt -----------------------------------------------------------------
        var lambda = 1e-3
        var cur = chi2(p)
        var converged = false
        val jac = Array(n) { DoubleArray(PARAMS) }
        for (iteration in 0 until 80) {
            val h = DoubleArray(PARAMS * PARAMS)
            val g = DoubleArray(PARAMS)
            for (i in 0 until n) {
                val d = (x[i] - p[0]) / p[1]
                val ex = exp(-0.5 * d * d)
                val gauss = p[2] / (p[1] * SQRT_2PI) * ex
                val j = jac[i]
                j[0] = gauss * d / p[1]
                j[1] = gauss * (d * d - 1) / p[1]
                j[2] = ex / (p[1] * SQRT_2PI)
                j[3] = 1.0
                j[4] = x[i] - c0
                val m = model(p, x[i])
                val w = weight(i, m)
                val r = y[i] - m
                for (a in 0 until PARAMS) {
                    g[a] += w * j[a] * r
                    for (b in 0 until PARAMS) h[a * PARAMS + b] += w * j[a] * j[b]
                }
            }
            var accepted = false
            var tries = 0
            while (!accepted && tries < 12) {
                val a = h.copyOf()
                for (k in 0 until PARAMS) a[k * PARAMS + k] *= 1 + lambda
                val step = solve(a, g) ?: run { lambda *= 10; tries++; null }
                if (step != null) {
                    val q = DoubleArray(PARAMS) { p[it] + step[it] }
                    if (q[1] < 0.2 || q[1] > halfWidth * 2.0 || q[0].isNaN()) { lambda *= 10; tries++ }
                    else {
                        val c = chi2(q)
                        if (c <= cur) {
                            val rel = (cur - c) / max(cur, 1e-12)
                            val move = step.indices.maxOf { abs(step[it]) / max(abs(p[it]), 1.0) }
                            for (k in 0 until PARAMS) p[k] = q[k]
                            cur = c
                            lambda = max(lambda / 10, 1e-9)
                            accepted = true
                            if (rel < 1e-10 && move < 1e-7) converged = true
                        } else { lambda *= 10; tries++ }
                    }
                }
            }
            if (!accepted) { converged = true; break }
            if (converged) break
        }

        // ---- covariance and plausibility ---------------------------------------------------------
        val ndf = n - PARAMS
        // Re-evaluate normal matrix at the solution.
        val h = DoubleArray(PARAMS * PARAMS)
        for (i in 0 until n) {
            val d = (x[i] - p[0]) / p[1]
            val ex = exp(-0.5 * d * d)
            val gauss = p[2] / (p[1] * SQRT_2PI) * ex
            val j = doubleArrayOf(gauss * d / p[1], gauss * (d * d - 1) / p[1], ex / (p[1] * SQRT_2PI), 1.0, x[i] - c0)
            val w = weight(i, model(p, x[i]))
            for (a in 0 until PARAMS) for (b in 0 until PARAMS) h[a * PARAMS + b] += w * j[a] * j[b]
        }
        val cov = invert(h) ?: return null
        val chi = chi2(p)
        val scale = if (ndf > 0) max(1.0, chi / ndf) else 1.0
        fun err(k: Int): Double = sqrt(max(cov[k * PARAMS + k], 0.0) * scale)
        val mu = p[0]
        val sigma = p[1]
        val area = p[2]
        if (!converged && cur.isNaN()) return null
        if (mu < x[0] || mu > x[n - 1]) return null
        if (sigma < 0.4 || sigma > halfWidth) return null
        if (area <= 0.0 || !area.isFinite()) return null
        val cs = err(0)
        val ar = err(2)
        if (!cs.isFinite() || !ar.isFinite() || cs <= 0) return null
        return PeakFitResult(
            centroid = mu, centroidSigma = cs, sigma = sigma, sigmaUncertainty = err(1),
            area = area, areaSigma = ar,
            background = p[3] + p[4] * (mu - c0), backgroundSlope = p[4],
            chi2 = chi, ndf = ndf, windowFirst = first, windowLast = last,
        )
    }

    private val SQRT_2PI = sqrt(2 * PI)

    /** Solves `A·x = b` (A row-major n×n, n = [PARAMS]) by Gaussian elimination with partial pivoting; null if singular. */
    private fun solve(a: DoubleArray, b: DoubleArray): DoubleArray? {
        val n = PARAMS
        val m = a.copyOf()
        val v = b.copyOf()
        for (c in 0 until n) {
            var piv = c
            for (r in c + 1 until n) if (abs(m[r * n + c]) > abs(m[piv * n + c])) piv = r
            if (abs(m[piv * n + c]) < 1e-300) return null
            if (piv != c) {
                for (k in 0 until n) { val t = m[c * n + k]; m[c * n + k] = m[piv * n + k]; m[piv * n + k] = t }
                val t = v[c]; v[c] = v[piv]; v[piv] = t
            }
            for (r in c + 1 until n) {
                val f = m[r * n + c] / m[c * n + c]
                for (k in c until n) m[r * n + k] -= f * m[c * n + k]
                v[r] -= f * v[c]
            }
        }
        val out = DoubleArray(n)
        for (r in n - 1 downTo 0) {
            var s = v[r]
            for (k in r + 1 until n) s -= m[r * n + k] * out[k]
            out[r] = s / m[r * n + r]
        }
        return out.takeIf { o -> o.all { it.isFinite() } }
    }

    private fun invert(a: DoubleArray): DoubleArray? {
        val n = PARAMS
        val inv = DoubleArray(n * n)
        for (c in 0 until n) {
            val e = DoubleArray(n).also { it[c] = 1.0 }
            val col = solve(a, e) ?: return null
            for (r in 0 until n) inv[r * n + c] = col[r]
        }
        return inv
    }
}

package app.fieldtick.signal

import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow

/**
 * Maps "how far above background" to a 0..1 intensity for the variometer tone / haptics.
 *
 * - Dead-band: 0 until significance reaches `deadBandSigma`; once on, it stays on until significance
 *   falls below `deadBandExitSigma` (no warbling at the edge).
 * - Intensity is the larger of a significance curve (`exitSigma → fullScaleSigma`) and a ratio curve
 *   (`ln(ratio) / ln(fullScaleRatio)`), each shaped by `gamma`. The ratio term only counts while the
 *   excess is statistically real (i.e. while "on"), so high ratios from a poor background estimate
 *   don't sound by themselves.
 */
class VariometerMapper(private val config: VariometerConfig = VariometerConfig()) {
    private var on = false

    fun reset() {
        on = false
    }

    /** Intensity 0..1 for the current [sigma] (σ above background) and [ratio] (× background). Null inputs → 0. */
    fun map(sigma: Double?, ratio: Double?): Float {
        if (sigma == null || !sigma.isFinite()) {
            on = false
            return 0f
        }
        on = if (on) sigma >= config.deadBandExitSigma else sigma >= config.deadBandSigma
        if (!on) return 0f
        return curve(sigma, ratio, config)
    }

    companion object {
        /** Stateless part of the mapping (assumes the dead-band is open). */
        fun curve(sigma: Double, ratio: Double?, config: VariometerConfig): Float {
            val span = max(config.fullScaleSigma - config.deadBandExitSigma, 1e-9)
            val s = ((sigma - config.deadBandExitSigma) / span).coerceIn(0.0, 1.0).pow(config.gamma)
            val r = if (ratio != null && ratio > 1.0 && config.fullScaleRatio > 1.0) {
                (ln(ratio) / ln(config.fullScaleRatio)).coerceIn(0.0, 1.0).pow(config.gamma)
            } else {
                0.0
            }
            return max(s, r).toFloat()
        }
    }
}

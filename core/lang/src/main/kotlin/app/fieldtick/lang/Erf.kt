package app.fieldtick.lang

import kotlin.math.abs
import kotlin.math.exp

/** The one error function of the app (Gaussian tail probabilities and pulse-height peak fits). */
object Erf {
    /**
     * Complementary error function with fractional error below 1.2e-7 everywhere
     * (Chebyshev fit, Numerical Recipes `erfcc`); accurate in the far tail, where false-alarm rates live.
     */
    fun erfc(x: Double): Double {
        val z = abs(x)
        val t = 1.0 / (1.0 + 0.5 * z)
        val ans = t * exp(
            -z * z - 1.26551223 + t * (1.00002368 + t * (0.37409196 + t * (0.09678418 +
                t * (-0.18628806 + t * (0.27886807 + t * (-1.13520398 + t * (1.48851587 +
                t * (-0.82215223 + t * 0.17087277)))))))),
        )
        return if (x >= 0) ans else 2.0 - ans
    }

    /** Error function, `1 - erfc(x)`; odd, absolute error below 1.2e-7. */
    fun erf(x: Double): Double = 1.0 - erfc(x)
}

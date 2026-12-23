package app.fieldtick.settings.logic

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sqrt

/** Small statistics helpers used to explain the hotspot threshold in plain language. */
object HotspotMath {
    /** Evaluation window of the hotspot detector (PLAN §6: ≥ kσ over a 2 s window). */
    const val DEFAULT_WINDOW_S = 2.0

    /** One-sided upper tail of the standard normal distribution, P(Z > k). */
    fun upperTail(k: Double): Double = 0.5 * erfc(k / sqrt(2.0))

    /**
     * Approximate false alarms per hour of surveying at a steady background, treating each
     * [windowS] window as an independent test. Real detectors with overlapping windows and
     * smoothing behave somewhat differently; this is an order-of-magnitude guide for the UI.
     */
    fun falseAlarmsPerHour(sigma: Double, windowS: Double = DEFAULT_WINDOW_S): Double =
        upperTail(sigma) * 3600.0 / windowS

    /** Mean hours between false alarms ( = 1 / rate). */
    fun hoursBetweenFalseAlarms(sigma: Double, windowS: Double = DEFAULT_WINDOW_S): Double =
        1.0 / falseAlarmsPerHour(sigma, windowS)

    /**
     * Complementary error function with fractional error < 1.2e-7 everywhere
     * (Chebyshev fit, Numerical Recipes `erfcc`).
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
}

/** How a false-alarm rate should be phrased in the UI. */
sealed interface FalseAlarmPhrase {
    data class PerHour(val count: Int) : FalseAlarmPhrase
    data class EveryHours(val hours: Int) : FalseAlarmPhrase
    data class EveryDays(val days: Int) : FalseAlarmPhrase
    data object Rare : FalseAlarmPhrase

    companion object {
        fun of(sigma: Double, windowS: Double = HotspotMath.DEFAULT_WINDOW_S): FalseAlarmPhrase {
            val perHour = HotspotMath.falseAlarmsPerHour(sigma, windowS)
            if (perHour >= 1.0) return PerHour(kotlin.math.round(perHour).toInt())
            val hours = 1.0 / perHour
            return when {
                hours < 48 -> EveryHours(kotlin.math.round(hours).toInt().coerceAtLeast(1))
                hours < 24 * 365 -> EveryDays(kotlin.math.round(hours / 24).toInt())
                else -> Rare
            }
        }
    }
}

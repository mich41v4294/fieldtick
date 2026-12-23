package app.fieldtick.wear.logic

/**
 * Optional "haptic Geiger": wrist pulses whose rate follows the significance above background.
 * Quiet at background (no buzzing while walking normal ground), then a regular pulse that speeds
 * up with σ, capped so it stays recognisable and the motor/battery cost stays bounded.
 */
object HapticGeigerRate {
    /** Below this significance the wrist stays quiet. */
    const val SIGMA_START = 2f
    /** At or above this significance the rate is capped. */
    const val SIGMA_FULL = 12f
    /** Fallback when σ is unknown: × background where pulses start / reach the cap. */
    const val RATIO_START = 1.5f
    const val RATIO_FULL = 10f
    const val MIN_HZ = 0.5f
    const val MAX_HZ = 4f
    const val PULSE_MS = 30L

    /** Pulses per second for the given σ (preferred) or × background ratio; 0 = no pulses. */
    fun pulsesPerSecond(sigma: Float, backgroundRatio: Float): Float {
        val t = when {
            sigma.isFinite() -> (sigma - SIGMA_START) / (SIGMA_FULL - SIGMA_START)
            backgroundRatio.isFinite() && backgroundRatio > 0f ->
                (backgroundRatio - RATIO_START) / (RATIO_FULL - RATIO_START)
            else -> return 0f
        }
        if (t < 0f) return 0f
        return MIN_HZ + (MAX_HZ - MIN_HZ) * t.coerceAtMost(1f)
    }

    /** Delay between pulse starts for [hz]; never shorter than the cap allows. */
    fun intervalMs(hz: Float): Long {
        if (hz <= 0f || !hz.isFinite()) return Long.MAX_VALUE
        return (1000f / hz.coerceAtMost(MAX_HZ)).toLong().coerceAtLeast(PULSE_MS * 2)
    }
}

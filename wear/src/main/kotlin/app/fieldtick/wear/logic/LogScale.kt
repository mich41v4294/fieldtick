package app.fieldtick.wear.logic

import kotlin.math.log10

/** Maps a positive value onto 0..1 logarithmically between [min] and [max] (clamped). */
class LogScale(val min: Double, val max: Double) {
    init {
        require(min > 0 && max > min) { "need 0 < min < max" }
    }

    private val lo = log10(min)
    private val span = log10(max) - lo

    fun fraction(value: Double): Float {
        if (value.isNaN() || value <= min) return 0f
        if (value >= max) return 1f
        return ((log10(value) - lo) / span).toFloat().coerceIn(0f, 1f)
    }

    fun fraction(value: Float): Float = fraction(value.toDouble())

    companion object {
        /** Dose-rate gauge on the watch: 0.05 µSv/h (low background) … 100 µSv/h (DANGER default). */
        val DOSE_RATE = LogScale(0.05, 100.0)
        /** Safety-ladder ticks drawn on the dose gauge (µSv/h, PLAN §15.1 defaults). */
        val DOSE_TICKS = listOf(0.1, 1.0, 10.0)
    }
}

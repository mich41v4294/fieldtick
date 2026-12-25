package app.fieldtick.wear.logic

import java.time.ZonedDateTime
import kotlin.math.cos
import kotlin.math.sin

/**
 * Geometry of the FieldTick watch face, shared by the renderer, the slot configuration and the tests.
 *
 * Everything is in *unit-square* coordinates: the screen is the square 0..1 on both axes (a round
 * screen is inscribed in it), (0.5, 0.5) is the centre and y grows downwards, matching
 * [android.graphics.Canvas]. Hand angles are degrees clockwise from 12 o'clock.
 */
object WatchFaceLayout {
    /** Slot ids. Stable: they identify the slots of an installed watch face instance. */
    const val ID_DOSE_RATE = 0
    const val ID_DOSE = 1
    const val ID_STATUS = 2

    /** A rectangle in unit-square coordinates. */
    data class UnitRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        /** True when all four corners are inside the circle of radius 0.5 around (0.5, 0.5). */
        fun insideScreenCircle(): Boolean = listOf(
            left to top, right to top, left to bottom, right to bottom,
        ).all { (x, y) ->
            val dx = x - 0.5f
            val dy = y - 0.5f
            dx * dx + dy * dy <= 0.25f + 1e-6f
        }

        fun overlaps(other: UnitRect): Boolean =
            left < other.right && other.left < right && top < other.bottom && other.top < bottom
    }

    /** Top slot: the dose-rate gauge (the prospecting hero value). */
    val DOSE_RATE = UnitRect(0.33f, 0.115f, 0.67f, 0.415f)

    /** Bottom slot: the session-dose gauge. */
    val DOSE = UnitRect(0.33f, 0.585f, 0.67f, 0.885f)

    /** Left slot: the alarm/link status as short text, between the two gauges, under the hands. */
    val STATUS = UnitRect(0.045f, 0.425f, 0.30f, 0.575f)

    /** Hand lengths as a fraction of the screen width (from the centre outwards). */
    const val MINUTE_HAND = 0.34f
    const val HOUR_HAND = 0.22f

    /** Minute-tick ring: outer radius and the two tick lengths, as a fraction of the screen width. */
    const val TICK_OUTER = 0.485f
    const val TICK_MINUTE_INNER = 0.465f
    const val TICK_HOUR_INNER = 0.44f

    fun hourHandDegrees(zdt: ZonedDateTime): Float {
        val hours = zdt.hour % 12 + zdt.minute / 60.0 + zdt.second / 3600.0
        return (hours * 30.0).toFloat()
    }

    fun minuteHandDegrees(zdt: ZonedDateTime): Float {
        val minutes = zdt.minute + zdt.second / 60.0
        return (minutes * 6.0).toFloat()
    }

    /** Unit vector of a clock angle (0° = 12 o'clock, clockwise) for [deg] degrees. */
    fun direction(deg: Float): Pair<Float, Float> {
        val rad = Math.toRadians(deg.toDouble())
        return sin(rad).toFloat() to -cos(rad).toFloat()
    }
}
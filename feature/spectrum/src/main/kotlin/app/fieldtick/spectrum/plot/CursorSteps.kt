package app.fieldtick.spectrum.plot

import app.fieldtick.signal.spectrum.EnergyCalibration
import kotlin.math.roundToInt

/**
 * Non-gesture ways to move the plot's crosshair (for TalkBack, switch access and gloves): to the previous or next
 * peak, or one channel at a time. Pure functions so they can be tested without the plot.
 */
object CursorSteps {
    /**
     * The peak energy after ([forward]) or before the cursor, or null when there is none that way. Without a cursor
     * the first peak in the window (forward) or the last one (backward) is chosen, falling back to any peak.
     */
    fun peak(peaksKeV: List<Double>, cursorKeV: Double?, forward: Boolean, windowMin: Double = Double.NaN, windowMax: Double = Double.NaN): Double? {
        val sorted = peaksKeV.filter { it.isFinite() }.sorted()
        if (sorted.isEmpty()) return null
        if (cursorKeV == null) {
            val inWindow = sorted.filter { (windowMin.isNaN() || it >= windowMin) && (windowMax.isNaN() || it <= windowMax) }
            val pool = inWindow.ifEmpty { sorted }
            return if (forward) pool.first() else pool.last()
        }
        // A cursor sitting on a peak (within half a keV) steps past it.
        return if (forward) sorted.firstOrNull { it > cursorKeV + 0.5 } else sorted.lastOrNull { it < cursorKeV - 0.5 }
    }

    /** The energy [delta] channels from [cursorKeV] (null cursor: the window's centre first), clamped to the spectrum. */
    fun channel(cal: EnergyCalibration, channels: Int, cursorKeV: Double?, delta: Int, windowMin: Double, windowMax: Double): Double? {
        if (channels < 2) return null
        val start = cursorKeV ?: ((windowMin + windowMax) / 2).takeIf { it.isFinite() } ?: return null
        val ch = (cal.channel(start) ?: return null).roundToInt()
        val next = (ch + delta).coerceIn(0, channels - 1)
        return cal.energyKeV(next)
    }

    /** Channel number nearest to [keV], for the readout. */
    fun nearestChannel(cal: EnergyCalibration, channels: Int, keV: Double): Int? =
        cal.channel(keV)?.roundToInt()?.takeIf { it in 0 until channels }
}

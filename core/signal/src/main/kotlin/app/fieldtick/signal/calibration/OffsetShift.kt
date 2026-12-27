package app.fieldtick.signal.calibration

import kotlin.math.abs
import kotlin.math.max

/**
 * Plausibility checks of a fitted offset (a0) against the detector's current one. A two-peak refit fixes the offset
 * from two points only, so it can move a lot with a large uncertainty; the wizard says so instead of showing the
 * numbers without comment.
 */
object OffsetShift {
    /** The offset has to move by more than this (and by more than 2σ) to count as a large shift, keV. */
    const val MIN_SHIFT_KEV = 5.0

    /** An offset uncertain by more than this (1σ) is shown prominently, keV. */
    const val UNCERTAIN_SIGMA_KEV = 5.0

    /** The refitted offset differs from [oldA0KeV] by more than max([MIN_SHIFT_KEV], 2σ). */
    fun isLargeShift(oldA0KeV: Double, newA0KeV: Double, sigmaKeV: Double): Boolean {
        if (!oldA0KeV.isFinite() || !newA0KeV.isFinite()) return false
        val sigma = if (sigmaKeV.isFinite()) sigmaKeV else 0.0
        return abs(newA0KeV - oldA0KeV) > max(MIN_SHIFT_KEV, 2 * sigma)
    }

    /** σ(a0) is above [UNCERTAIN_SIGMA_KEV]. */
    fun isUncertain(sigmaKeV: Double): Boolean = sigmaKeV.isFinite() && sigmaKeV > UNCERTAIN_SIGMA_KEV
}

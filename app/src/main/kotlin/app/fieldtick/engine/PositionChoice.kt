package app.fieldtick.engine

import app.fieldtick.model.GeoFix

/**
 * Which position a track point or find gets when the detector has its own GPS
 * ([app.fieldtick.detector.Capability.DEVICE_POSITION], e.g. a bGeigie): the phone's fix, unless it is missing,
 * older than the allowed age, or less accurate than a fresh detector fix.
 */
object PositionChoice {
    /** Typical GPS user-equivalent range error, m: a detector fix's accuracy is estimated as HDOP × this. */
    const val UERE_M = 5.0

    /** HDOP assumed when the detector reports none (→ 25 m, deliberately pessimistic). */
    const val DEFAULT_HDOP = 5.0

    /** Estimated horizontal accuracy (m) of a detector fix with [hdop]. */
    fun accuracyOf(hdop: Double?): Float =
        ((hdop?.takeIf { it.isFinite() && it > 0 } ?: DEFAULT_HDOP) * UERE_M).toFloat()

    data class Chosen(val fix: GeoFix, val fromDetector: Boolean)

    /**
     * @param phone the phone's latest fix (any age; callers apply their own age limits to the result as before)
     * @param detector the detector's latest fix, its [GeoFix.elapsedMs] stamped on receipt
     * @param maxAgeMs a fix older than this is "missing"
     * @return null when there is no fix at all
     */
    fun choose(phone: GeoFix?, detector: GeoFix?, nowElapsed: Long, maxAgeMs: Long): Chosen? {
        fun fresh(f: GeoFix?) = f != null && nowElapsed - f.elapsedMs <= maxAgeMs
        if (!fresh(detector)) return phone?.let { Chosen(it, false) }
        val d = detector!!
        if (!fresh(phone)) return Chosen(d, true)
        val p = phone!!
        // Both fresh: the detector only when the phone's fix is clearly worse.
        return if (p.accuracyM > d.accuracyM) Chosen(d, true) else Chosen(p, false)
    }
}

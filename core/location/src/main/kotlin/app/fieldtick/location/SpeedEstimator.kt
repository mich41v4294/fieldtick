package app.fieldtick.location

import app.fieldtick.model.GeoFix

/**
 * Fills in [GeoFix.speedMps] when the provider reports none (some providers and emulators send no Doppler speed, or a
 * constant 0): the speed is derived from successive fixes (distance over time), smoothed, and only from fixes that pass
 * an accuracy gate and are at least [minIntervalMs] apart. A speed the provider did report (> 0) is kept untouched.
 * Pure and deterministic; feed fixes in time order.
 */
class SpeedEstimator(
    private val minIntervalMs: Long = 1_000,
    private val maxIntervalMs: Long = 15_000,
    private val maxAccuracyM: Float = 40f,
    private val maxPlausibleMps: Double = 90.0,
    private val smoothing: Double = 0.5,
) {
    private var anchor: GeoFix? = null
    private var estimate: Double? = null

    fun reset() {
        anchor = null
        estimate = null
    }

    /** Returns [fix] with a usable speed where one can be derived; otherwise the fix as it came. */
    fun apply(fix: GeoFix): GeoFix {
        val reported = fix.speedMps?.takeIf { it.isFinite() && it > 0f }
        val usable = fix.accuracyM <= maxAccuracyM && fix.lat.isFinite() && fix.lon.isFinite()
        val a = anchor
        if (!usable) return if (reported != null) fix else fix.copy(speedMps = recent(fix))
        if (a == null || fix.elapsedMs <= a.elapsedMs || fix.elapsedMs - a.elapsedMs > maxIntervalMs) {
            anchor = fix
            estimate = reported?.toDouble()
            return if (reported != null) fix else fix.copy(speedMps = estimate?.toFloat() ?: fix.speedMps)
        }
        val dtMs = fix.elapsedMs - a.elapsedMs
        if (dtMs < minIntervalMs) return if (reported != null) fix else fix.copy(speedMps = recent(fix))
        anchor = fix
        // Displacement inside the combined position error is not movement.
        val d = Geo.distanceM(a, fix)
        val noise = (a.accuracyM + fix.accuracyM) / 2.0
        val raw = if (d <= noise * 0.5) 0.0 else d / (dtMs / 1000.0)
        val derived = if (raw.isFinite() && raw <= maxPlausibleMps) raw else null
        val e = estimate
        estimate = when {
            derived == null -> e
            e == null -> derived
            else -> smoothing * derived + (1 - smoothing) * e
        }
        return if (reported != null) fix else fix.copy(speedMps = estimate?.toFloat() ?: fix.speedMps)
    }

    private fun recent(fix: GeoFix): Float? = estimate?.toFloat() ?: fix.speedMps
}

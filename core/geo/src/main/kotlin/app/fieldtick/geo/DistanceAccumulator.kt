package app.fieldtick.geo

import kotlin.math.hypot

/**
 * Tuning for [DistanceAccumulator]. The defaults suit a phone GNSS fix stream (1 Hz) for walking and driving.
 *
 * Why these numbers: a fix reporting accuracy `a` (68 % radius) wanders by roughly `1.2 a` per axis, so two fixes of the
 * same spot are `~1.7 a` apart on average and rarely more than `3.5 a`. Gating at `2.5 × sqrt(a1² + a2²)` (= 3.5 a for
 * equal accuracies) plus a two-fix confirmation makes a spurious hop of a stationary receiver very unlikely, while a
 * walker at 1.2 m/s covers the usual gate (~20 m at 5 m accuracy) in under 20 s, so nothing is lost but the last
 * partial gate at the end of the track.
 */
data class DistanceFilterConfig(
    /** Fixes reporting a worse (larger) horizontal accuracy than this are ignored. Fixes without accuracy are kept. */
    val maxAccuracyM: Double = 50.0,
    /** Floor of the movement gate: a fix closer than this to the anchor never counts (jitter floor). */
    val minStepM: Double = 8.0,
    /** The gate is at least `factor × sqrt(anchorAccuracy² + fixAccuracy²)`. */
    val accuracyFactor: Double = 2.5,
    /** Accuracy assumed for a fix that reports none (imported GPX, CSV): 3 m, so the gate is [minStepM]-dominated. */
    val fallbackAccuracyM: Double = 3.0,
    /** A reported (Doppler) speed below this, with a displacement under [DOPPLER_TRUST_GATES] gates, means standing still. */
    val stationarySpeedMps: Double = 0.5,
    /** A reported speed at or above this makes a displacement beyond the gate count at once (no confirmation fix). */
    val movingSpeedMps: Double = 1.0,
    /**
     * A reported speed at or above this (11 km/h: faster than walking, jitter never reads this) counts every step beyond
     * [minStepM] at once, so a car's distance has no confirmation lag.
     */
    val trustedSpeedMps: Double = 3.0,
    /** Implied speed above this (after subtracting both accuracies) is an impossible jump and rejected. */
    val maxSpeedMps: Double = 30.0,
    /** After this many consecutive impossible jumps the anchor is assumed wrong and re-seeded at the newest fix. */
    val outlierResetCount: Int = 3,
) {
    companion object {
        /** Walking (30 m/s = 108 km/h ceiling). */
        val WALK = DistanceFilterConfig()

        /** Driving: faster ceiling (the car tracker does its own gap and glitch handling and passes [Double.POSITIVE_INFINITY]). */
        val DRIVE = DistanceFilterConfig(maxAccuracyM = 30.0, maxSpeedMps = 70.0)

        const val DOPPLER_TRUST_GATES: Double = 4.0
    }
}

/**
 * Pure, deterministic travelled-distance accumulator that ignores GNSS jitter.
 *
 * It is **anchor based**, not fix to fix: distance is only added when a fix is farther from the last accepted anchor than the
 * movement gate `max(minStepM, accuracyFactor × sqrt(accAnchor² + accFix²))`; the anchor then moves to that fix. A stationary
 * receiver wandering inside the gate therefore adds nothing however long it sits, while a slow walker still accumulates
 * (the gate is crossed eventually and the straight chord between anchors is added). Further rules:
 *
 * - fixes with a poor accuracy ([DistanceFilterConfig.maxAccuracyM]) or a non-finite position are ignored;
 * - a displacement beyond the gate must be confirmed by the next fix also being beyond the gate from the anchor, unless the
 *   jump is large (>= 3 gates) or the reported speed says "moving"; a lone spike is dropped;
 * - a reported speed below [DistanceFilterConfig.stationarySpeedMps] with a modest displacement is stationary;
 * - an implied speed above [DistanceFilterConfig.maxSpeedMps] is an impossible jump and is rejected.
 *
 * Fixes without an accuracy (imports) fall back to [DistanceFilterConfig.fallbackAccuracyM], i.e. effectively the
 * minimum-step rule. Not thread-safe.
 */
class DistanceAccumulator(private val config: DistanceFilterConfig = DistanceFilterConfig()) {
    private var anchorLat = 0.0
    private var anchorLon = 0.0
    private var anchorAcc = 0.0
    private var anchorT = 0L
    private var hasAnchor = false

    private var hasPending = false
    private var outlierStreak = 0
    private var lastT = Long.MIN_VALUE

    /** Accumulated distance in metres. */
    var distanceM: Double = 0.0
        private set

    /**
     * Feeds one fix ([tMs] on any monotonic or wall clock, milliseconds) and returns the metres it added (0 when it was
     * ignored, absorbed as jitter, or is waiting for confirmation). Out-of-order fixes are ignored.
     */
    fun add(tMs: Long, lat: Double, lon: Double, accuracyM: Double? = null, speedMps: Double? = null): Double {
        if (!lat.isFinite() || !lon.isFinite()) return 0.0
        if (tMs <= lastT) return 0.0
        val acc = accuracyM?.takeIf { it.isFinite() && it >= 0.0 }
        if (acc != null && acc > config.maxAccuracyM) return 0.0
        lastT = tMs
        val a = acc ?: config.fallbackAccuracyM
        val speed = speedMps?.takeIf { it.isFinite() && it >= 0.0 }

        if (!hasAnchor) {
            setAnchor(tMs, lat, lon, a)
            return 0.0
        }
        val d = Geo.distanceM(anchorLat, anchorLon, lat, lon)
        val dtS = (tMs - anchorT) / 1000.0
        val excess = d - anchorAcc - a
        if (dtS > 0 && excess > 0 && excess / dtS > config.maxSpeedMps) {
            hasPending = false
            if (++outlierStreak >= config.outlierResetCount) setAnchor(tMs, lat, lon, a)
            return 0.0
        }
        outlierStreak = 0

        val gate = maxOf(config.minStepM, config.accuracyFactor * hypot(anchorAcc, a))
        val trustedMoving = speed != null && speed >= config.trustedSpeedMps && d >= config.minStepM
        if (d < gate && !trustedMoving) {
            hasPending = false
            return 0.0
        }
        if (speed != null && speed < config.stationarySpeedMps && d < DistanceFilterConfig.DOPPLER_TRUST_GATES * gate) {
            hasPending = false
            return 0.0
        }
        val immediate = trustedMoving || d >= 3.0 * gate || (speed != null && speed >= config.movingSpeedMps)
        if (!immediate && !hasPending) {
            hasPending = true
            return 0.0
        }
        hasPending = false
        distanceM += d
        setAnchor(tMs, lat, lon, a)
        return d
    }

    /** Forgets the anchor (after a data gap or a break in the track) without touching the accumulated distance. */
    fun restart() {
        hasAnchor = false
        hasPending = false
        outlierStreak = 0
    }

    /** Clears everything, including the distance. */
    fun reset() {
        restart()
        distanceM = 0.0
        lastT = Long.MIN_VALUE
    }

    private fun setAnchor(tMs: Long, lat: Double, lon: Double, acc: Double) {
        anchorLat = lat; anchorLon = lon; anchorAcc = acc; anchorT = tMs
        hasAnchor = true
        hasPending = false
        outlierStreak = 0
    }

    companion object {
        /** Distance of an already recorded fix sequence: (timeMs, lat, lon, accuracyM or null) in time order. */
        fun <T> distanceOf(
            fixes: Iterable<T>,
            config: DistanceFilterConfig = DistanceFilterConfig(),
            timeMs: (T) -> Long,
            lat: (T) -> Double?,
            lon: (T) -> Double?,
            accuracyM: (T) -> Double?,
        ): Double {
            val acc = DistanceAccumulator(config)
            for (f in fixes) {
                val la = lat(f) ?: continue
                val lo = lon(f) ?: continue
                acc.add(timeMs(f), la, lo, accuracyM(f))
            }
            return acc.distanceM
        }
    }
}

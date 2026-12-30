package app.fieldtick.location

import app.fieldtick.geo.DistanceAccumulator
import app.fieldtick.geo.DistanceFilterConfig
import app.fieldtick.model.GeoFix

/** Tuning for [TrackBuilder]. Defaults suit walking prospecting with a phone in a pocket. */
data class TrackConfig(
    /** Fixes with a worse (larger) horizontal accuracy than this are ignored entirely. A NaN accuracy means "unknown" and is kept. */
    val maxAccuracyM: Float = app.fieldtick.geo.FixQuality.TRACK_RECORDING_AND_HEAT_M,
    /** Minimum displacement from the last anchor before distance is added (jitter floor, see [DistanceFilterConfig]). */
    val minStepM: Double = DistanceFilterConfig.WALK.minStepM,
    /** Displacement must also exceed `factor × sqrt(anchorAccuracy² + fixAccuracy²)` before it counts. */
    val accuracyStepFactor: Double = DistanceFilterConfig.WALK.accuracyFactor,
    /** Implied speeds above this (after subtracting both accuracies) are treated as outliers. 30 m/s ≈ 108 km/h. */
    val maxSpeedMps: Double = 30.0,
    /** After this many consecutive outliers the anchor is assumed bad and re-seeded at the newest fix. */
    val outlierResetCount: Int = 3,
    /** Window for the derived speed estimate when the fix carries no Doppler speed. */
    val speedWindowMs: Long = 10_000,
)

/** Result of feeding one fix to [TrackBuilder.add]. */
sealed interface TrackStep {
    /** Fix moved the anchor; [segmentM] was added to the distance. */
    data class Moved(val segmentM: Double) : TrackStep
    /** Fix accepted as position but within the jitter radius of the anchor; no distance added. */
    data object Jitter : TrackStep
    /** First good fix, or anchor re-seeded after repeated outliers. No distance added. */
    data object Anchored : TrackStep
    /** Not newer than the previous fix (same fix seen twice, or out of order). */
    data object Duplicate : TrackStep
    /** Accuracy worse than [TrackConfig.maxAccuracyM]. */
    data object PoorAccuracy : TrackStep
    /** Physically implausible jump. */
    data object Outlier : TrackStep
}

/** Immutable view of the track state, convenient for StateFlow/UI. */
data class TrackSnapshot(
    val distanceM: Double,
    /** Best current speed estimate (Doppler if available, else derived), m/s; null when unknown. */
    val speedMps: Double?,
    /** Last fix that passed the accuracy/outlier gates. */
    val lastGoodFix: GeoFix?,
    val goodFixes: Int,
    val rejectedFixes: Int,
)

/**
 * Pure, deterministic track distance/speed accumulator.
 *
 * Algorithm:
 * 1. Drop fixes not newer than the last seen fix ([TrackStep.Duplicate]) — callers may feed the
 *    "latest fix" alongside every 2 Hz sample, so duplicates are normal.
 * 2. Drop fixes with accuracy worse than [TrackConfig.maxAccuracyM].
 * 3. Outlier test against the last good fix: `(d − accA − accB) / dt > maxSpeedMps` ⇒ reject. After
 *    [TrackConfig.outlierResetCount] consecutive rejections the old anchor is presumed wrong and the
 *    newest fix becomes the anchor (no distance added for the jump).
 * 4. Jitter gate: the shared [DistanceAccumulator] (`:core:geo`) adds distance only once the displacement from the
 *    anchor exceeds `max(minStepM, accuracyStepFactor × sqrt(accAnchor² + accFix²))` and the next fix confirms it (or
 *    the Doppler speed says moving); a reported speed under 0.5 m/s means standing. Standing still therefore
 *    accumulates ~0 m even with a wandering GNSS solution, and a slow walk still counts.
 *
 * Not thread-safe; feed it from one coroutine.
 */
class TrackBuilder(private val config: TrackConfig = TrackConfig()) {
    private var anchor: GeoFix? = null
    private var lastGood: GeoFix? = null
    private var lastSeenElapsedMs: Long = Long.MIN_VALUE
    private var outlierStreak = 0
    private val window = ArrayDeque<GeoFix>()
    private val accumulator = DistanceAccumulator(
        DistanceFilterConfig(
            maxAccuracyM = Double.MAX_VALUE,
            minStepM = config.minStepM,
            accuracyFactor = config.accuracyStepFactor,
            maxSpeedMps = Double.POSITIVE_INFINITY,
        ),
    )

    /** Accumulated distance, metres. */
    var distanceM: Double = 0.0
        private set
    var goodFixes: Int = 0
        private set
    var rejectedFixes: Int = 0
        private set

    /** Last fix that passed the gates (the best "where am I" answer). */
    val lastGoodFix: GeoFix? get() = lastGood

    /** Doppler speed of the last good fix if present, otherwise displacement over the speed window. */
    val speedMps: Double?
        get() {
            val last = lastGood ?: return null
            last.speedMps?.let { return it.toDouble() }
            val first = window.firstOrNull() ?: return null
            val dt = (last.elapsedMs - first.elapsedMs) / 1000.0
            if (dt < 1.0) return null
            return first.distanceTo(last) / dt
        }

    /** Feeds one fix and reports what happened to it. */
    fun add(fix: GeoFix): TrackStep {
        if (fix.elapsedMs <= lastSeenElapsedMs) return TrackStep.Duplicate
        lastSeenElapsedMs = fix.elapsedMs

        if (!(fix.accuracyM.isNaN() || fix.accuracyM <= config.maxAccuracyM) || !fix.lat.isFinite() || !fix.lon.isFinite()) {
            rejectedFixes++
            return TrackStep.PoorAccuracy
        }

        val prev = lastGood
        if (prev != null) {
            val dt = (fix.elapsedMs - prev.elapsedMs) / 1000.0
            val d = prev.distanceTo(fix)
            val excess = d - (prev.accuracyM.takeIf { it.isFinite() } ?: 0f) - (fix.accuracyM.takeIf { it.isFinite() } ?: 0f)
            if (dt > 0 && excess > 0 && excess / dt > config.maxSpeedMps) {
                outlierStreak++
                if (outlierStreak < config.outlierResetCount) {
                    rejectedFixes++
                    return TrackStep.Outlier
                }
                // Repeatedly "impossible" relative to the old position: the old position was the outlier.
                reseed(fix)
                return TrackStep.Anchored
            }
        }
        outlierStreak = 0
        accept(fix)

        val first = anchor == null
        anchor = fix
        val step = accumulator.add(
            fix.elapsedMs, fix.lat, fix.lon, fix.accuracyM.takeIf { it.isFinite() }?.toDouble(), fix.speedMps?.toDouble(),
        )
        distanceM = accumulator.distanceM
        return when {
            first -> TrackStep.Anchored
            step > 0.0 -> TrackStep.Moved(step)
            else -> TrackStep.Jitter
        }
    }

    /** Immutable copy of the current state. */
    fun snapshot(): TrackSnapshot = TrackSnapshot(distanceM, speedMps, lastGood, goodFixes, rejectedFixes)

    /** Clears everything, including distance. */
    fun reset() {
        anchor = null
        lastGood = null
        lastSeenElapsedMs = Long.MIN_VALUE
        outlierStreak = 0
        window.clear()
        accumulator.reset()
        distanceM = 0.0
        goodFixes = 0
        rejectedFixes = 0
    }

    private fun reseed(fix: GeoFix) {
        outlierStreak = 0
        window.clear()
        accept(fix)
        accumulator.restart()
        accumulator.add(fix.elapsedMs, fix.lat, fix.lon, fix.accuracyM.takeIf { it.isFinite() }?.toDouble(), fix.speedMps?.toDouble())
        anchor = fix
    }

    private fun accept(fix: GeoFix) {
        goodFixes++
        lastGood = fix
        window.addLast(fix)
        while (window.size > 1 && fix.elapsedMs - window.first().elapsedMs > config.speedWindowMs) {
            window.removeFirst()
        }
    }

    companion object {
        /** Convenience: total gated distance of an already-recorded fix sequence. */
        fun distanceOf(fixes: Iterable<GeoFix>, config: TrackConfig = TrackConfig()): Double {
            val b = TrackBuilder(config)
            fixes.forEach { b.add(it) }
            return b.distanceM
        }
    }
}

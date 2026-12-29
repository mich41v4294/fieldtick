package app.fieldtick.model.coverage

import app.fieldtick.geo.Geo

/** How fast the walker moves relative to the coverage rules ([CoverageParams.speedFactor]). */
enum class Pace {
    /** Unknown (no recent movement data) or at walking pace: the full footprint counts. */
    NORMAL,

    /** Faster than [CoverageParams.fullSpeedMps]: the covered strip is narrower. */
    FAST,

    /** At or above [CoverageParams.maxSpeedMps]: this ground is not counted at all. */
    TOO_FAST,
}

/**
 * Smoothed ground speed from a stream of fixes, the same way the coverage marker reads it (displacement over a window,
 * so 1 Hz GNSS jitter is not a sprint). Pure: time is passed in.
 */
class PaceTracker(
    private val params: CoverageParams = CoverageParams(),
    private val windowMs: Long = params.speedWindowMs,
    private val maxAgeMs: Long = params.maxGapMs,
) {
    private class Fix(val tMs: Long, val p: GeoPoint)

    private val recent = ArrayDeque<Fix>()

    /** Latest smoothed speed in m/s, null without two fixes inside the window. */
    var speedMps: Double? = null
        private set

    private var lastMs = Long.MIN_VALUE

    fun add(tMs: Long, lat: Double, lon: Double) {
        val p = GeoPoint(lat, lon)
        if (!p.isUsable) return
        if (recent.isNotEmpty() && (tMs <= lastMs || tMs - lastMs > maxAgeMs)) recent.clear()
        recent.addLast(Fix(tMs, p))
        lastMs = tMs
        while (recent.size > 1 && tMs - recent.first().tMs > windowMs) recent.removeFirst()
        val ref = recent.first()
        val dt = (tMs - ref.tMs) / 1000.0
        speedMps = if (recent.size < 2 || dt <= 0.0) null else Geo.distanceM(ref.p, p) / dt
    }

    /** The pace as of [nowMs]; NORMAL when the last fix is older than the maximum age. */
    fun paceAt(nowMs: Long): Pace {
        val v = speedMps ?: return Pace.NORMAL
        if (nowMs - lastMs > maxAgeMs) return Pace.NORMAL
        return when {
            v >= params.maxSpeedMps -> Pace.TOO_FAST
            v > params.fullSpeedMps -> Pace.FAST
            else -> Pace.NORMAL
        }
    }
}

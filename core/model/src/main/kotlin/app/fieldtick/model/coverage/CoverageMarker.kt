package app.fieldtick.model.coverage

import app.fieldtick.geo.Geo

/**
 * What "this ground has been scanned" means.
 *
 * @property footprintRadiusM radius around the detector within which a source of interest would be noticed while
 *   walking at a normal pace (default 3 m: a 6 m wide strip, wider than the 4 m default line spacing so
 *   neighbouring lines overlap by 2 m). A scintillation detector sees a bare source a few metres away; this is a prospecting
 *   convention, not a physics limit, so it is a user setting.
 * @property maxAccuracyM fixes with a worse horizontal accuracy are ignored (the position could be anywhere in a
 *   large circle, marking cells would be a lie).
 * @property fullSpeedMps up to this speed the full footprint counts (walking pace, 1.8 m/s = 6.5 km/h).
 * @property maxSpeedMps from this speed up nothing counts (running, a car); between the two the footprint shrinks
 *   linearly to [minRadiusFraction] of the full radius: "too fast = partial coverage".
 * @property maxGapMs a longer pause between two fixes is a gap, not a walk: nothing is drawn between them.
 * @property maxJumpM likewise for a jump (GNSS glitch, a recording resumed elsewhere).
 * @property speedWindowMs speed is the displacement over this window, not between two samples, so 3-5 m of
 *   GNSS jitter at 1 Hz does not read as a sprint.
 */
data class CoverageParams(
    val footprintRadiusM: Double = DEFAULT_FOOTPRINT_M,
    val maxAccuracyM: Float = app.fieldtick.geo.FixQuality.PEAK_AND_AREA_M,
    val fullSpeedMps: Double = 1.8,
    val maxSpeedMps: Double = 3.5,
    val minRadiusFraction: Double = 0.4,
    val maxGapMs: Long = 10_000,
    val maxJumpM: Double = 60.0,
    val speedWindowMs: Long = 5_000,
) {
    /** 1 at or below [fullSpeedMps], 0 at or above [maxSpeedMps], linear in between from 1 down to [minRadiusFraction]. */
    fun speedFactor(speedMps: Double): Double = when {
        !speedMps.isFinite() -> 1.0
        speedMps <= fullSpeedMps -> 1.0
        speedMps >= maxSpeedMps -> 0.0
        else -> 1.0 - (1.0 - minRadiusFraction) * ((speedMps - fullSpeedMps) / (maxSpeedMps - fullSpeedMps))
    }

    companion object {
        /**
         * The road corridor of a car survey (docs/design/CAR_MODE.md): a 20 m wide strip (10 m radius) at full width up
         * to 80 km/h, shrinking linearly to 40 % just below 130 km/h, nothing from 130 km/h. Walking defaults are
         * unchanged; the repository uses this only for sessions marked as drives.
         */
        val DRIVE = CoverageParams(
            footprintRadiusM = 10.0,
            maxAccuracyM = 20f,
            fullSpeedMps = 80 / 3.6,
            maxSpeedMps = 130 / 3.6,
            minRadiusFraction = 0.4,
            maxGapMs = 10_000,
            maxJumpM = 150.0,
            speedWindowMs = 5_000,
        )

        const val DEFAULT_FOOTPRINT_M = 3.0
        const val MIN_FOOTPRINT_M = 1.0
        const val MAX_FOOTPRINT_M = 10.0
    }
}

/**
 * Turns a stream of GNSS fixes of ONE recording into newly covered grid cells. Deterministic and pure (no clocks):
 * the same fixes give the same cells, live or replayed from stored samples.
 *
 * Each fix stamps a capsule from the previous fix (so walking between two 1 Hz fixes leaves no holes) with the
 * radius scaled by [CoverageParams.speedFactor] of the smoothed speed. Cells already returned by this instance are
 * not returned again.
 */
class CoverageMarker(val params: CoverageParams = CoverageParams()) {
    private class Fix(val tMs: Long, val p: GeoPoint)

    private val recent = ArrayDeque<Fix>()
    private val seen = HashSet<Long>()

    /** Number of distinct cells covered so far by this instance. */
    val coveredCount: Int get() = seen.size

    /** Forget the previous fix (a new recording starts) but keep the covered set. */
    fun breakTrack() = recent.clear()

    /**
     * Remembers a fix as history only (to know the speed and the previous position when resuming in the middle of
     * a recording) without marking anything.
     */
    fun observe(tMs: Long, lat: Double, lon: Double, accuracyM: Float?) {
        val p = GeoPoint(lat, lon)
        if (usable(p, accuracyM)) push(Fix(tMs, p))
    }

    /** Processes a fix and returns the cells that became covered by it (possibly empty, never null). */
    fun onFix(tMs: Long, lat: Double, lon: Double, accuracyM: Float?): LongArray {
        val p = GeoPoint(lat, lon)
        if (!usable(p, accuracyM)) return EMPTY
        val prev = recent.lastOrNull()
        val out = LinkedHashSet<Long>()
        val full = params.footprintRadiusM
        if (prev == null || tMs <= prev.tMs || tMs - prev.tMs > params.maxGapMs ||
            Geo.distanceM(prev.p, p) > params.maxJumpM
        ) {
            recent.clear()
            // No speed known (first fix, after a gap): count the spot itself.
            GridStamp.disc(p, full, out)
        } else {
            val speed = speedWithWindow(tMs, p)
            val f = params.speedFactor(speed)
            if (f > 0.0) GridStamp.capsule(prev.p, p, full * f, out)
        }
        push(Fix(tMs, p))
        if (out.isEmpty()) return EMPTY
        val fresh = LongArray(out.size)
        var n = 0
        for (c in out) if (seen.add(c)) fresh[n++] = c
        return if (n == fresh.size) fresh else fresh.copyOf(n)
    }

    private fun speedWithWindow(tMs: Long, p: GeoPoint): Double {
        // Oldest retained fix not older than the window; falls back to the previous fix.
        val ref = recent.firstOrNull { tMs - it.tMs <= params.speedWindowMs } ?: recent.last()
        val dt = (tMs - ref.tMs) / 1000.0
        if (dt <= 0.0) return 0.0
        return Geo.distanceM(ref.p, p) / dt
    }

    private fun push(f: Fix) {
        recent.addLast(f)
        while (recent.size > 1 && f.tMs - recent.first().tMs > params.speedWindowMs) recent.removeFirst()
    }

    private fun usable(p: GeoPoint, accuracyM: Float?): Boolean =
        p.isUsable && (accuracyM == null || !accuracyM.isFinite() || accuracyM <= params.maxAccuracyM)

    private companion object {
        val EMPTY = LongArray(0)
    }
}

/** Convenience stamps used by [CoverageMarker]. */
internal object GridStamp {
    fun disc(p: GeoPoint, radiusM: Double, out: MutableCollection<Long>) {
        CoverageGrid.stampCapsule(p, p, radiusM, out)
    }

    fun capsule(a: GeoPoint, b: GeoPoint, radiusM: Double, out: MutableCollection<Long>) {
        CoverageGrid.stampCapsule(a, b, radiusM, out)
    }
}

package app.fieldtick.data

/** Shared session statistics maths (live recorder and crash recovery must agree). */
internal object SessionMath {
    /**
     * Dose (µSv) accumulated between two readings by the trapezoid rule over µSv/h.
     * dt = min(monotonic delta, wall delta) when both advanced — robust both to wall-clock jumps (NTP/GNSS
     * time sync) and to readings delivered in batches that share one monotonic timestamp but are spread
     * in wall time; otherwise whichever clock advanced. Intervals ≤ 0 or longer than [maxGapMs]
     * (link outage) contribute nothing, as do non-finite rates.
     */
    fun doseIncrement(
        prevElapsedMs: Long, prevWallMs: Long, prevRate: Double,
        curElapsedMs: Long, curWallMs: Long, curRate: Double,
        maxGapMs: Long,
    ): Double {
        if (!prevRate.isFinite() || !curRate.isFinite()) return 0.0
        val e = curElapsedMs - prevElapsedMs
        val w = curWallMs - prevWallMs
        val dt = when {
            e > 0 && w > 0 -> minOf(e, w)
            e > 0 -> e
            else -> w
        }
        if (dt <= 0 || dt > maxGapMs) return 0.0
        return (prevRate + curRate) / 2.0 * dt / 3_600_000.0
    }
}

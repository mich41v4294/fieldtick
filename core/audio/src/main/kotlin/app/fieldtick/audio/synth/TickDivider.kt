package app.fieldtick.audio.synth

/**
 * Automatic tick divider with hysteresis: "1 tick per N counts", N a power of two.
 *
 * Above roughly [upTicksPerS] ticks per second individual ticks blur into noise, so the divider
 * doubles until the tick rate is readable again. It halves only when the *divided* rate has
 * stayed below [downTicksPerS] continuously for [downDwellMs], so it doesn't flap
 * at the boundary. The thresholds are asymmetric: after doubling at 32 tick/s the divided rate
 * is about 16, comfortably above the 12 needed to halve again.
 *
 * Going **up** is immediate (a sudden hot spot must never produce a smeared buzz); going
 * **down** is delayed.
 *
 * Not thread-safe; owned by the render thread.
 */
class TickDivider(
    val upTicksPerS: Double = 32.0,
    val downTicksPerS: Double = 12.0,
    val downDwellMs: Long = 1_500,
    val maxDivider: Int = 1 shl 14,
) {
    init {
        require(downTicksPerS * 2 < upTicksPerS) { "hysteresis band too narrow" }
    }

    /** Current divider (1, 2, 4, ...). */
    var divider: Int = 1
        private set

    private var belowSinceMs: Long? = null

    /**
     * Feeds the current count rate and returns the (possibly new) divider.
     * @param rateCps counts per second, undivided.
     * @param nowMs a monotonic clock, used only for the down-switch dwell time.
     */
    fun update(rateCps: Double, nowMs: Long): Int {
        if (rateCps.isNaN() || rateCps < 0) return divider
        while (rateCps / divider > upTicksPerS && divider < maxDivider) divider *= 2
        if (divider > 1 && rateCps / divider < downTicksPerS) {
            val since = belowSinceMs ?: nowMs.also { belowSinceMs = it }
            if (nowMs - since >= downDwellMs) {
                divider /= 2
                belowSinceMs = nowMs // the next halving needs another full dwell
            }
        } else {
            belowSinceMs = null
        }
        return divider
    }

    /** Returns to divider 1, as at start-up. */
    fun reset() {
        divider = 1
        belowSinceMs = null
    }
}

package app.fieldtick.data.doselog

/**
 * Decides which readings of the detector's accumulated-dose counter are written to a session as `device_dose`
 * events: the first one, a drop (reset or wraparound) at once, otherwise at most one per [minIntervalMs], and
 * [last] gives the final reading to write when the session stops. A few events per hour are enough for [DoseMath.counter]:
 * only the differences matter, and the counter keeps counting through link outages.
 */
class DeviceDoseTracker(private val minIntervalMs: Long = 120_000L) {
    private var recorded: Double? = null
    private var recordedWallMs = 0L
    private var seen: Double? = null
    private var seenWallMs = 0L

    /** Returns the value to write as an event now, or null. Non-finite and negative readings are ignored. */
    fun offer(microSv: Double?, wallMs: Long): Double? {
        if (microSv == null || !microSv.isFinite() || microSv < 0.0) return null
        seen = microSv
        seenWallMs = wallMs
        val r = recorded
        val write = r == null || microSv < r || (microSv > r && wallMs - recordedWallMs >= minIntervalMs)
        if (!write) return null
        recorded = microSv
        recordedWallMs = wallMs
        return microSv
    }

    /** The newest reading if it was not written yet (value and time), else null; marks it written. */
    fun last(): Pair<Double, Long>? {
        val v = seen ?: return null
        if (v == recorded) return null
        recorded = v
        recordedWallMs = seenWallMs
        return v to seenWallMs
    }
}

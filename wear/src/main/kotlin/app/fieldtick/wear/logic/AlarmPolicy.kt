package app.fieldtick.wear.logic

import app.fieldtick.model.AlarmLevel

/** Watch-side alarm presentation rules. */
object AlarmPolicy {
    /** Re-vibrate an unacknowledged serious alarm this often while the guard runs. */
    const val REPEAT_MS = 30_000L

    /** Levels that take over the screen (full-screen intent) and must be acknowledged. */
    fun isSerious(level: AlarmLevel): Boolean =
        level == AlarmLevel.WARNING || level == AlarmLevel.DANGER || level == AlarmLevel.CONNECTION_LOST

    fun shouldRepeat(level: AlarmLevel, acked: Boolean, lastBuzzElapsed: Long, nowElapsed: Long): Boolean =
        isSerious(level) && !acked && nowElapsed - lastBuzzElapsed >= REPEAT_MS

    /** Total length of a vibration pattern (ms), used to keep Geiger pulses from cutting it off. */
    fun patternDurationMs(pattern: LongArray): Long = pattern.sum()
}

/**
 * Rate-limits a text status (Ongoing Activity) so we don't re-post the notification every second. A change of
 * [kind] (e.g. live value → "phone silent") is posted at once; a new text of the same kind waits for the interval,
 * which the caller may lengthen while nobody can see it (screen off).
 */
class StatusThrottle(private val minIntervalMs: Long = 5_000) {
    private var lastText: String? = null
    private var lastKind: Any? = null
    private var lastAt = Long.MIN_VALUE / 2

    /** Returns true (and records it) if [text] should be published at [nowMs]. */
    fun offer(text: String, nowMs: Long, kind: Any? = null, intervalMs: () -> Long = { minIntervalMs }): Boolean {
        if (text == lastText) return false
        if (kind == lastKind && nowMs - lastAt < intervalMs()) return false
        lastText = text
        lastKind = kind
        lastAt = nowMs
        return true
    }

    fun reset() {
        lastText = null
        lastKind = null
        lastAt = Long.MIN_VALUE / 2
    }
}

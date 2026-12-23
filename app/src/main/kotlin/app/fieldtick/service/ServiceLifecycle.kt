package app.fieldtick.service

/**
 * When to renew the session wake lock. Its timeout ([RadiacodeService.MAX_SESSION_MS]) is a safety cap against
 * a leaked lock, not a session limit: while a survey runs it is re-acquired every [intervalMs], so a long day
 * in the field never loses the CPU (and with it the alarms) when the first timeout would have expired.
 */
internal class WakeLockRenewal(private val intervalMs: Long, startMs: Long) {
    private var lastMs = startMs

    /** True (and remembered) when the lock should be re-acquired now. */
    fun due(nowMs: Long, surveyRunning: Boolean): Boolean {
        if (!surveyRunning || nowMs - lastMs < intervalMs) return false
        lastMs = nowMs
        return true
    }
}

/**
 * Whether the service may stop when a survey stop finished. A stop takes a while (recording flush, the watch's
 * session-ended frame); a start that arrives meanwhile must keep the service, and anything else — an alarm
 * acknowledgement, a repeated stop — must not keep a foreground service without a survey alive.
 * Main thread only (both [RadiacodeService.onStartCommand] and the stop completion run there).
 */
internal class StopGate {
    private var startedSinceStop = false

    fun onStopRequested() {
        startedSinceStop = false
    }

    /** A survey start reached the service (not an acknowledgement or a stop). */
    fun onStartRequested() {
        startedSinceStop = true
    }

    fun shouldStop(engineRunning: Boolean): Boolean = !startedSinceStop && !engineRunning
}

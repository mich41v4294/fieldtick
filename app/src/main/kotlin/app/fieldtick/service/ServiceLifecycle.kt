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
 * Whether the service may stop after a survey stop. A stop takes a while (recording flush, the watch's
 * session-ended frame); a survey start that arrives meanwhile must keep the service, and anything else — an
 * alarm acknowledgement, a repeated stop — must not keep a foreground service without a survey alive.
 *
 * The service asks [shouldFinish] when the stop completes **and** on every later command, then calls
 * `stopSelfResult(latestStartId)`: a command issued but not yet delivered makes that fail, and its delivery
 * asks again (so a start is never lost and an acknowledgement never leaves a zombie service).
 * Main thread only (both `onStartCommand` and the stop completion run there).
 */
internal class StopGate {
    private var stopPending = false
    private var stopDone = false
    private var startedSinceStop = false

    fun onStopRequested() {
        stopPending = true
        stopDone = false
        startedSinceStop = false
    }

    /** The engine finished the stop (recording closed, watch told). */
    fun onStopCompleted() {
        stopDone = true
    }

    /** A survey start reached the service (not an acknowledgement or a stop). */
    fun onStartRequested() {
        startedSinceStop = true
    }

    fun shouldFinish(engineRunning: Boolean): Boolean = stopPending && stopDone && !startedSinceStop && !engineRunning

    /** The service is stopping. */
    fun onFinished() {
        stopPending = false
    }
}

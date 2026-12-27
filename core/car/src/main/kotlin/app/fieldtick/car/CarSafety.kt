package app.fieldtick.car

/**
 * Driver-distraction lock (docs/design/CAR_MODE.md). Locked while the car moves at [lockKmh] or faster; unlocks only
 * after the speed stayed below [unlockKmh] for [unlockHoldMs]. An unknown speed never unlocks (no evidence of
 * standing still). Passenger mode lifts the lock; Stop, Mark spot, mute and the engine's alarms are never blocked.
 */
class MotionLock(
    private val lockKmh: Double = 10.0,
    private val unlockKmh: Double = 7.0,
    private val unlockHoldMs: Long = 3_000,
) {
    private var moving = false
    private var slowSinceMs: Long? = null

    /** Feeds the windowed speed (null = unknown) and returns whether the motion lock is active. */
    fun onSpeed(nowMs: Long, speedMps: Double?): Boolean {
        if (speedMps == null || !speedMps.isFinite()) return moving
        val kmh = speedMps * 3.6
        if (kmh >= lockKmh) {
            moving = true
            slowSinceMs = null
        } else if (moving) {
            if (kmh < unlockKmh) {
                val since = slowSinceMs ?: nowMs.also { slowSinceMs = it }
                if (nowMs - since >= unlockHoldMs) {
                    moving = false
                    slowSinceMs = null
                }
            } else {
                slowSinceMs = null
            }
        }
        return moving
    }

    val isMoving: Boolean get() = moving

    /** The lock the UI applies: moving and not in passenger mode. */
    fun locked(passenger: Boolean): Boolean = moving && !passenger
}

/** What the user chose about the auto-enter suggestion; persisted by the host. */
data class SuggestionMemory(val never: Boolean = false, val dismissedAtMs: List<Long> = emptyList())

/**
 * "Looks like you are driving: open car mode?" Pure and clock-free. The suggestion is a question only: the host shows a
 * banner and never starts a drive or changes the screen by itself.
 *
 * Raised when (the car-connection signal OR speed above [speedKmh] for [speedHoldMs]) AND a detector is connected AND
 * car mode is not already open AND the user has not chosen "never", dismissed it in the last [snoozeMs], or dismissed it
 * [maxDismissalsPerDay] times in the last 24 h.
 */
class CarContextDetector(
    private val speedKmh: Double = 25.0,
    private val speedHoldMs: Long = 60_000,
    private val snoozeMs: Long = 30 * 60_000L,
    private val maxDismissalsPerDay: Int = 3,
    memory: SuggestionMemory = SuggestionMemory(),
) {
    private var never = memory.never
    private val dismissals = ArrayList(memory.dismissedAtMs)
    private var fastSinceMs: Long? = null
    private var carConnected = false

    fun onSpeed(nowMs: Long, speedMps: Double?) {
        if (speedMps != null && speedMps.isFinite() && speedMps * 3.6 > speedKmh) {
            if (fastSinceMs == null) fastSinceMs = nowMs
        } else if (speedMps != null && speedMps.isFinite()) {
            fastSinceMs = null
        }
        // An unknown speed neither starts nor resets the hold: a short GPS dropout must not postpone the question.
    }

    fun onCarConnection(connected: Boolean) {
        carConnected = connected
    }

    fun shouldSuggest(nowMs: Long, detectorConnected: Boolean, carModeOpen: Boolean): Boolean {
        if (never || carModeOpen || !detectorConnected) return false
        val fast = fastSinceMs?.let { nowMs - it >= speedHoldMs } == true
        if (!carConnected && !fast) return false
        dismissals.removeAll { nowMs - it >= DAY_MS }
        if (dismissals.size >= maxDismissalsPerDay) return false
        val last = dismissals.lastOrNull()
        return last == null || nowMs - last >= snoozeMs
    }

    /** "Not now". */
    fun dismiss(nowMs: Long) {
        dismissals += nowMs
        fastSinceMs = null
    }

    /** "Never". */
    fun never() {
        never = true
    }

    fun memory(): SuggestionMemory = SuggestionMemory(never, dismissals.toList())

    private companion object {
        const val DAY_MS = 24 * 3_600_000L
    }
}

package app.fieldtick.wear

import android.os.SystemClock
import app.fieldtick.model.LinkState
import app.fieldtick.wear.logic.FreshnessRules
import app.fieldtick.wear.logic.SparkPoint
import app.fieldtick.wear.logic.SparklineBuffer
import app.fieldtick.wearbridge.LiveFrame
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * A frame plus the monotonic time it was received on the watch, and since when (watch clock) the frames carry
 * this same reading ([FreshnessRules.readingSince]).
 */
data class Received(val frame: LiveFrame, val atElapsed: Long, val readingSinceElapsed: Long = atElapsed)

/** State of the watch-side guard service, shown on the STATUS page. */
enum class GuardState {
    /** Not needed (no active session). */
    IDLE,
    RUNNING,
    /** Android refused to start the foreground service from the background. */
    REFUSED,
    /** The user stopped it from the watch while the phone was silent. */
    STOPPED_BY_USER,
    /** Stopped itself after a long, acknowledged phone silence (session probably ended). */
    AUTO_STOPPED,
}

/** Process-wide store of what the phone sent. Survives activity recreation while the process lives. */
object LiveStore {
    private val _latest = MutableStateFlow<Received?>(null)
    val latest: StateFlow<Received?> = _latest.asStateFlow()
    private val epochLock = Any()
    @Volatile private var currentEpoch: Long? = null
    /** Newest survey epoch accepted from either a live frame or an alarm message. */
    val currentSurveyEpoch: Long? get() = currentEpoch

    /** Last frame (convenience). */
    val frame: LiveFrame? get() = _latest.value?.frame
    val receivedAtElapsed: Long get() = _latest.value?.atElapsed ?: 0L

    private val spark = SparklineBuffer(capacity = 720)
    private val _sparkVersion = MutableStateFlow(0L)
    /** Bumped on every sparkline change so Compose can re-read [sparkWindow]. */
    val sparkVersion: StateFlow<Long> = _sparkVersion.asStateFlow()

    /** null = unknown, true/false = whether a node with the phone capability is reachable. */
    val phoneReachable = MutableStateFlow<Boolean?>(null)
    val phoneName = MutableStateFlow<String?>(null)

    val guardState = MutableStateFlow(GuardState.IDLE)

    /** Set by "Stop guard" / auto-stop; cleared by the next frame from the phone. */
    @Volatile var userDisarmed: Boolean = false
        private set
    @Volatile var disarmReason: GuardState? = null
        private set

    fun disarm(reason: GuardState) {
        disarmReason = reason
        userDisarmed = true
        guardState.value = reason
    }

    /** True while the phone reports an active session; the watch guard is armed only then. */
    val armed: Boolean
        get() = !userDisarmed && _latest.value?.frame?.let { it.link != LinkState.DISCONNECTED } == true

    /**
     * Accepts an epoch from a live or alarm message. Older messages are stale after a newer survey has
     * arrived; legacy messages without an epoch retain the old behaviour.
     */
    fun acceptEpoch(epoch: Long?): Boolean = synchronized(epochLock) {
        if (epoch == null) return@synchronized true
        val current = currentEpoch
        if (current != null && epoch < current) return@synchronized false
        currentEpoch = epoch
        true
    }

    /**
     * Stores a frame received from the phone. Returns true if it starts a new session (first
     * non-DISCONNECTED frame after none/DISCONNECTED, or a newer survey epoch); the sparkline is reset then.
     */
    fun update(f: LiveFrame, nowElapsed: Long = SystemClock.elapsedRealtime()): Boolean {
        if (!acceptEpoch(f.surveyEpoch)) return false
        val prevRx = _latest.value
        val prev = prevRx?.frame
        val previousEpoch = prev?.surveyEpoch
        val incomingEpoch = f.surveyEpoch
        val epochChanged = previousEpoch != null && incomingEpoch != null && previousEpoch != incomingEpoch
        val sessionStarted = f.link != LinkState.DISCONNECTED &&
            (prev == null || prev.link == LinkState.DISCONNECTED || epochChanged)
        if (sessionStarted) synchronized(spark) { spark.clear() }
        userDisarmed = false
        disarmReason = null
        _latest.value = Received(
            f, nowElapsed,
            FreshnessRules.readingSince(prev?.timestampMs, prevRx?.readingSinceElapsed, f.timestampMs, nowElapsed),
        )
        if (f.link == LinkState.CONNECTED) {
            synchronized(spark) { spark.add(nowElapsed, f.doseRateMicroSvH, f.cps) }
            _sparkVersion.value = nowElapsed
        }
        return sessionStarted
    }

    /** Sparkline samples received at or after [fromElapsed], oldest first (the caller cuts its exact window). */
    fun sparkSince(fromElapsed: Long): List<SparkPoint> =
        synchronized(spark) { spark.since(fromElapsed) }

    fun ageMs(nowElapsed: Long = SystemClock.elapsedRealtime()): Long =
        _latest.value?.let { nowElapsed - it.atElapsed } ?: Long.MAX_VALUE

    /** Time since the frames' reading last changed (see [FreshnessRules.classify]); null before the first frame. */
    fun readingAgeMs(nowElapsed: Long = SystemClock.elapsedRealtime()): Long? =
        _latest.value?.let { nowElapsed - it.readingSinceElapsed }

    fun phoneLost(nowElapsed: Long = SystemClock.elapsedRealtime()): Boolean =
        FreshnessRules.phoneLost(armed, ageMs(nowElapsed), phoneReachable.value)

    /** Test hook: back to "nothing received" (screenshot and UI tests). */
    internal fun resetForTest() {
        _latest.value = null
        synchronized(epochLock) { currentEpoch = null }
        synchronized(spark) { spark.clear() }
        phoneReachable.value = null
        phoneName.value = null
        guardState.value = GuardState.IDLE
        userDisarmed = false
        disarmReason = null
    }
}

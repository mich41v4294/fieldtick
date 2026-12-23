package app.fieldtick.wear.logic

import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.LinkState

/**
 * How trustworthy the value on the watch is right now. Derived from the last frame's link state
 * and how long ago it arrived. Pure, so the rules are unit-tested.
 */
enum class Freshness {
    /** Nothing received since the watch app process started. */
    NO_DATA_YET,
    /** Recent frame, detector connected. */
    LIVE,
    /** Frames late (> [FreshnessRules.LAG_MS]); value is shown but dimmed. */
    LAGGING,
    /** Phone silent for longer than [FreshnessRules.SILENT_MS] during a session: treat as lost. */
    SILENT,
    /** The phone is talking but its detector link is not CONNECTED (scanning/reconnecting/no data). */
    DETECTOR_OFFLINE,
    /** The phone reported the session ended (LinkState.DISCONNECTED). */
    SESSION_ENDED,
}

object FreshnessRules {
    /** Matches AlarmConfig.noDataWarnMs: the phone relays at ≥ 1 Hz during a session. */
    const val LAG_MS = 5_000L
    /** Matches AlarmConfig.noDataAlarmMs. */
    const val SILENT_MS = 15_000L

    /**
     * @param phoneReachable from the Data Layer capability; when false the phone counts as
     *   silent already after [lagMs] (same rule as [phoneLost], so UI and guard agree).
     */
    fun classify(
        link: LinkState?,
        ageMs: Long,
        lagMs: Long = LAG_MS,
        silentMs: Long = SILENT_MS,
        phoneReachable: Boolean? = null,
    ): Freshness = when {
        link == null -> Freshness.NO_DATA_YET
        link == LinkState.DISCONNECTED -> Freshness.SESSION_ENDED
        ageMs > silentMs || (phoneReachable == false && ageMs > lagMs) -> Freshness.SILENT
        link != LinkState.CONNECTED -> Freshness.DETECTOR_OFFLINE
        ageMs > lagMs -> Freshness.LAGGING
        else -> Freshness.LIVE
    }

    /** Colour/severity to show for the current state (the phone's alarm level unless we know better). */
    fun displayLevel(freshness: Freshness, frameAlarm: AlarmLevel?): AlarmLevel = when (freshness) {
        Freshness.NO_DATA_YET, Freshness.SESSION_ENDED -> AlarmLevel.NONE
        Freshness.SILENT -> AlarmLevel.CONNECTION_LOST
        else -> frameAlarm ?: AlarmLevel.NONE
    }

    /**
     * Whether the watch-side guard should raise a local "phone lost" alarm.
     * If the Data Layer already says the phone is unreachable we alarm after [lagMs] instead of
     * waiting the full [silentMs].
     */
    fun phoneLost(
        armed: Boolean,
        ageMs: Long,
        phoneReachable: Boolean?,
        lagMs: Long = LAG_MS,
        silentMs: Long = SILENT_MS,
    ): Boolean = armed && (ageMs > silentMs || (phoneReachable == false && ageMs > lagMs))
}

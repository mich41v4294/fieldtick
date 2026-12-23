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
     * @param ageMs time since the last frame arrived (the phone is talking).
     * @param phoneReachable from the Data Layer capability; when false the phone counts as
     *   silent already after [lagMs] (same rule as [phoneLost], so UI and guard agree).
     * @param readingAgeMs time since the frames' reading ([app.fieldtick.wearbridge.LiveFrame.timestampMs]) last
     *   changed, measured on the watch clock ([readingSince]); null = unknown. Frames that keep arriving with the
     *   same reading are not live: the value is dimmed after [lagMs] and treated as detector-offline after
     *   [silentMs], even if the phone still reports CONNECTED.
     */
    fun classify(
        link: LinkState?,
        ageMs: Long,
        lagMs: Long = LAG_MS,
        silentMs: Long = SILENT_MS,
        phoneReachable: Boolean? = null,
        readingAgeMs: Long? = null,
    ): Freshness = when {
        link == null -> Freshness.NO_DATA_YET
        link == LinkState.DISCONNECTED -> Freshness.SESSION_ENDED
        ageMs > silentMs || (phoneReachable == false && ageMs > lagMs) -> Freshness.SILENT
        link != LinkState.CONNECTED -> Freshness.DETECTOR_OFFLINE
        readingAgeMs != null && readingAgeMs > silentMs -> Freshness.DETECTOR_OFFLINE
        ageMs > lagMs || (readingAgeMs != null && readingAgeMs > lagMs) -> Freshness.LAGGING
        else -> Freshness.LIVE
    }

    /**
     * Watch-clock time since which the frames carry the current reading: [nowElapsed] when [newTimestampMs]
     * differs from the previous frame's (a new reading), else the previous value. Comparing timestamps for
     * equality only (never phone wall time against watch wall time) keeps this immune to clock skew.
     */
    fun readingSince(prevTimestampMs: Long?, prevReadingSince: Long?, newTimestampMs: Long, nowElapsed: Long): Long =
        if (prevTimestampMs != null && prevReadingSince != null && prevTimestampMs == newTimestampMs) prevReadingSince else nowElapsed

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

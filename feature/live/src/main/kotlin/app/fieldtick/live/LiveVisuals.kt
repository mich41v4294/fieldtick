package app.fieldtick.live

import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.LinkState

/** Pure mapping from domain state to visual parameters (unit-tested). */
object LiveVisuals {

    /**
     * Hero morph position: 0 = calm cookie, 1 = soft burst, 2 = burst. Continuous so the shape
     * flows rather than jumps. [intensity] (0..1) wins when the signal layer provides it.
     */
    fun morphProgress(level: AlarmLevel, intensity: Float?): Float {
        if (intensity != null) return (intensity.coerceIn(0f, 1f) * 2f)
        return when (level) {
            AlarmLevel.NONE -> 0f
            AlarmLevel.NOTICE -> 1f
            AlarmLevel.WARNING -> 1.75f
            AlarmLevel.DANGER -> 2f
            AlarmLevel.CONNECTION_LOST -> 0f
        }
    }

    /** What the hero shows instead of (or with) a number. */
    enum class HeroMode { VALUE, WAITING, CONNECTING, RECONNECTING, NO_DATA, DISCONNECTED }

    /**
     * [readingAgeMs] is defence in depth: even if the session has not flipped the link to
     * NO_DATA yet, a reading older than [staleAfterMs] is never presented as live.
     */
    fun heroMode(
        link: LinkState,
        hasReading: Boolean,
        level: AlarmLevel,
        readingAgeMs: Long? = null,
        staleAfterMs: Long = DEFAULT_STALE_MS,
    ): HeroMode = when {
        level == AlarmLevel.CONNECTION_LOST -> HeroMode.NO_DATA
        link == LinkState.NO_DATA -> HeroMode.NO_DATA
        // Display-only hold: a link that drops and is being re-established while the last reading is still only a
        // moment old keeps showing that value instead of flashing "reconnecting" for a blip. Bounded well below the
        // no-data warning; the alarms (msSinceLastData) and the session's link state are not affected.
        link == LinkState.RECONNECTING && hasReading && readingAgeMs != null && readingAgeMs in 0..RECONNECT_HOLD_MS ->
            HeroMode.VALUE
        link == LinkState.RECONNECTING -> HeroMode.RECONNECTING
        link == LinkState.SCANNING || link == LinkState.CONNECTING -> HeroMode.CONNECTING
        link == LinkState.DISCONNECTED -> HeroMode.DISCONNECTED
        !hasReading -> HeroMode.WAITING
        readingAgeMs != null && readingAgeMs > staleAfterMs -> HeroMode.NO_DATA
        else -> HeroMode.VALUE
    }

    fun heroMode(state: LiveUiState): HeroMode = heroMode(
        state.link.state,
        state.reading != null,
        state.level,
        state.reading?.let { state.nowWallMs - it.wallMs },
        state.staleAfterMs,
    )

    const val DEFAULT_STALE_MS = 5_000L

    /** How old the last reading may be for the hero to ride out a reconnect without leaving the value (see [heroMode]). */
    const val RECONNECT_HOLD_MS = 2_500L

    /**
     * Hysteresis for the hero's polite live region: re-announce the value only when it moved
     * more than [minChange] (relative) since the last announcement, the same rule as the
     * periodic speech (> 20 %). Counting noise at background never triggers it.
     */
    fun shouldReannounce(lastSpoken: Double, now: Double, minChange: Double = 0.2): Boolean {
        if (!lastSpoken.isFinite() || !now.isFinite()) return lastSpoken.isFinite() != now.isFinite()
        if (lastSpoken == 0.0) return now != 0.0
        return kotlin.math.abs(now - lastSpoken) / kotlin.math.abs(lastSpoken) > minChange
    }

    /** Level reached by [value] against an ascending threshold ladder. */
    fun levelFor(value: Double, thresholds: List<Threshold>): AlarmLevel {
        var l = AlarmLevel.NONE
        for (t in thresholds) if (value >= t.value && t.level.ordinal > l.ordinal) l = t.level
        return l
    }
}

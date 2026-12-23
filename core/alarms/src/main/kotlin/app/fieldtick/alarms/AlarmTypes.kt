package app.fieldtick.alarms

import app.fieldtick.model.AlarmLevel

/** Which rule an alarm comes from. */
enum class AlarmKind {
    /** No data from the detector (WARNING after `noDataWarnMs`, CONNECTION_LOST after `noDataAlarmMs`). */
    CONNECTION,

    /** Absolute dose-rate ladder (NOTICE / WARNING / DANGER). */
    DOSE_RATE,

    /** × background: "interesting" (NOTICE) / "hot" (WARNING). */
    RELATIVE,

    /** Statistically significant anomaly (momentary NOTICE). */
    HOTSPOT,

    /** Accumulated session dose (WARNING). */
    SESSION_DOSE,
    DETECTOR_BATTERY,
    PHONE_BATTERY,

    // Mirrors of the detector's own alarm events.
    DEVICE_DOSE_RATE,
    DEVICE_DOSE,
    DEVICE_COUNT_RATE,
    DEVICE_TEMPERATURE,
    DEVICE_BATTERY,
}

/**
 * Alarm-type events the RadiaCode reports in `DATA_BUF` (codes as in `DeviceEventCode` of `:core:protocol`,
 * mirrored here so `:core:alarms` stays independent). The app maps protocol events with [fromCode].
 */
enum class DeviceAlarmKind(val code: Int, val alarmKind: AlarmKind, val level: AlarmLevel) {
    LOW_BATTERY_SHUTDOWN(2, AlarmKind.DEVICE_BATTERY, AlarmLevel.WARNING),
    BATTERY_EMPTY_ALARM(6, AlarmKind.DEVICE_BATTERY, AlarmLevel.WARNING),
    DOSE_RATE_ALARM1(9, AlarmKind.DEVICE_DOSE_RATE, AlarmLevel.WARNING),
    DOSE_RATE_ALARM2(10, AlarmKind.DEVICE_DOSE_RATE, AlarmLevel.DANGER),
    DOSE_RATE_OFFSCALE(11, AlarmKind.DEVICE_DOSE_RATE, AlarmLevel.DANGER),
    DOSE_ALARM1(12, AlarmKind.DEVICE_DOSE, AlarmLevel.WARNING),
    DOSE_ALARM2(13, AlarmKind.DEVICE_DOSE, AlarmLevel.DANGER),
    DOSE_OFFSCALE(14, AlarmKind.DEVICE_DOSE, AlarmLevel.DANGER),
    TEMPERATURE_TOO_LOW(15, AlarmKind.DEVICE_TEMPERATURE, AlarmLevel.NOTICE),
    TEMPERATURE_TOO_HIGH(16, AlarmKind.DEVICE_TEMPERATURE, AlarmLevel.NOTICE),
    COUNT_RATE_ALARM1(20, AlarmKind.DEVICE_COUNT_RATE, AlarmLevel.WARNING),
    COUNT_RATE_ALARM2(21, AlarmKind.DEVICE_COUNT_RATE, AlarmLevel.DANGER),
    COUNT_RATE_OFFSCALE(22, AlarmKind.DEVICE_COUNT_RATE, AlarmLevel.DANGER),
    ;

    companion object {
        private val byCode = entries.associateBy { it.code }

        /** The alarm kind for a device event code, or null for non-alarm events (power, charge, reset …). */
        fun fromCode(code: Int): DeviceAlarmKind? = byCode[code]
    }
}

/** One device alarm event, as received. [value] is the optional payload (e.g. µSv/h or cps), if decoded. */
data class DeviceAlarmEvent(val kind: DeviceAlarmKind, val value: Double? = null)

/**
 * Everything the engine looks at, once per tick (call at least every second, also when no samples arrive,
 * so the connection watchdog can fire).
 *
 * Nullable values mean "not available this tick"; the matching rule then keeps its current state (it neither
 * raises nor clears) — so a short gap never sounds like "back to normal". When the data are stale
 * (`msSinceLastData ≥ noDataWarnMs`) all detector-derived values are treated as unavailable. To switch the
 * relative rule *off* (background not known), pass [backgroundKnown] = false.
 */
data class AlarmInputs(
    /** Monotonic time (elapsedRealtime), ms. */
    val elapsedMs: Long,
    val doseRateMicroSvH: Double? = null,
    /** cps / background; null = no value this tick (rule frozen). */
    val ratio: Double? = null,
    /**
     * Whether a background is known (pass `SignalSnapshot.background.isKnown`). False switches the relative
     * rule off (and clears it); a null [ratio] with a known background only freezes it.
     */
    val backgroundKnown: Boolean = true,
    /** Significance above background, σ; gates the relative rule when present (non-finite = absent). */
    val sigma: Double? = null,
    /** Hotspot detector currently active; null = unknown this tick (rule frozen). */
    val hotspotActive: Boolean? = false,
    val sessionDoseMicroSv: Double? = null,
    val detectorBatteryPct: Int? = null,
    val detectorCharging: Boolean = false,
    val phoneBatteryPct: Int? = null,
    val phoneCharging: Boolean = false,
    /** Time since the last live sample; null when no session is running (connection not monitored). */
    val msSinceLastData: Long? = null,
    /** Device alarm events received since the previous tick. */
    val deviceEvents: List<DeviceAlarmEvent> = emptyList(),
)

/** An alarm that is currently active. Messages are data: format with [EnglishAlarmFormatter] or your own. */
data class ActiveAlarm(
    val kind: AlarmKind,
    val level: AlarmLevel,
    /** The value that triggered/holds it (µSv/h, × background, σ, µSv, %, seconds without data, device payload). */
    val value: Double?,
    /** The threshold of [level], same unit as [value]. */
    val threshold: Double?,
    val raisedAtMs: Long,
    /** When the current [level] was reached. */
    val levelSinceMs: Long,
    val acknowledged: Boolean,
    /** For device-mirrored alarms: which device event. */
    val deviceAlarm: DeviceAlarmKind? = null,
)

/** Overall alarm picture. [active] is ordered most urgent first. */
data class AlarmState(val level: AlarmLevel, val active: List<ActiveAlarm>) {
    fun of(kind: AlarmKind): ActiveAlarm? = active.firstOrNull { it.kind == kind }

    val isAlarming: Boolean get() = level != AlarmLevel.NONE

    companion object {
        val NONE = AlarmState(AlarmLevel.NONE, emptyList())
    }
}

enum class AlarmEventType {
    /** NONE → some level. */
    RAISED,

    /** Level went up while active. */
    ESCALATED,

    /** Level went down but is still active. */
    DEESCALATED,

    /** Back to NONE ("back to normal" / "connection restored"). */
    CLEARED,

    /** Periodic reminder of an unacknowledged (or snoozed DANGER/CONNECTION_LOST) alarm. */
    REALERT,
}

/**
 * Something the outputs layer (earcons, TTS, haptics, notifications) may act on.
 *
 * @property announce false when the event is informational only — e.g. a re-raise inside the rule's cooldown,
 *   or the clear of an episode that was never announced. Outputs should update visuals but stay quiet.
 */
data class AlarmEvent(
    val type: AlarmEventType,
    val kind: AlarmKind,
    val level: AlarmLevel,
    val previousLevel: AlarmLevel,
    val value: Double?,
    val threshold: Double?,
    val elapsedMs: Long,
    val announce: Boolean,
    val deviceAlarm: DeviceAlarmKind? = null,
)

/** Result of one [AlarmEngine.update]. */
data class AlarmUpdate(val state: AlarmState, val events: List<AlarmEvent>)

/**
 * Engine behaviour that is not a user setting (thresholds live in `AlarmConfig`).
 */
data class AlarmTuning(
    /** A ladder level is left only once the value is below this fraction of its threshold … */
    val hysteresisFraction: Double = 0.8,
    /** … continuously for this long. */
    val clearHoldMs: Long = 5_000,
    /** A rule that re-raises within this time of its last announced raise (at ≥ that level) stays quiet. */
    val cooldownMs: Long = 30_000,
    val hotspotCooldownMs: Long = 15_000,
    /** Hotspot alarms stay visible at least this long after the detector leaves the hotspot. */
    val hotspotHoldMs: Long = 5_000,
    /** A device alarm event is considered active for this long (refreshed by repeats). */
    val deviceEventHoldMs: Long = 30_000,
    /** Battery alarms clear once the level is this many points above the threshold (for [clearHoldMs]). */
    val batteryHysteresisPct: Int = 3,
    /** The relative rule only raises when the excess is at least this significant (if σ is supplied). */
    val relativeMinSigma: Double = 3.0,
    /** Re-alert intervals for unacknowledged alarms per level; null = never. */
    val reAlertNoticeMs: Long? = null,
    val reAlertWarningMs: Long? = 120_000,
    val reAlertDangerMs: Long? = 30_000,
    val reAlertConnectionLostMs: Long? = 30_000,
    /** Acknowledged DANGER / CONNECTION_LOST alarms re-alert after this snooze. */
    val ackSnoozeMs: Long = 120_000,
)

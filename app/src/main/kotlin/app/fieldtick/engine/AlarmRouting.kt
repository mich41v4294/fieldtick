package app.fieldtick.engine

import app.fieldtick.alarms.AlarmEvent
import app.fieldtick.alarms.AlarmEventType
import app.fieldtick.alarms.AlarmKind
import app.fieldtick.alarms.AlarmState
import app.fieldtick.alarms.DeviceAlarmEvent
import app.fieldtick.alarms.DeviceAlarmKind
import app.fieldtick.alarms.EnglishAlarmFormatter
import app.fieldtick.audio.AlertKind
import app.fieldtick.audio.AudioAlert
import app.fieldtick.model.AlarmLevel
import app.fieldtick.detector.DetectorEvent
import app.fieldtick.detector.NoticeKind
import app.fieldtick.detector.DeviceAlarmKind as DetectorAlarmKind

/**
 * Pure mapping from alarm-engine output to the output channels (earbuds, watch, notification).
 *
 * Rules:
 * - A CLEARED of the CONNECTION rule is "connection restored".
 * - Any other CLEARED is "back to normal" only when nothing else is still alarming (the overall level
 *   after the update is NONE); otherwise it stays quiet (the remaining alarm is still the news).
 * - Quiet events (`announce = false`) never reach audio.
 */
object AlarmRouting {

    /** Context values for phrasing. */
    data class Context(
        val overallAfter: AlarmLevel,
        val doseRateMicroSvH: Double?,
        val ratio: Double?,
        val detectorBatteryPct: Int?,
        /** `AlarmConfig.connectionAlertsEnabled`: off = no audible/spoken alert for the no-data warning or lost link. */
        val connectionAlerts: Boolean = true,
        /** `AlarmConfig.announceReconnect`: say / play "connection restored". */
        val announceReconnect: Boolean = true,
    )

    fun audioAlert(e: AlarmEvent, ctx: Context): AudioAlert? {
        if (!e.announce) return null
        if (e.type == AlarmEventType.CLEARED) {
            return when {
                e.kind == AlarmKind.CONNECTION ->
                    if (ctx.announceReconnect) AudioAlert(AlertKind.CONNECTION_RESTORED, AlarmLevel.NONE) else null
                ctx.overallAfter == AlarmLevel.NONE ->
                    AudioAlert(AlertKind.BACK_TO_NORMAL, AlarmLevel.NONE, doseRateMicroSvH = ctx.doseRateMicroSvH)
                else -> null
            }
        }
        // The link state stays visible (banner, notification); only the audible/spoken alert is the user's choice.
        if (e.kind == AlarmKind.CONNECTION && !ctx.connectionAlerts) return null
        val v = e.value?.takeIf { it.isFinite() }
        return when (e.kind) {
            AlarmKind.CONNECTION -> AudioAlert(
                if (e.level == AlarmLevel.CONNECTION_LOST) AlertKind.CONNECTION_LOST else AlertKind.NO_DATA, e.level,
            )
            AlarmKind.DOSE_RATE -> AudioAlert(AlertKind.DOSE_RATE, e.level, doseRateMicroSvH = v ?: ctx.doseRateMicroSvH)
            AlarmKind.RELATIVE -> AudioAlert(AlertKind.RELATIVE, e.level, backgroundRatio = v ?: ctx.ratio)
            AlarmKind.HOTSPOT -> AudioAlert(AlertKind.HOTSPOT, e.level, sigma = v, backgroundRatio = ctx.ratio)
            AlarmKind.SESSION_DOSE -> AudioAlert(AlertKind.SESSION_DOSE, e.level, doseMicroSv = v)
            AlarmKind.DETECTOR_BATTERY -> AudioAlert(AlertKind.DETECTOR_BATTERY, e.level, percent = v?.toInt())
            AlarmKind.PHONE_BATTERY -> AudioAlert(AlertKind.PHONE_BATTERY, e.level, percent = v?.toInt())
            AlarmKind.DEVICE_BATTERY -> AudioAlert(AlertKind.DETECTOR_BATTERY, e.level, percent = ctx.detectorBatteryPct)
            AlarmKind.DEVICE_TEMPERATURE -> AudioAlert(AlertKind.DETECTOR_TEMPERATURE, e.level)
            AlarmKind.DEVICE_DOSE_RATE -> AudioAlert(AlertKind.DEVICE_ALARM, e.level, doseRateMicroSvH = v ?: ctx.doseRateMicroSvH)
            AlarmKind.DEVICE_DOSE, AlarmKind.DEVICE_COUNT_RATE -> AudioAlert(AlertKind.DEVICE_ALARM, e.level)
        }
    }

    /**
     * The audio alerts for one alarm-engine update, in speaking order.
     *
     * - At most one "back to normal" and one "connection restored" per update: two rules clearing on the same tick
     *   (e.g. DOSE_RATE and RELATIVE) used to yield two "back to normal" phrases.
     * - Raises are ordered most severe first ([app.fieldtick.audio.AudioOutputs.severityOf]), so the DANGER phrase
     *   is heard first and the lower ones queue behind it instead of preempting it.
     */
    fun audioAlerts(events: List<AlarmEvent>, ctx: Context): List<AudioAlert> {
        val alerts = events.mapNotNull { audioAlert(it, ctx) }
        val clears = alerts.filter { it.kind == AlertKind.BACK_TO_NORMAL || it.kind == AlertKind.CONNECTION_RESTORED }
            .distinctBy { it.kind }
        val raises = alerts.filter { it.kind != AlertKind.BACK_TO_NORMAL && it.kind != AlertKind.CONNECTION_RESTORED }
            .sortedByDescending { app.fieldtick.audio.AudioOutputs.severityOf(it) } // stable: ties keep engine order
        return raises + clears
    }

    /**
     * The alarm state as phone alerts and the watch see it: with connection alerts off the CONNECTION rule is
     * left out, so a silent link raises no heads-up, vibration or watch card (the Live screen and the survey
     * notification still show it from the real state).
     */
    fun alertView(state: AlarmState, connectionAlerts: Boolean): AlarmState {
        if (connectionAlerts) return state
        val active = state.active.filter { it.kind != AlarmKind.CONNECTION }
        return AlarmState(active.maxOfOrNull { it.level } ?: AlarmLevel.NONE, active)
    }

    /** Text for the watch alarm card / notification: the most urgent active alarm. */
    fun displayText(state: AlarmState): String =
        state.active.firstOrNull()?.let { EnglishAlarmFormatter.display(it) } ?: "Back to normal"

    fun title(level: AlarmLevel): String = when (level) {
        AlarmLevel.CONNECTION_LOST -> "Detector connection lost"
        else -> "FieldTick: " + EnglishAlarmFormatter.levelLabel(level)
    }

    /**
     * Maps the detector's own alarm events (driver-neutral [DetectorEvent.DeviceAlarm] kind + level) to the alarm
     * engine's kinds. A low-battery shutdown notice is an alarm too; other notices (charging, power …) are dropped.
     */
    fun deviceAlarm(e: DetectorEvent): DeviceAlarmEvent? {
        val kind = when (e) {
            is DetectorEvent.DeviceAlarm -> fromDetector(e.kind, e.level)
            is DetectorEvent.DeviceNotice -> if (e.kind == NoticeKind.LOW_BATTERY_SHUTDOWN) DeviceAlarmKind.LOW_BATTERY_SHUTDOWN else null
            else -> null
        } ?: return null
        val value = (e as? DetectorEvent.DeviceAlarm)?.value?.takeIf {
            it.isFinite() && (kind.alarmKind == AlarmKind.DEVICE_DOSE_RATE || kind.alarmKind == AlarmKind.DEVICE_COUNT_RATE)
        }
        return DeviceAlarmEvent(kind, value)
    }

    /** The alarm engine's kind for a detector alarm of [kind] at [level] (1, 2, or off scale). */
    fun fromDetector(kind: DetectorAlarmKind, level: Int): DeviceAlarmKind? {
        fun ladder(l1: DeviceAlarmKind, l2: DeviceAlarmKind, off: DeviceAlarmKind) = when (level) {
            1 -> l1
            2 -> l2
            DetectorEvent.DeviceAlarm.OUT_OF_SCALE -> off
            else -> null
        }
        return when (kind) {
            DetectorAlarmKind.DOSE_RATE -> ladder(DeviceAlarmKind.DOSE_RATE_ALARM1, DeviceAlarmKind.DOSE_RATE_ALARM2, DeviceAlarmKind.DOSE_RATE_OFFSCALE)
            DetectorAlarmKind.DOSE -> ladder(DeviceAlarmKind.DOSE_ALARM1, DeviceAlarmKind.DOSE_ALARM2, DeviceAlarmKind.DOSE_OFFSCALE)
            DetectorAlarmKind.COUNT_RATE -> ladder(DeviceAlarmKind.COUNT_RATE_ALARM1, DeviceAlarmKind.COUNT_RATE_ALARM2, DeviceAlarmKind.COUNT_RATE_OFFSCALE)
            DetectorAlarmKind.TEMPERATURE_LOW -> DeviceAlarmKind.TEMPERATURE_TOO_LOW
            DetectorAlarmKind.TEMPERATURE_HIGH -> DeviceAlarmKind.TEMPERATURE_TOO_HIGH
            DetectorAlarmKind.BATTERY -> DeviceAlarmKind.BATTERY_EMPTY_ALARM
            DetectorAlarmKind.OTHER -> null
        }
    }

    /**
     * Whether a detector alarm event is mirrored into the app's alarm engine.
     *
     * DOSE_RATE_ALARM1/2 fire when the detector's own reading crosses its first/second dose-rate level. With the
     * backup alarms written those hold the app's NOTICE / WARNING thresholds, so while the app's readings are
     * fresh its DOSE_RATE ladder already raises the same alarm from the same data — mirroring would show two
     * alarms (and buzz twice) for one event. They are therefore mirrored only when [appDataDegraded]: the link
     * is not CONNECTED or no sample arrived for `noDataWarnMs`, so the alarm engine has frozen its
     * detector-derived rules and the detector's event is the only dose-rate signal left. The level they map to
     * comes from the actual register values (`DeviceAlarmLevels.forDoseRateRegisters`, passed per tick by the
     * engine), so a mirrored ALARM1 is a NOTICE when DR_LEV1 holds the app's notice threshold.
     *
     * Off-scale, dose, count-rate, temperature and battery alarms have no app-side equivalent and are always
     * mirrored.
     */
    fun shouldMirror(kind: DeviceAlarmKind, appDataDegraded: Boolean): Boolean = when (kind) {
        DeviceAlarmKind.DOSE_RATE_ALARM1, DeviceAlarmKind.DOSE_RATE_ALARM2 -> appDataDegraded
        else -> true
    }

    /** Session event payload (small JSON) for the recorder. */
    fun eventPayload(e: AlarmEvent): String = buildString {
        append("{\"kind\":\"").append(e.kind.name).append('"')
        append(",\"type\":\"").append(e.type.name).append('"')
        append(",\"from\":\"").append(e.previousLevel.name).append('"')
        e.value?.takeIf { it.isFinite() }?.let { append(",\"value\":").append(it) }
        e.threshold?.takeIf { it.isFinite() }?.let { append(",\"threshold\":").append(it) }
        e.deviceAlarm?.let { append(",\"device\":\"").append(it.name).append('"') }
        append('}')
    }
}

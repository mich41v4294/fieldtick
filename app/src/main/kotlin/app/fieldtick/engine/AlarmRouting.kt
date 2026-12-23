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
import app.fieldtick.protocol.ChannelId
import app.fieldtick.protocol.DataRecord
import app.fieldtick.protocol.Units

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
    )

    fun audioAlert(e: AlarmEvent, ctx: Context): AudioAlert? {
        if (!e.announce) return null
        if (e.type == AlarmEventType.CLEARED) {
            return when {
                e.kind == AlarmKind.CONNECTION -> AudioAlert(AlertKind.CONNECTION_RESTORED, AlarmLevel.NONE)
                ctx.overallAfter == AlarmLevel.NONE ->
                    AudioAlert(AlertKind.BACK_TO_NORMAL, AlarmLevel.NONE, doseRateMicroSvH = ctx.doseRateMicroSvH)
                else -> null
            }
        }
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

    /** Text for the watch alarm card / notification: the most urgent active alarm. */
    fun displayText(state: AlarmState): String =
        state.active.firstOrNull()?.let { EnglishAlarmFormatter.display(it) } ?: "Back to normal"

    fun title(level: AlarmLevel): String = when (level) {
        AlarmLevel.CONNECTION_LOST -> "Detector connection lost"
        else -> "FieldTick: " + EnglishAlarmFormatter.levelLabel(level)
    }

    /** Maps the detector's own alarm events (others — charging, power … — are dropped). */
    fun deviceAlarm(e: DataRecord.Event): DeviceAlarmEvent? {
        val kind = DeviceAlarmKind.fromCode(e.code) ?: return null
        val value = when (kind.alarmKind) {
            AlarmKind.DEVICE_DOSE_RATE -> e.values[ChannelId.DOSE_RATE]?.let { Units.doseRateToMicroSvH(it) }
            AlarmKind.DEVICE_COUNT_RATE -> e.values[ChannelId.COUNT_RATE]
            else -> null
        }?.takeIf { it.isFinite() }
        return DeviceAlarmEvent(kind, value)
    }

    /**
     * Device alarms the engine mirrors. DOSE_RATE_ALARM1/2 fire at the levels the app wrote (its own NOTICE /
     * WARNING thresholds) and only arrive over a live link, where the app's DOSE_RATE ladder already covers
     * them — mirroring them would raise a duplicate alarm one level too high (core:alarms maps them to
     * WARNING / DANGER). Off-scale, dose, count-rate, temperature and battery alarms are mirrored.
     */
    fun shouldMirror(kind: DeviceAlarmKind): Boolean =
        kind != DeviceAlarmKind.DOSE_RATE_ALARM1 && kind != DeviceAlarmKind.DOSE_RATE_ALARM2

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

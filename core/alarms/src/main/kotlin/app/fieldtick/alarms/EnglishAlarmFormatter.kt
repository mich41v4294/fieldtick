package app.fieldtick.alarms

import app.fieldtick.model.AlarmLevel
import java.util.Locale
import kotlin.math.abs

/**
 * Default English texts for alarms. The engine itself only produces data ([AlarmEvent], [ActiveAlarm]); a
 * localized formatter can replace this one.
 *
 * - [spoken]: short, number-first phrases for TTS ("High alarm. Dose rate 120 micro-sieverts per hour.").
 * - [display]: compact text for notifications / watch ("Dose rate 120 µSv/h ≥ 100").
 */
object EnglishAlarmFormatter {
    /** Keeps a value with its unit / comparison on narrow screens (watch). */
    private const val NBSP = "\u00A0"


    /** Phrase for an event, or null when the event should not be spoken (`announce = false`). */
    fun spoken(event: AlarmEvent): String? {
        if (!event.announce) return null
        val v = event.value
        return when (event.type) {
            AlarmEventType.CLEARED -> clearedPhrase(event.kind, event.deviceAlarm)
            else -> {
                val prefix = when (event.level) {
                    AlarmLevel.DANGER -> "High alarm. "
                    AlarmLevel.CONNECTION_LOST -> ""
                    AlarmLevel.WARNING -> if (event.kind == AlarmKind.RELATIVE || event.kind == AlarmKind.CONNECTION) "" else "Warning. "
                    else -> ""
                }
                prefix + body(event.kind, event.level, v, event.deviceAlarm, spoken = true)
            }
        }
    }

    /** One-line display text for an active alarm. */
    fun display(alarm: ActiveAlarm): String {
        val base = body(alarm.kind, alarm.level, alarm.value, alarm.deviceAlarm, spoken = false)
        val t = alarm.threshold
        return when (alarm.kind) {
            // No-break spaces: a narrow watch screen must not wrap "≥" away from its value ("(≥" / "×10)").
            AlarmKind.DOSE_RATE -> if (t != null) "$base$NBSP≥$NBSP${number(t)}" else base
            AlarmKind.RELATIVE -> if (t != null) "$base (≥$NBSP×${number(t)})" else base
            else -> base
        }
    }

    /** Short label for a level. */
    fun levelLabel(level: AlarmLevel): String = when (level) {
        AlarmLevel.NONE -> "Normal"
        AlarmLevel.NOTICE -> "Notice"
        AlarmLevel.WARNING -> "Warning"
        AlarmLevel.DANGER -> "High alarm"
        AlarmLevel.CONNECTION_LOST -> "Connection lost"
    }

    private fun body(kind: AlarmKind, level: AlarmLevel, v: Double?, device: DeviceAlarmKind?, spoken: Boolean): String {
        val n = v?.let { number(it) }
        val uSvH = if (spoken) "micro-sieverts per hour" else "µSv/h"
        val uSv = if (spoken) "micro-sieverts" else "µSv"
        return when (kind) {
            AlarmKind.CONNECTION ->
                if (level == AlarmLevel.CONNECTION_LOST) "Connection lost. Check the detector." else "No data from the detector."
            AlarmKind.DOSE_RATE -> "Dose rate${n?.let { " $it${if (spoken) " " else NBSP}$uSvH" } ?: ""}."
            AlarmKind.RELATIVE -> {
                val what = if (level >= AlarmLevel.WARNING) "Hot" else "Interesting"
                if (spoken) "$what. ${n ?: "Several"} times background." else "$what: ×${n ?: "?"} background"
            }
            AlarmKind.HOTSPOT -> if (spoken) "Hotspot${n?.let { ", $it sigma" } ?: ""}." else "Hotspot${n?.let { " ${it}σ" } ?: ""}"
            AlarmKind.SESSION_DOSE -> "Session dose${n?.let { " $it${if (spoken) " " else NBSP}$uSv" } ?: ""}."
            AlarmKind.DETECTOR_BATTERY -> "Detector battery${v?.let { " ${it.toInt()} percent" } ?: " low"}."
            AlarmKind.PHONE_BATTERY -> "Phone battery${v?.let { " ${it.toInt()} percent" } ?: " low"}."
            AlarmKind.DEVICE_DOSE_RATE -> "Detector alarm: dose rate${device?.let { levelSuffix(it) } ?: ""}."
            AlarmKind.DEVICE_DOSE -> "Detector alarm: dose${device?.let { levelSuffix(it) } ?: ""}."
            AlarmKind.DEVICE_COUNT_RATE -> "Detector alarm: count rate${device?.let { levelSuffix(it) } ?: ""}."
            AlarmKind.DEVICE_TEMPERATURE ->
                if (device == DeviceAlarmKind.TEMPERATURE_TOO_LOW) "Detector too cold." else "Detector too hot."
            AlarmKind.DEVICE_BATTERY -> "Detector battery empty."
        }.let { if (spoken) it else it.removeSuffix(".") }
    }

    private fun levelSuffix(d: DeviceAlarmKind): String = when (d) {
        DeviceAlarmKind.DOSE_RATE_ALARM1, DeviceAlarmKind.DOSE_ALARM1, DeviceAlarmKind.COUNT_RATE_ALARM1 -> " level 1"
        DeviceAlarmKind.DOSE_RATE_ALARM2, DeviceAlarmKind.DOSE_ALARM2, DeviceAlarmKind.COUNT_RATE_ALARM2 -> " level 2"
        DeviceAlarmKind.DOSE_RATE_OFFSCALE, DeviceAlarmKind.DOSE_OFFSCALE, DeviceAlarmKind.COUNT_RATE_OFFSCALE -> " off scale"
        else -> ""
    }

    private fun clearedPhrase(kind: AlarmKind, device: DeviceAlarmKind?): String = when (kind) {
        AlarmKind.CONNECTION -> "Detector connected again."
        AlarmKind.DOSE_RATE -> "Dose rate back to normal."
        AlarmKind.RELATIVE -> "Back to background."
        AlarmKind.HOTSPOT -> "Hotspot passed."
        AlarmKind.SESSION_DOSE -> "Session dose alarm cleared."
        AlarmKind.DETECTOR_BATTERY -> "Detector battery OK."
        AlarmKind.PHONE_BATTERY -> "Phone battery OK."
        AlarmKind.DEVICE_TEMPERATURE -> "Detector temperature OK."
        else -> "Detector alarm cleared."
    }

    /** Number for speech/display: 2 significant digits below 10, integers above (Locale.ROOT, no grouping). */
    fun number(v: Double): String {
        val a = abs(v)
        return when {
            !v.isFinite() -> "?"
            a >= 10 -> String.format(Locale.ROOT, "%.0f", v)
            a >= 1 -> String.format(Locale.ROOT, "%.1f", v).removeSuffix(".0")
            a == 0.0 -> "0"
            else -> {
                val s = String.format(Locale.ROOT, "%.2g", v)
                // %.2g may yield scientific notation for very small values; keep it plain.
                if (s.contains('e')) String.format(Locale.ROOT, "%.4f", v).trimEnd('0').trimEnd('.') else s
            }
        }
    }
}

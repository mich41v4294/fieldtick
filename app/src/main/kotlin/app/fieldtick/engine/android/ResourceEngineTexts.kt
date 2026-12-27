package app.fieldtick.engine.android

import android.content.Context
import app.fieldtick.R
import app.fieldtick.alarms.ActiveAlarm
import app.fieldtick.alarms.AlarmKind
import app.fieldtick.alarms.DeviceAlarmKind
import app.fieldtick.alarms.EnglishAlarmFormatter
import app.fieldtick.engine.EngineTexts
import app.fieldtick.model.AlarmLevel
import java.text.DecimalFormatSymbols
import java.util.Locale

/**
 * [EngineTexts] from app resources (en/cs/sk). Resolved on every call, so a locale change applies to the next
 * alarm. Dose rates in the user's unit, numbers with the locale's decimal separator (cs/sk: comma).
 */
class ResourceEngineTexts(
    private val context: Context,
    /** The user's dose-rate unit (alarm texts use the same one as the in-app banner). */
    private val doseRateUnit: () -> app.fieldtick.model.DoseRateUnit = { app.fieldtick.model.DoseRateUnit.MICRO_SV_H },
) : EngineTexts {
    private val res get() = context.resources
    private val locale: Locale get() = res.configuration.locales[0] ?: Locale.getDefault()

    override fun alarmTitle(level: AlarmLevel): String = res.getString(
        when (level) {
            AlarmLevel.CONNECTION_LOST -> R.string.ft_notif_alarm_lost
            AlarmLevel.DANGER -> R.string.ft_notif_alarm_danger
            AlarmLevel.WARNING -> R.string.ft_notif_alarm_warning
            AlarmLevel.NOTICE -> R.string.ft_notif_alarm_notice
            AlarmLevel.NONE -> R.string.ft_notif_alarm_normal
        },
    )

    override fun alarmText(alarm: ActiveAlarm): String {
        val v = alarm.value?.takeIf { it.isFinite() }
        val t = alarm.threshold?.takeIf { it.isFinite() }
        fun n(x: Double) = number(x, locale)
        fun doseRate(x: Double) = app.fieldtick.live.LiveFormat.doseRateText(x, doseRateUnit(), locale)
        return when (alarm.kind) {
            AlarmKind.CONNECTION -> res.getString(
                if (alarm.level == AlarmLevel.CONNECTION_LOST) R.string.ft_alarm_connection_lost else R.string.ft_alarm_no_data,
            )
            AlarmKind.DOSE_RATE -> when {
                // Same formatter as the in-app alarm banner (LiveFormat.doseRate) so value and limit read identically.
                v != null && t != null -> res.getString(R.string.eng_alarm_dose_rate_limit, doseRate(v), doseRate(t))
                v != null -> res.getString(R.string.eng_alarm_dose_rate, doseRate(v))
                else -> res.getString(doseRateTitle(alarm.level))
            }
            AlarmKind.RELATIVE -> {
                val hot = alarm.level >= AlarmLevel.WARNING
                if (v == null) res.getString(if (hot) R.string.ft_alarm_relative_hot else R.string.ft_alarm_relative_interesting)
                else res.getString(if (hot) R.string.eng_alarm_relative_hot else R.string.eng_alarm_relative_interesting, n(v))
            }
            AlarmKind.HOTSPOT -> v?.let { res.getString(R.string.eng_alarm_hotspot, n(it)) } ?: res.getString(R.string.ft_alarm_hotspot)
            AlarmKind.SESSION_DOSE -> v?.let { res.getString(R.string.eng_alarm_session_dose, app.fieldtick.live.LiveFormat.doseText(it, locale)) } ?: res.getString(R.string.ft_alarm_session_dose)
            AlarmKind.DETECTOR_BATTERY -> v?.let { res.getString(R.string.eng_alarm_detector_battery, it.toInt()) }
                ?: res.getString(R.string.ft_alarm_detector_battery)
            AlarmKind.PHONE_BATTERY -> v?.let { res.getString(R.string.eng_alarm_phone_battery, it.toInt()) }
                ?: res.getString(R.string.ft_alarm_phone_battery)
            AlarmKind.DEVICE_DOSE_RATE -> device(R.string.ft_alarm_device_dose_rate, alarm.deviceAlarm)
            AlarmKind.DEVICE_DOSE -> device(R.string.ft_alarm_device_dose, alarm.deviceAlarm)
            AlarmKind.DEVICE_COUNT_RATE -> device(R.string.ft_alarm_device_count_rate, alarm.deviceAlarm)
            AlarmKind.DEVICE_TEMPERATURE -> res.getString(
                if (alarm.deviceAlarm == DeviceAlarmKind.TEMPERATURE_TOO_LOW) R.string.eng_alarm_device_too_cold else R.string.eng_alarm_device_too_hot,
            )
            AlarmKind.DEVICE_BATTERY -> res.getString(R.string.ft_alarm_device_battery)
        }
    }

    private fun doseRateTitle(level: AlarmLevel) = when (level) {
        AlarmLevel.DANGER -> R.string.ft_alarm_dose_rate_danger
        AlarmLevel.WARNING -> R.string.ft_alarm_dose_rate_warning
        else -> R.string.ft_alarm_dose_rate_notice
    }

    private fun device(title: Int, d: DeviceAlarmKind?): String {
        val base = res.getString(title)
        return when (d) {
            DeviceAlarmKind.DOSE_RATE_ALARM1, DeviceAlarmKind.DOSE_ALARM1, DeviceAlarmKind.COUNT_RATE_ALARM1 ->
                res.getString(R.string.eng_alarm_device_level, base, 1)
            DeviceAlarmKind.DOSE_RATE_ALARM2, DeviceAlarmKind.DOSE_ALARM2, DeviceAlarmKind.COUNT_RATE_ALARM2 ->
                res.getString(R.string.eng_alarm_device_level, base, 2)
            DeviceAlarmKind.DOSE_RATE_OFFSCALE, DeviceAlarmKind.DOSE_OFFSCALE, DeviceAlarmKind.COUNT_RATE_OFFSCALE ->
                res.getString(R.string.eng_alarm_device_offscale, base)
            else -> base
        }
    }

    override fun backToNormal(): String = res.getString(R.string.eng_back_to_normal)
    override fun findNoteFromEarbuds(): String = res.getString(R.string.eng_find_from_earbuds)
    override fun findNoteFromWatch(): String = res.getString(R.string.eng_find_from_watch)
    override fun rockFindNote(): String = res.getString(R.string.eng_rock_find_note)
    override fun rockSpectrumName(rockOnly: Boolean): String =
        res.getString(if (rockOnly) R.string.eng_rock_spectrum else R.string.eng_rock_spectrum_whole)
    override fun rockNoData(): String = res.getString(R.string.eng_rock_no_data)
    override fun rockStoppedInWarmup(): String = res.getString(R.string.eng_rock_warmup)
    override fun rockNotSaved(reason: String): String = res.getString(R.string.eng_rock_not_saved, reason)
    override fun audioOffNotice(): String = res.getString(R.string.eng_audio_off_notice)

    companion object {
        /** [EnglishAlarmFormatter.number] (2 significant digits below 10) with [locale]'s decimal separator. */
        fun number(v: Double, locale: Locale): String {
            val s = EnglishAlarmFormatter.number(v)
            val sep = DecimalFormatSymbols.getInstance(locale).decimalSeparator
            return if (sep == '.') s else s.replace('.', sep)
        }
    }
}

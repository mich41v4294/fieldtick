package app.fieldtick.ui.live

import android.content.Context
import app.fieldtick.R
import app.fieldtick.alarms.AlarmKind
import app.fieldtick.engine.AlarmItem
import app.fieldtick.engine.SurveyState
import app.fieldtick.live.LiveFormat
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.AppSettings
import java.util.Locale

/** [LiveStrings] from app resources (follows the current locale of [context]). */
class ResourceLiveStrings(private val context: Context) : LiveStrings {
    private val res get() = context.resources
    private val locale: Locale get() = res.configuration.locales[0] ?: Locale.getDefault()

    override fun alarmTitle(kind: AlarmKind, level: AlarmLevel): String = res.getString(
        when (kind) {
            AlarmKind.CONNECTION -> if (level == AlarmLevel.CONNECTION_LOST) R.string.ft_alarm_connection_lost else R.string.ft_alarm_no_data
            AlarmKind.DOSE_RATE -> when (level) {
                AlarmLevel.DANGER -> R.string.ft_alarm_dose_rate_danger
                AlarmLevel.WARNING -> R.string.ft_alarm_dose_rate_warning
                else -> R.string.ft_alarm_dose_rate_notice
            }
            AlarmKind.RELATIVE -> if (level >= AlarmLevel.WARNING) R.string.ft_alarm_relative_hot else R.string.ft_alarm_relative_interesting
            AlarmKind.HOTSPOT -> R.string.ft_alarm_hotspot
            AlarmKind.SESSION_DOSE -> R.string.ft_alarm_session_dose
            AlarmKind.DETECTOR_BATTERY -> R.string.ft_alarm_detector_battery
            AlarmKind.PHONE_BATTERY -> R.string.ft_alarm_phone_battery
            AlarmKind.DEVICE_DOSE_RATE -> R.string.ft_alarm_device_dose_rate
            AlarmKind.DEVICE_DOSE -> R.string.ft_alarm_device_dose
            AlarmKind.DEVICE_COUNT_RATE -> R.string.ft_alarm_device_count_rate
            AlarmKind.DEVICE_TEMPERATURE -> R.string.ft_alarm_device_temperature
            AlarmKind.DEVICE_BATTERY -> R.string.ft_alarm_device_battery
        },
    )

    override fun alarmDetail(item: AlarmItem, state: SurveyState, settings: AppSettings): String? {
        val r = state.reading
        val unit = settings.display.doseRateUnit
        val a = settings.alarm
        return when (item.kind) {
            AlarmKind.CONNECTION -> state.link.dataAgeMs?.let { res.getString(R.string.ft_alarm_detail_no_data, (it / 1000).toInt()) }
            AlarmKind.DOSE_RATE -> r?.let {
                val limit = when (item.level) {
                    AlarmLevel.DANGER -> a.doseRateDanger
                    AlarmLevel.WARNING -> a.doseRateWarning
                    else -> a.doseRateNotice
                }
                res.getString(
                    R.string.ft_alarm_detail_dose_rate,
                    LiveFormat.doseRate(it.smoothedDoseRateMicroSvH, unit, locale),
                    LiveFormat.doseRate(limit, unit, locale),
                    unit.label,
                )
            }
            AlarmKind.RELATIVE -> (r?.smoothedRatio ?: r?.ratio)?.let { res.getString(R.string.ft_alarm_detail_ratio, LiveFormat.ratio(it, locale)) }
            AlarmKind.HOTSPOT -> r?.sigma?.let { res.getString(R.string.ft_alarm_detail_sigma, LiveFormat.sigma(it, locale)) }
            AlarmKind.SESSION_DOSE -> res.getString(R.string.ft_alarm_detail_session_dose, LiveFormat.dose(state.sessionDoseMicroSv, locale))
            AlarmKind.DETECTOR_BATTERY, AlarmKind.DEVICE_BATTERY ->
                state.device?.batteryPct?.let { res.getString(R.string.ft_alarm_detail_battery, it) }
            AlarmKind.DEVICE_TEMPERATURE -> state.device?.temperatureC?.let { res.getString(R.string.ft_alarm_detail_temperature, it) }
            else -> null
        }
    }

    override fun rockRank(rank: Int, total: Int): String = res.getString(R.string.ft_rock_rank, rank, total)

    override fun simulatorName(): String = res.getString(R.string.ft_live_simulator_name)
}

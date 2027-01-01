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

/** Whether a dose-related alarm's cause is gone, given the current reading. Other kinds never count as cleared here. */
internal object AlarmDetails {
    fun hasCleared(
        kind: AlarmKind,
        level: AlarmLevel,
        doseRateMicroSvH: Double?,
        ratio: Double?,
        sigma: Double?,
        a: app.fieldtick.model.AlarmConfig,
        /** The detector still flags an anomaly (the hero's badge): a hotspot alarm has not cleared whatever the σ now reads. */
        hotspotActive: Boolean = false,
    ): Boolean = when (kind) {
        AlarmKind.DOSE_RATE -> doseRateMicroSvH?.takeIf { it.isFinite() }?.let {
            it < when (level) {
                AlarmLevel.DANGER -> a.doseRateDanger
                AlarmLevel.WARNING -> a.doseRateWarning
                else -> a.doseRateNotice
            }
        } ?: false
        AlarmKind.RELATIVE -> ratio?.takeIf { it.isFinite() }
            ?.let { it < if (level >= AlarmLevel.WARNING) a.relativeHot else a.relativeInteresting } ?: false
        // A reading at or below background is never an anomaly, whatever the detector's flag still holds for a moment.
        AlarmKind.HOTSPOT -> sigma?.takeIf { it.isFinite() }?.let { (!hotspotActive || it <= 0.0) && it < a.hotspotSigma } ?: false
        else -> false
    } && doseRateMicroSvH?.isFinite() == true
}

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
        // A latched alarm whose cause has gone says so instead of quoting numbers below its own threshold
        // ("now -0.4σ"): the banner stays until acknowledged, but never contradicts the reading.
        if (r != null && AlarmDetails.hasCleared(item.kind, item.level, r.smoothedDoseRateMicroSvH, r.smoothedRatio ?: r.ratio, r.sigma, a, r.hotspotActive)) {
            return res.getString(R.string.ft_alarm_detail_cleared, LiveFormat.doseRateText(r.smoothedDoseRateMicroSvH, unit, locale))
        }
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
                    LiveFormat.doseRateText(it.smoothedDoseRateMicroSvH, unit, locale),
                    LiveFormat.doseRateText(limit, unit, locale),
                )
            }
            AlarmKind.RELATIVE -> (r?.smoothedRatio ?: r?.ratio)?.let { res.getString(R.string.ft_alarm_detail_ratio, LiveFormat.ratio(it, locale)) }
            AlarmKind.HOTSPOT -> r?.sigma?.let { res.getString(R.string.ft_alarm_detail_sigma, LiveFormat.sigma(it, locale)) }
            AlarmKind.SESSION_DOSE -> res.getString(R.string.ft_alarm_detail_session_dose, LiveFormat.doseText(state.sessionDoseMicroSv, locale))
            AlarmKind.DETECTOR_BATTERY, AlarmKind.DEVICE_BATTERY ->
                state.device?.batteryPct?.let { res.getString(R.string.ft_alarm_detail_battery, it) }
            AlarmKind.DEVICE_TEMPERATURE -> state.device?.temperatureC?.let { res.getString(R.string.ft_alarm_detail_temperature, it) }
            else -> null
        }
    }

    override fun rockRank(rank: Int, total: Int): String = res.getString(R.string.ft_rock_rank, rank, total)

    override fun simulatorName(): String = res.getString(R.string.ft_live_simulator_name)
}

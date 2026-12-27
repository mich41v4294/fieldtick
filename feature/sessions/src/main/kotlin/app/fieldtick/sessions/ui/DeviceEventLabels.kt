package app.fieldtick.sessions.ui

import androidx.annotation.StringRes
import app.fieldtick.sessions.R

/**
 * Localized wording for the stable names of events a detector reports (the enum names the engine records in the
 * session timeline, e.g. DOSE_RATE_ALARM1). The timeline never shows a raw key: a name that is not listed here is
 * left out and the row falls back to its generic label.
 */
object DeviceEventLabels {
    /** String resource for [name], or null when it is not a known device event. */
    @StringRes
    fun resFor(name: String?): Int? = when (name) {
        "DOSE_RATE_ALARM1" -> R.string.st_dev_dose_rate_alarm1
        "DOSE_RATE_ALARM2" -> R.string.st_dev_dose_rate_alarm2
        "DOSE_RATE_OFFSCALE" -> R.string.st_dev_dose_rate_offscale
        "DOSE_ALARM1" -> R.string.st_dev_dose_alarm1
        "DOSE_ALARM2" -> R.string.st_dev_dose_alarm2
        "DOSE_OFFSCALE" -> R.string.st_dev_dose_offscale
        "COUNT_RATE_ALARM1" -> R.string.st_dev_count_rate_alarm1
        "COUNT_RATE_ALARM2" -> R.string.st_dev_count_rate_alarm2
        "COUNT_RATE_OFFSCALE" -> R.string.st_dev_count_rate_offscale
        "TEMPERATURE_TOO_LOW" -> R.string.st_dev_temp_low
        "TEMPERATURE_TOO_HIGH" -> R.string.st_dev_temp_high
        "BATTERY_EMPTY_ALARM" -> R.string.st_dev_battery_empty
        "LOW_BATTERY_SHUTDOWN" -> R.string.st_dev_low_battery_shutdown
        "POWER_ON" -> R.string.st_dev_power_on
        "POWER_OFF" -> R.string.st_dev_power_off
        "SETTINGS_CHANGED" -> R.string.st_dev_settings_changed
        "DOSE_RESET" -> R.string.st_dev_dose_reset
        "SPECTRUM_RESET" -> R.string.st_dev_spectrum_reset
        "CHARGE_START" -> R.string.st_dev_charge_start
        "CHARGE_STOP" -> R.string.st_dev_charge_stop
        "USER_EVENT" -> R.string.st_dev_user_event
        "TEXT_MESSAGE" -> R.string.st_dev_text_message
        "MEMORY_SNAPSHOT" -> R.string.st_dev_memory_snapshot
        else -> null
    }
}

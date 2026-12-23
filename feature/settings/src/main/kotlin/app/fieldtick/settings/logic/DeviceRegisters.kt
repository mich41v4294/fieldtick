package app.fieldtick.settings.logic

/**
 * Detector sound/vibration event sources (the UI twin of `app.fieldtick.detector.AlertSource`: same names, so the
 * app maps them by name; bits follow the order of that enum). Kept local so the UI module needs no driver types.
 * Display brightness / auto-off choices come from the driver's `DisplaySpec` ([app.fieldtick.settings.DeviceFeatures]).
 */
enum class DeviceSignal(val bit: Int) {
    BUTTONS(0),
    CLICKS(1),
    DOSE_RATE_ALARM_1(2),
    DOSE_RATE_ALARM_2(3),
    DOSE_RATE_OUT_OF_SCALE(4),
    DOSE_ALARM_1(5),
    DOSE_ALARM_2(6),
    DOSE_OUT_OF_SCALE(7);

    val mask: Int get() = 1 shl bit

    val isAlarm: Boolean get() = this != BUTTONS && this != CLICKS

    companion object {
        fun fromMask(mask: Int): Set<DeviceSignal> = entries.filterTo(LinkedHashSet()) { mask and it.mask != 0 }
        fun toMask(signals: Set<DeviceSignal>): Int = signals.fold(0) { acc, s -> acc or s.mask }

        /** Every alarm source, no clicks, no button beeps (the recommended field setup). */
        val ALARMS_ONLY: Set<DeviceSignal> = entries.filterTo(LinkedHashSet()) { it.isAlarm }

        /** True when the mask matches the recommended "alarms only, clicks off" setup. */
        fun isAlarmsOnly(mask: Int): Boolean = fromMask(mask) == ALARMS_ONLY
    }
}

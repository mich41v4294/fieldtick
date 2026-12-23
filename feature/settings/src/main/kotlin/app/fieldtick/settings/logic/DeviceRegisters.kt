package app.fieldtick.settings.logic

/**
 * Detector sound/vibration event sources, mirroring the SOUND_CTRL / VIBRO_CTRL bit layout
 * (see :core:protocol `CtrlBits`). Kept local so the UI module doesn't depend on the protocol.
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

/** RadiaCode display auto-off choices; the register stores an index 0..3. */
object DisplayOffTime {
    val choicesSeconds: List<Int> = listOf(5, 10, 15, 30)

    fun toRegister(seconds: Int): Int {
        val i = choicesSeconds.indexOf(seconds)
        require(i >= 0) { "unsupported display off time: $seconds s" }
        return i
    }

    fun fromRegister(value: Int): Int? = choicesSeconds.getOrNull(value)
}

/** Display brightness register range (DISP_BRT). */
object DisplayBrightness {
    const val MIN = 0
    const val MAX = 9
}

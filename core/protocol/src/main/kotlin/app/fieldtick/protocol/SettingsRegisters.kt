package app.fieldtick.protocol

/*
 * Writable settings: encodings and the device's own limits.
 *
 * Sources (MIT, see NOTICE):
 *  - cdump/radiacode `radiacode.py` setters: set_display_brightness (DISP_BRT 0..9),
 *    set_display_off_time (DISP_OFF_TIME index: 5 s→0, 10 s→1, 15 s→2, 30 s→3),
 *    set_display_direction (DISP_DIR 0=auto, 1=right, 2=left), set_sound_on / set_vibro_on,
 *    set_sound_ctrl / set_vibro_ctrl (event masks, CLICKS never for vibration), set_language
 *    (DEVICE_LANG = 1 for "en", 0 for "ru"), set_device_on (DEVICE_ON), set_energy_calib
 *    (WR_VIRT_STRING ENERGY_CALIB, 3 × f32), get/set_alarm_limits (DR_LEV µR/h, DS_LEV µR,
 *    CR_LEV counts/10 s, DS_UNITS 1=Sv, CR_UNITS 1=cpm; levels are stored in these fixed units
 *    whatever the display units are).
 *  - 303Bryan/ha-radiacode entities (hardware-tested): DISP_ON and DISP_BACKLT_ON switches, the same
 *    DISP_DIR / DISP_OFF_TIME mappings, alarm numbers in µR/h, µR and counts/10 s.
 *  - The device's `[DeviceParams]` (VS.CONFIGURATION): VSFR_DISP_OFF_TIME lists the auto-off
 *    choices in register order ("5 s;10 s;15 s;30 s;2 min;5 min" on 4.14/4.15, so indices 4 and 5
 *    are 2 and 5 min — inferred from that list, not from a reference client; verify on hardware),
 *    DispBacklight the brightness range, *_AlarmMin/Max/DefL* the alarm limits.
 *
 * Undocumented (read-only in the app; writable only through the developer register write):
 * SOUND_VOL, SOUND_BUTTON, LEDS_*, LEDn_BRT, ALARM_MODE, DISP_CONTR, DISP_CTRL, CPS_FILTER,
 * RAW_FILTER, USE_nSv_h.
 */
object RcSettings {
    const val DIR_AUTO = 0
    const val DIR_RIGHT = 1
    const val DIR_LEFT = 2

    const val LANG_RU = 0
    const val LANG_EN = 1

    /** DS_UNITS: 1 = Sievert, 0 = Roentgen (cdump get_alarm_limits). */
    const val DS_UNITS_SV = 1
    /** CR_UNITS: 1 = counts per minute, 0 = counts per second. */
    const val CR_UNITS_CPM = 1

    /** cdump's auto-off choices, used when the configuration doesn't list them. */
    val DEFAULT_AUTO_OFF_S = listOf(5, 10, 15, 30)
    val DEFAULT_BRIGHTNESS = 0..9

    /**
     * Parses `VSFR_DISP_OFF_TIME` — `"5 s;10 s;15 s;30 s;2 min;5 min"` (4.15, quoted) or
     * `5 s|5 с;10 s|10 с;…` (4.14, Russian after `|`) — into seconds in register order.
     * Null if any item is unreadable (then use [DEFAULT_AUTO_OFF_S]).
     */
    fun parseAutoOff(param: String?): List<Int>? {
        val items = param?.trim()?.trim('"')?.split(';')?.map { it.substringBefore('|').trim() }?.filter { it.isNotEmpty() } ?: return null
        if (items.isEmpty()) return null
        val out = items.map { item ->
            val m = Regex("""^(\d+)\s*(s|sec|min|m|h)$""", RegexOption.IGNORE_CASE).matchEntire(item) ?: return null
            val n = m.groupValues[1].toInt()
            when (m.groupValues[2].lowercase()) { "s", "sec" -> n; "min", "m" -> n * 60; else -> n * 3600 }
        }
        return out.takeIf { it.toSet().size == it.size }
    }

    /** `DispBacklight=0-9`. */
    fun parseRange(param: String?): IntRange? {
        val m = Regex("""^\s*(\d+)\s*-\s*(\d+)\s*$""").matchEntire(param ?: return null) ?: return null
        val a = m.groupValues[1].toInt()
        val b = m.groupValues[2].toInt()
        return if (a <= b) a..b else null
    }

    /** Device limits of one alarm quantity, in register units (µR/h, µR, counts/10 s). */
    data class RegisterLimits(val min: Long, val max: Long, val defaults: List<Long>)

    /**
     * Alarm limits from `[DeviceParams]` (rem and rem/h → ×1e6 = µR, µR/h; cps → ×10 = counts/10 s),
     * falling back to the bundled 4.15 values for missing parameters.
     */
    fun alarmLimits(config: DeviceConfig?): Map<Quantity, RegisterLimits> {
        val fallback = if (config === DEFAULTS) null else DEFAULTS
        fun p(name: String): Double? = config?.param(name)?.trim()?.toDoubleOrNull() ?: fallback?.param(name)?.trim()?.toDoubleOrNull()
        fun limits(prefix: String, unit: String, scale: Double): RegisterLimits? {
            val min = p("${prefix}_AlarmMin_$unit") ?: return null
            val max = p("${prefix}_AlarmMax_$unit") ?: return null
            val n = p("${prefix}_AlarmsNum")?.toInt() ?: 2
            val defaults = (1..n).mapNotNull { i -> p("${prefix}_AlarmDefL${i}_$unit") }.map { Math.round(it * scale) }
            return RegisterLimits(maxOf(1L, Math.round(min * scale)), Math.round(max * scale), defaults)
        }
        return buildMap {
            limits("DR", "rem_h", 1e6)?.let { put(Quantity.DOSE_RATE, it) }
            limits("DS", "rem", 1e6)?.let { put(Quantity.DOSE, it) }
            limits("CR", "cps", 10.0)?.let { put(Quantity.COUNT_RATE, it) }
        }
    }

    enum class Quantity { DOSE_RATE, DOSE, COUNT_RATE }

    private val DEFAULTS: DeviceConfig by lazy { DeviceConfig.bundled415() }
}

/** Turns the detector off (cdump `set_device_on(False)`). The device may drop the link before replying. */
suspend fun RadiacodeClient.powerOff() = writeVsfr(Vsfr.DEVICE_ON, 0)

/** `WR_VIRT_STRING ENERGY_CALIB`: `[u32 id][u32 12][3 × f32]` (cdump `set_energy_calib`). */
suspend fun RadiacodeClient.writeEnergyCalibration(a0: Float, a1: Float, a2: Float) {
    val coef = ByteWriter(12).f32(a0).f32(a1).f32(a2).toByteArray()
    val args = ByteWriter(8 + coef.size).i32(VS.ENERGY_CALIB).i32(coef.size).bytes(coef).toByteArray()
    Framing.requireOk(execute(Cmd.WR_VIRT_STRING, args), "energy calibration write")
}

package app.fieldtick.safecast.data

import app.fieldtick.community.data.DoseUnits
import app.fieldtick.community.data.Reading

/**
 * Safecast units → [Reading], converting count rates **only with the factors Safecast itself uses**.
 *
 * Authority: the CPM → µSv/h multipliers in Safecast's own map export
 * (github.com/Safecast/safecastapi `cron/dump_measurements_ios.sql`, same constants in
 * the `script/manual_exports` SQL files); the bGeigie factor 334 is also the bGeigie Nano firmware's
 * `NANO_CPM_FACTOR` (github.com/Safecast/bGeigieNanoKit `NanoConfig.h`) and bGeigieZen's `cpmf=334`.
 * Device ids → models from api.safecast.org/en-US/devices.
 *
 * - `usv` / `microsievert`: already µSv/h.
 * - `cpm` with no `device_id`: bGeigie (LND 7317 pancake), 334 CPM per µSv/h (Cs-137).
 * - `cpm` with a known legacy `device_id`: that device's factor (350 / 100 / 132).
 * - anything else in counts (unknown device, id 21's provisional factor, cps): raw, not converted.
 * - other units ("status", "celsius", …): not a dose rate → null (the reading is skipped).
 */
object SafecastUnits {
    const val BGEIGIE_CPM_PER_USV = 334.0

    data class Device(val model: String, val cpmPerMicroSvH: Double?)

    /** Legacy devices with a factor in Safecast's export SQL (id → model, CPM per µSv/h). */
    val DEVICES: Map<Long, Device> = buildMap {
        // 350 CPM/µSv/h — LND 7317 / 7313 pancakes in Medcom instruments.
        put(5L, Device("Medcom Inspector Alert (LND 7317)", 350.0))
        put(15L, Device("Medcom Onyx (LND 7313)", 350.0))
        put(16L, Device("Medcom Onyx (LND 7313)", 350.0))
        put(17L, Device("Medcom Onyx (LND 7313)", 350.0))
        put(18L, Device("Medcom Onyx (LND 7317)", 350.0))
        put(22L, Device("Medcom bGeigie Nano (LND 7313)", 350.0))
        // 100 CPM/µSv/h — LND 712 end-window tubes.
        put(6L, Device("Medcom CRM100 (LND 712)", 100.0))
        put(7L, Device("Radalert 100 (LND 712)", 100.0))
        put(11L, Device("Gamma-Scout (LND 712)", 100.0))
        put(13L, Device("Aware RM-60 Pro (LND 712)", 100.0))
        put(23L, Device("iRad Alpha (LND 712)", 100.0))
        // 132 CPM/µSv/h — SBM-20 class tubes.
        put(4L, Device("Quarta Radex RD1503", 132.0))
        put(9L, Device("Ecotest TERRA-P", 132.0))
        put(10L, Device("SOEKS 01M (SBM-20)", 132.0))
        put(12L, Device("MightyOhm (SBM-20)", 132.0))
        put(19L, Device("GQ GMC-300 (M4011)", 132.0))
        put(24L, Device("Geiger Fukushima (STS-5)", 132.0))
        // Factor marked "TEMPORARY" in their SQL: name only, counts stay raw.
        put(21L, Device("Bee Research GS-1100R (Ludlum 44-2)", null))
    }

    // Ids 69 and 89 also carry 350 in their SQL but are not listed on the devices page.
    private val EXTRA_350 = setOf(69L, 89L)

    fun deviceName(deviceId: Long?): String? = when {
        deviceId == null -> null
        else -> DEVICES[deviceId]?.model ?: "Device #$deviceId"
    }

    /** A dose-rate reading, or null when the unit is not a radiation reading. */
    fun reading(value: Double, unit: String?, deviceId: Long?): Reading? {
        val u = unit?.trim()?.lowercase().orEmpty()
        return when (u) {
            "usv", "microsievert", "usv/h", "µsv/h" -> Reading(value, DoseUnits.MICRO_SV_H, value)
            "cpm" -> {
                val factor = when {
                    deviceId == null -> BGEIGIE_CPM_PER_USV
                    deviceId in EXTRA_350 -> 350.0
                    else -> DEVICES[deviceId]?.cpmPerMicroSvH
                }
                if (factor == null) {
                    Reading(value, "cpm", null)
                } else {
                    val what = if (deviceId == null) "bGeigie, LND 7317" else DEVICES[deviceId]?.model ?: "device #$deviceId"
                    Reading(value, "cpm", value / factor, conversion = "${factor.toInt()} CPM/µSv/h ($what, Cs-137)")
                }
            }
            "cps" -> Reading(value, "cps", null)
            else -> null
        }
    }
}

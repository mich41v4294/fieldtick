package app.fieldtick.settings.logic

import app.fieldtick.settings.DeviceAlarmQuantity
import app.fieldtick.settings.DeviceAlarmRangeUi
import app.fieldtick.settings.DeviceControlsUi
import app.fieldtick.settings.DeviceCountUnitUi
import app.fieldtick.settings.DeviceDoseUnitUi
import java.util.Locale
import kotlin.math.abs

/**
 * Detector alarm levels as the user sees them. The detector stores µR/h, µR and counts/10 s
 * whatever its display units are; FieldTick passes µSv/h, µSv and cps (1 µSv = 100 µR, fixed).
 * The editor shows the unit the detector itself displays, so the numbers match its screen.
 */
object DeviceAlarmLevels {
    /** Shown value = app value × factor. */
    fun factor(q: DeviceAlarmQuantity, dose: DeviceDoseUnitUi?, count: DeviceCountUnitUi?): Double = when (q) {
        DeviceAlarmQuantity.DOSE_RATE, DeviceAlarmQuantity.DOSE -> if (dose == DeviceDoseUnitUi.ROENTGEN) 100.0 else 1.0
        DeviceAlarmQuantity.COUNT_RATE -> if (count == DeviceCountUnitUi.CPM) 60.0 else 1.0
    }

    fun unit(q: DeviceAlarmQuantity, dose: DeviceDoseUnitUi?, count: DeviceCountUnitUi?): String = when (q) {
        DeviceAlarmQuantity.DOSE_RATE -> if (dose == DeviceDoseUnitUi.ROENTGEN) "\u03BCR/h" else "\u03BCSv/h"
        DeviceAlarmQuantity.DOSE -> if (dose == DeviceDoseUnitUi.ROENTGEN) "\u03BCR" else "\u03BCSv"
        DeviceAlarmQuantity.COUNT_RATE -> if (count == DeviceCountUnitUi.CPM) "cpm" else "cps"
    }

    fun toShown(q: DeviceAlarmQuantity, appValue: Double, dose: DeviceDoseUnitUi?, count: DeviceCountUnitUi?) = appValue * factor(q, dose, count)
    fun fromShown(q: DeviceAlarmQuantity, shown: Double, dose: DeviceDoseUnitUi?, count: DeviceCountUnitUi?) = shown / factor(q, dose, count)

    /**
     * Compact label with an SI prefix that keeps the number short: 9 999 999.99 µSv → "10 Sv",
     * 1 200 µR/h → "1.2 mR/h", 60 cps → "60 cps".
     */
    fun label(q: DeviceAlarmQuantity, appValue: Double, dose: DeviceDoseUnitUi?, count: DeviceCountUnitUi?, locale: Locale): String {
        val shown = toShown(q, appValue, dose, count)
        val unit = unit(q, dose, count)
        if (q == DeviceAlarmQuantity.COUNT_RATE) return "${Fmt.significant(shown, locale)} $unit"
        val base = unit.removePrefix("\u03BC")
        return when {
            abs(shown) >= 1e6 -> "${Fmt.significant(shown / 1e6, locale)} $base"
            abs(shown) >= 1e3 -> "${Fmt.significant(shown / 1e3, locale)} m$base"
            else -> "${Fmt.significant(shown, locale)} $unit"
        }
    }

    enum class Issue { OUT_OF_RANGE, ABOVE_LEVEL_2, BELOW_LEVEL_1 }

    /** Why [appValue] can't be level [level] of [q], or null. Uses the device's range and the other level. */
    fun validate(q: DeviceAlarmQuantity, level: Int, appValue: Double, controls: DeviceControlsUi, range: DeviceAlarmRangeUi?): Issue? {
        if (!appValue.isFinite() || appValue <= 0.0) return Issue.OUT_OF_RANGE
        if (range != null) {
            val half = range.resolution / 2
            if (appValue < range.min - half || appValue > range.max + half) return Issue.OUT_OF_RANGE
        }
        val other = controls.alarm(q, if (level == 1) 2 else 1) ?: return null
        val eps = (range?.resolution ?: 0.0) / 2
        return when {
            level == 1 && appValue > other + eps -> Issue.ABOVE_LEVEL_2
            level == 2 && appValue < other - eps -> Issue.BELOW_LEVEL_1
            else -> null
        }
    }
}

package app.fieldtick.settings.logic

import app.fieldtick.model.AlarmConfig
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Linked updates for the alarm sliders: moving one slider pushes its neighbours along so each
 * group keeps its ordering — the dose ladder (notice < warning < danger), the background-relative
 * pair (interesting < hot) and the no-data watchdog (warn < alarm) all run upwards, while the
 * battery pairs run the other way (the percentage *falls* as severity rises, so critical sits
 * *below* warn).
 *
 * Pure functions on [AlarmConfig]: the alarm screen commits every slider release through them, so
 * the behaviour lives in the state layer and is testable, not just drawn. [AlarmValidation] still
 * flags values that arrive inconsistent some other way (backup restore, older app version).
 *
 * Pushes are minimal: a neighbour moves only as far as the ordering requires, onto its group's
 * natural grid (dose: [LogSteps.doseRateMicroSvH], interesting: 0.5× steps, hot: 1× steps,
 * watchdog: 1 s, battery: 5 %). When the grid runs out (the top dose stage dragged to the last
 * step, say) the push is impossible and that value is left as is — the screen limits slider
 * travel (see `DoseThresholdRow`) so a drag can never reach that case.
 */
object AlarmLinking {

    // ---- dose-rate ladder (µSv/h, ascending) ---------------------------------------------------

    /**
     * Applies a dose-rate ladder value (a [LogSteps.doseRateMicroSvH] step) and pushes the stages
     * above/below it so notice < warning < danger stays strict. [field] must be one of
     * [AlarmField.DOSE_NOTICE], [AlarmField.DOSE_WARNING], [AlarmField.DOSE_DANGER].
     */
    fun withDoseStep(c: AlarmConfig, field: AlarmField, microSvH: Double): AlarmConfig {
        val steps = LogSteps.doseRateMicroSvH
        val ladder = doubleArrayOf(c.doseRateNotice, c.doseRateWarning, c.doseRateDanger)
        val moved = when (field) {
            AlarmField.DOSE_NOTICE -> 0
            AlarmField.DOSE_WARNING -> 1
            AlarmField.DOSE_DANGER -> 2
            else -> throw IllegalArgumentException("not a dose ladder field: $field")
        }
        ladder[moved] = microSvH
        // Push everything above the dragged stage up, then everything below it down.
        for (i in moved + 1..2) {
            if (ladder[i] <= ladder[i - 1]) nextStep(steps, ladder[i - 1])?.let { ladder[i] = it }
        }
        for (i in moved - 1 downTo 0) {
            if (ladder[i] >= ladder[i + 1]) prevStep(steps, ladder[i + 1])?.let { ladder[i] = it }
        }
        return c.copy(doseRateNotice = ladder[0], doseRateWarning = ladder[1], doseRateDanger = ladder[2])
    }

    private fun nextStep(steps: List<Double>, v: Double): Double? = steps.firstOrNull { it > v }
    private fun prevStep(steps: List<Double>, v: Double): Double? = steps.lastOrNull { it < v }

    // ---- background-relative pair (× background, ascending) ------------------------------------

    /** Slider bounds; interesting moves in 0.5× steps, hot in 1× steps. */
    const val RELATIVE_INTERESTING_MIN = 1.5
    const val RELATIVE_INTERESTING_MAX = 10.0
    const val RELATIVE_HOT_MIN = 2.0
    const val RELATIVE_HOT_MAX = 30.0

    /** Moves the "interesting" threshold; the "hot" threshold is pushed above it when crossed. */
    fun withRelativeInteresting(c: AlarmConfig, times: Double): AlarmConfig {
        val interesting = times.coerceIn(RELATIVE_INTERESTING_MIN, RELATIVE_INTERESTING_MAX)
        val hot = if (c.relativeHot <= interesting) ceil(interesting + 1.0) else c.relativeHot
        return c.copy(relativeInteresting = interesting, relativeHot = min(hot, RELATIVE_HOT_MAX))
    }

    /** Moves the "hot" threshold; "interesting" is pulled below it when crossed. */
    fun withRelativeHot(c: AlarmConfig, times: Double): AlarmConfig {
        val hot = times.coerceIn(RELATIVE_HOT_MIN, RELATIVE_HOT_MAX)
        val interesting =
            if (c.relativeInteresting >= hot) max(RELATIVE_INTERESTING_MIN, floor(hot) - 0.5) else c.relativeInteresting
        return c.copy(relativeInteresting = interesting, relativeHot = hot)
    }

    // ---- no-data watchdog (ms, ascending) -------------------------------------------------------

    /** Moves the connection-lost warning; the alarm is pushed ≥ 1 s after it when crossed. */
    fun withNoDataWarn(c: AlarmConfig, ms: Long): AlarmConfig {
        val warn = ms.coerceAtLeast(AlarmValidation.MIN_NO_DATA_MS)
        val alarm = if (c.noDataAlarmMs <= warn) warn + 1_000 else c.noDataAlarmMs
        return c.copy(noDataWarnMs = warn, noDataAlarmMs = alarm)
    }

    /** Moves the connection-lost alarm; the warning is pulled ≥ 1 s before it when crossed. */
    fun withNoDataAlarm(c: AlarmConfig, ms: Long): AlarmConfig {
        val alarm = ms.coerceAtLeast(AlarmValidation.MIN_NO_DATA_MS)
        val warn = if (c.noDataWarnMs >= alarm) (alarm - 1_000).coerceAtLeast(AlarmValidation.MIN_NO_DATA_MS) else c.noDataWarnMs
        return c.copy(noDataWarnMs = warn, noDataAlarmMs = alarm)
    }

    // ---- battery pairs (% , descending: critical below warn) ------------------------------------

    /** Percentage-point gap kept between the two sliders (their step is 5 %). */
    const val BATTERY_GAP_PCT = 5

    /** Moves the detector battery pair; keeps critical at least [BATTERY_GAP_PCT] below warn. */
    fun withDetectorBattery(c: AlarmConfig, warnPct: Int, criticalPct: Int): AlarmConfig {
        val (warn, critical) = orderedBattery(warnPct, criticalPct)
        return c.copy(detectorBatteryWarnPct = warn, detectorBatteryCriticalPct = critical)
    }

    /** Moves the phone battery pair; keeps critical at least [BATTERY_GAP_PCT] below warn. */
    fun withPhoneBattery(c: AlarmConfig, warnPct: Int, criticalPct: Int): AlarmConfig {
        val (warn, critical) = orderedBattery(warnPct, criticalPct)
        return c.copy(phoneBatteryWarnPct = warn, phoneBatteryCriticalPct = critical)
    }

    /**
     * Battery severity runs backwards (the percentage falls as the level rises), so the invariant
     * is critical < warn inside the sliders' ranges (warn 10..50, critical 5..45). A critical at
     * or above warn is pushed back down by [BATTERY_GAP_PCT]; with the ranges above that always
     * stays on the grid (warn ≥ 10 → critical ≥ 5).
     */
    private fun orderedBattery(warnPct: Int, criticalPct: Int): Pair<Int, Int> {
        var warn = warnPct.coerceIn(10, 50)
        var critical = criticalPct.coerceIn(5, 45)
        if (critical >= warn) critical = warn - BATTERY_GAP_PCT
        return warn to critical
    }
}
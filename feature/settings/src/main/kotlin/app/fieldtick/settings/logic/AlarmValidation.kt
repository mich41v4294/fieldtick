package app.fieldtick.settings.logic

import app.fieldtick.model.AlarmConfig

/** Which alarm field an [AlarmIssue] refers to, so the UI can attach the message to the right row. */
enum class AlarmField {
    DOSE_NOTICE, DOSE_WARNING, DOSE_DANGER,
    RELATIVE_INTERESTING, RELATIVE_HOT,
    HOTSPOT_SIGMA, SESSION_DOSE,
    NO_DATA_WARN, NO_DATA_ALARM,
    DETECTOR_BATTERY_WARN, DETECTOR_BATTERY_CRITICAL,
    PHONE_BATTERY_WARN, PHONE_BATTERY_CRITICAL,
}

enum class AlarmIssue(val field: AlarmField, val blocking: Boolean) {
    /** Values must be positive. */
    DOSE_NOTICE_NOT_POSITIVE(AlarmField.DOSE_NOTICE, true),
    /** notice < warning < danger. */
    DOSE_WARNING_NOT_ABOVE_NOTICE(AlarmField.DOSE_WARNING, true),
    DOSE_DANGER_NOT_ABOVE_WARNING(AlarmField.DOSE_DANGER, true),
    RELATIVE_INTERESTING_TOO_LOW(AlarmField.RELATIVE_INTERESTING, true),
    RELATIVE_HOT_NOT_ABOVE_INTERESTING(AlarmField.RELATIVE_HOT, true),
    /** Below 3σ the false-alarm rate becomes annoying (several per hour). Advisory only. */
    HOTSPOT_SIGMA_NOISY(AlarmField.HOTSPOT_SIGMA, false),
    HOTSPOT_SIGMA_OUT_OF_RANGE(AlarmField.HOTSPOT_SIGMA, true),
    SESSION_DOSE_NOT_POSITIVE(AlarmField.SESSION_DOSE, true),
    NO_DATA_WARN_TOO_SHORT(AlarmField.NO_DATA_WARN, true),
    NO_DATA_ALARM_NOT_AFTER_WARN(AlarmField.NO_DATA_ALARM, true),
    DETECTOR_BATTERY_CRITICAL_NOT_BELOW_WARN(AlarmField.DETECTOR_BATTERY_CRITICAL, true),
    PHONE_BATTERY_CRITICAL_NOT_BELOW_WARN(AlarmField.PHONE_BATTERY_CRITICAL, true),
}

/**
 * Pure validation of [AlarmConfig]. The settings UI clamps paired sliders so they cannot cross,
 * and rejects dialog input that would; this check additionally flags inconsistent values that
 * arrived some other way (restore from backup, older app version).
 */
object AlarmValidation {
    const val MIN_SIGMA = 2.0
    const val MAX_SIGMA = 8.0
    const val NOISY_SIGMA_BELOW = 3.0
    const val MIN_NO_DATA_MS = 1_000L

    fun check(c: AlarmConfig): List<AlarmIssue> = buildList {
        if (!(c.doseRateNotice > 0.0)) add(AlarmIssue.DOSE_NOTICE_NOT_POSITIVE)
        if (!(c.doseRateWarning > c.doseRateNotice)) add(AlarmIssue.DOSE_WARNING_NOT_ABOVE_NOTICE)
        if (!(c.doseRateDanger > c.doseRateWarning)) add(AlarmIssue.DOSE_DANGER_NOT_ABOVE_WARNING)
        if (!(c.relativeInteresting > 1.0)) add(AlarmIssue.RELATIVE_INTERESTING_TOO_LOW)
        if (!(c.relativeHot > c.relativeInteresting)) add(AlarmIssue.RELATIVE_HOT_NOT_ABOVE_INTERESTING)
        if (c.hotspotSigma !in MIN_SIGMA..MAX_SIGMA) add(AlarmIssue.HOTSPOT_SIGMA_OUT_OF_RANGE)
        else if (c.hotspotSigma < NOISY_SIGMA_BELOW) add(AlarmIssue.HOTSPOT_SIGMA_NOISY)
        if (!(c.sessionDoseMicroSv > 0.0)) add(AlarmIssue.SESSION_DOSE_NOT_POSITIVE)
        if (c.noDataWarnMs < MIN_NO_DATA_MS) add(AlarmIssue.NO_DATA_WARN_TOO_SHORT)
        if (c.noDataAlarmMs <= c.noDataWarnMs) add(AlarmIssue.NO_DATA_ALARM_NOT_AFTER_WARN)
        if (c.detectorBatteryCriticalPct >= c.detectorBatteryWarnPct) add(AlarmIssue.DETECTOR_BATTERY_CRITICAL_NOT_BELOW_WARN)
        if (c.phoneBatteryCriticalPct >= c.phoneBatteryWarnPct) add(AlarmIssue.PHONE_BATTERY_CRITICAL_NOT_BELOW_WARN)
    }

    fun blockingIssues(c: AlarmConfig): List<AlarmIssue> = check(c).filter { it.blocking }

    fun issuesFor(c: AlarmConfig, field: AlarmField): List<AlarmIssue> = check(c).filter { it.field == field }

    /**
     * Applies a candidate dose-rate threshold (µSv/h) and returns the updated config, or the
     * first blocking issue it would introduce on the dose ladder.
     */
    fun withDoseThreshold(c: AlarmConfig, field: AlarmField, microSvH: Double): Result {
        val next = when (field) {
            AlarmField.DOSE_NOTICE -> c.copy(doseRateNotice = microSvH)
            AlarmField.DOSE_WARNING -> c.copy(doseRateWarning = microSvH)
            AlarmField.DOSE_DANGER -> c.copy(doseRateDanger = microSvH)
            AlarmField.SESSION_DOSE -> c.copy(sessionDoseMicroSv = microSvH)
            else -> throw IllegalArgumentException("not a dose field: $field")
        }
        val ladder = setOf(
            AlarmIssue.DOSE_NOTICE_NOT_POSITIVE,
            AlarmIssue.DOSE_WARNING_NOT_ABOVE_NOTICE,
            AlarmIssue.DOSE_DANGER_NOT_ABOVE_WARNING,
            AlarmIssue.SESSION_DOSE_NOT_POSITIVE,
        )
        val before = check(c).filter { it in ladder }.toSet()
        val introduced = check(next).firstOrNull { it in ladder && it !in before }
        return if (introduced != null) Result.Rejected(introduced) else Result.Ok(next)
    }

    sealed interface Result {
        data class Ok(val config: AlarmConfig) : Result
        data class Rejected(val issue: AlarmIssue) : Result
    }
}

/**
 * "Nice" 1-2-5 values used by the logarithmic dose-rate slider (µSv/h): the ladder spans
 * decades, so a linear slider would be useless. Custom values can still be typed in.
 */
object LogSteps {
    val doseRateMicroSvH: List<Double> = listOf(
        0.1, 0.2, 0.3, 0.5, 1.0, 2.0, 3.0, 5.0, 10.0, 20.0, 30.0, 50.0, 100.0, 200.0, 300.0, 500.0, 1000.0,
    )
    val sessionDoseMicroSv: List<Double> = listOf(
        1.0, 2.0, 3.0, 5.0, 10.0, 20.0, 30.0, 50.0, 100.0, 200.0, 500.0, 1000.0,
    )

    /**
     * Indices of [steps] strictly between the neighbouring thresholds (null = unbounded).
     * Empty when no step fits, in which case the slider must be hidden (typed values only).
     */
    fun allowedRange(steps: List<Double>, lowerExclusive: Double?, upperExclusive: Double?): IntRange {
        val min = if (lowerExclusive == null) 0 else steps.indexOfFirst { it > lowerExclusive }.let { if (it < 0) steps.size else it }
        val max = if (upperExclusive == null) steps.lastIndex else steps.indexOfLast { it < upperExclusive }
        return min..max
    }

    /** Index of the step closest to [value] on a log scale. */
    fun nearestIndex(steps: List<Double>, value: Double): Int {
        if (!(value > 0)) return 0
        val lv = kotlin.math.ln(value)
        return steps.indices.minBy { kotlin.math.abs(kotlin.math.ln(steps[it]) - lv) }
    }
}

package app.fieldtick.settings.logic

import app.fieldtick.model.AlarmConfig
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AlarmValidationTest {
    @Test fun defaultsAreValid() {
        assertThat(AlarmValidation.check(AlarmConfig())).isEmpty()
    }

    @Test fun ladderOrder() {
        val c = AlarmConfig(doseRateNotice = 10.0, doseRateWarning = 10.0, doseRateDanger = 5.0)
        assertThat(AlarmValidation.check(c)).containsExactly(
            AlarmIssue.DOSE_WARNING_NOT_ABOVE_NOTICE,
            AlarmIssue.DOSE_DANGER_NOT_ABOVE_WARNING,
        )
        assertThat(AlarmValidation.check(AlarmConfig(doseRateNotice = 0.0))).contains(AlarmIssue.DOSE_NOTICE_NOT_POSITIVE)
        assertThat(AlarmValidation.check(AlarmConfig(doseRateNotice = Double.NaN))).contains(AlarmIssue.DOSE_NOTICE_NOT_POSITIVE)
    }

    @Test fun relativeOrder() {
        assertThat(AlarmValidation.check(AlarmConfig(relativeInteresting = 5.0, relativeHot = 5.0)))
            .containsExactly(AlarmIssue.RELATIVE_HOT_NOT_ABOVE_INTERESTING)
        assertThat(AlarmValidation.check(AlarmConfig(relativeInteresting = 1.0)))
            .contains(AlarmIssue.RELATIVE_INTERESTING_TOO_LOW)
    }

    @Test fun sigma() {
        assertThat(AlarmValidation.check(AlarmConfig(hotspotSigma = 2.5))).containsExactly(AlarmIssue.HOTSPOT_SIGMA_NOISY)
        assertThat(AlarmIssue.HOTSPOT_SIGMA_NOISY.blocking).isFalse()
        assertThat(AlarmValidation.blockingIssues(AlarmConfig(hotspotSigma = 2.5))).isEmpty()
        assertThat(AlarmValidation.check(AlarmConfig(hotspotSigma = 9.0))).containsExactly(AlarmIssue.HOTSPOT_SIGMA_OUT_OF_RANGE)
        assertThat(AlarmValidation.check(AlarmConfig(hotspotSigma = 1.0))).containsExactly(AlarmIssue.HOTSPOT_SIGMA_OUT_OF_RANGE)
    }

    @Test fun watchdogAndBatteries() {
        assertThat(AlarmValidation.check(AlarmConfig(noDataWarnMs = 15_000, noDataAlarmMs = 15_000)))
            .containsExactly(AlarmIssue.NO_DATA_ALARM_NOT_AFTER_WARN)
        assertThat(AlarmValidation.check(AlarmConfig(noDataWarnMs = 500, noDataAlarmMs = 15_000)))
            .containsExactly(AlarmIssue.NO_DATA_WARN_TOO_SHORT)
        assertThat(AlarmValidation.check(AlarmConfig(detectorBatteryWarnPct = 10, detectorBatteryCriticalPct = 10)))
            .containsExactly(AlarmIssue.DETECTOR_BATTERY_CRITICAL_NOT_BELOW_WARN)
        assertThat(AlarmValidation.check(AlarmConfig(phoneBatteryWarnPct = 10, phoneBatteryCriticalPct = 20)))
            .containsExactly(AlarmIssue.PHONE_BATTERY_CRITICAL_NOT_BELOW_WARN)
        assertThat(AlarmValidation.check(AlarmConfig(sessionDoseMicroSv = 0.0)))
            .containsExactly(AlarmIssue.SESSION_DOSE_NOT_POSITIVE)
    }

    @Test fun issuesForField() {
        val c = AlarmConfig(doseRateWarning = 0.5)
        assertThat(AlarmValidation.issuesFor(c, AlarmField.DOSE_WARNING)).containsExactly(AlarmIssue.DOSE_WARNING_NOT_ABOVE_NOTICE)
        assertThat(AlarmValidation.issuesFor(c, AlarmField.DOSE_DANGER)).isEmpty()
    }

    @Test fun withDoseThresholdAcceptsValidEdits() {
        val r = AlarmValidation.withDoseThreshold(AlarmConfig(), AlarmField.DOSE_WARNING, 20.0)
        assertThat(r).isEqualTo(AlarmValidation.Result.Ok(AlarmConfig(doseRateWarning = 20.0)))
        val s = AlarmValidation.withDoseThreshold(AlarmConfig(), AlarmField.SESSION_DOSE, 50.0)
        assertThat(s).isEqualTo(AlarmValidation.Result.Ok(AlarmConfig(sessionDoseMicroSv = 50.0)))
    }

    @Test fun withDoseThresholdRejectsCrossing() {
        assertThat(AlarmValidation.withDoseThreshold(AlarmConfig(), AlarmField.DOSE_NOTICE, 10.0))
            .isEqualTo(AlarmValidation.Result.Rejected(AlarmIssue.DOSE_WARNING_NOT_ABOVE_NOTICE))
        assertThat(AlarmValidation.withDoseThreshold(AlarmConfig(), AlarmField.DOSE_DANGER, 5.0))
            .isEqualTo(AlarmValidation.Result.Rejected(AlarmIssue.DOSE_DANGER_NOT_ABOVE_WARNING))
        assertThat(AlarmValidation.withDoseThreshold(AlarmConfig(), AlarmField.DOSE_NOTICE, 0.0))
            .isEqualTo(AlarmValidation.Result.Rejected(AlarmIssue.DOSE_NOTICE_NOT_POSITIVE))
        assertThat(AlarmValidation.withDoseThreshold(AlarmConfig(), AlarmField.SESSION_DOSE, -1.0))
            .isEqualTo(AlarmValidation.Result.Rejected(AlarmIssue.SESSION_DOSE_NOT_POSITIVE))
    }

    @Test fun withDoseThresholdAllowsFixingAnAlreadyBrokenLadder() {
        // Restored config with warning below notice: raising warning fixes it and must be accepted.
        val broken = AlarmConfig(doseRateNotice = 5.0, doseRateWarning = 2.0, doseRateDanger = 100.0)
        val r = AlarmValidation.withDoseThreshold(broken, AlarmField.DOSE_WARNING, 10.0)
        assertThat(r).isInstanceOf(AlarmValidation.Result.Ok::class.java)
    }

    @Test(expected = IllegalArgumentException::class)
    fun withDoseThresholdRejectsNonDoseField() {
        AlarmValidation.withDoseThreshold(AlarmConfig(), AlarmField.HOTSPOT_SIGMA, 1.0)
    }

    @Test fun allowedRangeKeepsLadderOrder() {
        val steps = LogSteps.doseRateMicroSvH
        val notice = LogSteps.allowedRange(steps, null, 10.0)
        assertThat(steps[notice.first]).isEqualTo(0.1)
        assertThat(steps[notice.last]).isEqualTo(5.0)
        val warning = LogSteps.allowedRange(steps, 1.0, 100.0)
        assertThat(steps[warning.first]).isEqualTo(2.0)
        assertThat(steps[warning.last]).isEqualTo(50.0)
        // No step below 0.1: notice slider must be hidden, never span the whole scale.
        assertThat(LogSteps.allowedRange(steps, null, 0.1).isEmpty()).isTrue()
        // No step above 1000: danger slider hidden.
        assertThat(LogSteps.allowedRange(steps, 1000.0, null).isEmpty()).isTrue()
        // Neighbours too close together.
        assertThat(LogSteps.allowedRange(steps, 1.0, 2.0).isEmpty()).isTrue()
    }

    @Test fun logStepsNearest() {
        val steps = LogSteps.doseRateMicroSvH
        assertThat(steps[LogSteps.nearestIndex(steps, 1.0)]).isEqualTo(1.0)
        assertThat(steps[LogSteps.nearestIndex(steps, 7.5)]).isEqualTo(10.0)
        assertThat(steps[LogSteps.nearestIndex(steps, 6.0)]).isEqualTo(5.0)
        assertThat(LogSteps.nearestIndex(steps, 0.0)).isEqualTo(0)
        assertThat(steps[LogSteps.nearestIndex(steps, 1e6)]).isEqualTo(1000.0)
        assertThat(steps).isInOrder()
        assertThat(LogSteps.sessionDoseMicroSv).isInOrder()
    }
}

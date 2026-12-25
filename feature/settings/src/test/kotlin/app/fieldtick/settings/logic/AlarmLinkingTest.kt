package app.fieldtick.settings.logic

import app.fieldtick.model.AlarmConfig
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Linked slider updates: moving one threshold pushes its neighbours, every group keeps its order. */
class AlarmLinkingTest {

    // ---- dose-rate ladder (notice < warning < danger) ------------------------------------------

    @Test fun movingNoticeUpPullsWarningAndDangerWithIt() {
        // Defaults 1 / 10 / 100: warning is pulled to the step above 200, danger follows.
        val r = AlarmLinking.withDoseStep(AlarmConfig(), AlarmField.DOSE_NOTICE, 200.0)
        assertThat(r.doseRateNotice).isEqualTo(200.0)
        assertThat(r.doseRateWarning).isEqualTo(300.0)
        assertThat(r.doseRateDanger).isEqualTo(500.0)
        assertThat(AlarmValidation.blockingIssues(r)).isEmpty()
    }

    @Test fun movingNoticeUpOnlyPullsWhatItCrosses() {
        // 20 crosses warning (10) but not danger (100).
        val r = AlarmLinking.withDoseStep(AlarmConfig(), AlarmField.DOSE_NOTICE, 20.0)
        assertThat(r.doseRateNotice).isEqualTo(20.0)
        assertThat(r.doseRateWarning).isEqualTo(30.0)
        assertThat(r.doseRateDanger).isEqualTo(100.0)
    }

    @Test fun movingWarningDownPullsNoticeDown() {
        val r = AlarmLinking.withDoseStep(AlarmConfig(), AlarmField.DOSE_WARNING, 0.5)
        assertThat(r.doseRateNotice).isEqualTo(0.3)
        assertThat(r.doseRateWarning).isEqualTo(0.5)
        assertThat(r.doseRateDanger).isEqualTo(100.0)
        assertThat(AlarmValidation.blockingIssues(r)).isEmpty()
    }

    @Test fun movingWarningUpLeavesDangerAlone() {
        val r = AlarmLinking.withDoseStep(AlarmConfig(), AlarmField.DOSE_WARNING, 50.0)
        assertThat(r.doseRateNotice).isEqualTo(1.0)
        assertThat(r.doseRateWarning).isEqualTo(50.0)
        assertThat(r.doseRateDanger).isEqualTo(100.0)
    }

    @Test fun movingDangerDownPullsTheWholeLadderDown() {
        val r = AlarmLinking.withDoseStep(AlarmConfig(), AlarmField.DOSE_DANGER, 5.0)
        assertThat(r.doseRateNotice).isEqualTo(1.0)
        assertThat(r.doseRateWarning).isEqualTo(3.0)
        assertThat(r.doseRateDanger).isEqualTo(5.0)
        assertThat(AlarmValidation.blockingIssues(r)).isEmpty()
    }

    @Test fun movingDangerUpPullsNothing() {
        val r = AlarmLinking.withDoseStep(AlarmConfig(), AlarmField.DOSE_DANGER, 200.0)
        assertThat(r.doseRateNotice).isEqualTo(1.0)
        assertThat(r.doseRateWarning).isEqualTo(10.0)
        assertThat(r.doseRateDanger).isEqualTo(200.0)
    }

    @Test fun typedOffGridValuesPushOntoTheGrid() {
        // Notice typed as 0.7 (not a step): dragging warning to 0.5 pulls notice to 0.3.
        val r = AlarmLinking.withDoseStep(AlarmConfig(doseRateNotice = 0.7), AlarmField.DOSE_WARNING, 0.5)
        assertThat(r.doseRateNotice).isEqualTo(0.3)
        assertThat(r.doseRateWarning).isEqualTo(0.5)
    }

    @Test fun clampingKeepsTheLadderValid() {
        val r = AlarmLinking.withDoseStep(AlarmConfig(), AlarmField.DOSE_NOTICE, 1e9)
        assertThat(r.doseRateNotice).isEqualTo(1e9)
        // No step above 1e9: warning/danger cannot be pushed; the value stays and validation flags it.
        assertThat(AlarmValidation.blockingIssues(r)).isNotEmpty()
    }

    @Test fun withDoseStepRejectsNonLadderFields() {
        try {
            AlarmLinking.withDoseStep(AlarmConfig(), AlarmField.HOTSPOT_SIGMA, 1.0)
            throw AssertionError("expected IllegalArgumentException")
        } catch (expected: IllegalArgumentException) {
            // ok
        }
    }

    // ---- background-relative pair (interesting < hot) -------------------------------------------

    @Test fun interestingUpPullsHotWithIt() {
        val r = AlarmLinking.withRelativeInteresting(AlarmConfig(), 10.0)
        assertThat(r.relativeInteresting).isEqualTo(10.0)
        assertThat(r.relativeHot).isEqualTo(11.0)
        assertThat(AlarmValidation.blockingIssues(r)).isEmpty()
    }

    @Test fun interestingUpOnlyPullsWhatItCrosses() {
        val r = AlarmLinking.withRelativeInteresting(AlarmConfig(), 9.5)
        assertThat(r.relativeInteresting).isEqualTo(9.5)
        assertThat(r.relativeHot).isEqualTo(10.0)
    }

    @Test fun interestingIsClampedToItsRange() {
        val r = AlarmLinking.withRelativeInteresting(AlarmConfig(), 12.0)
        assertThat(r.relativeInteresting).isEqualTo(AlarmLinking.RELATIVE_INTERESTING_MAX)
        assertThat(r.relativeHot).isEqualTo(11.0)
        val low = AlarmLinking.withRelativeInteresting(AlarmConfig(), 0.5)
        assertThat(low.relativeInteresting).isEqualTo(AlarmLinking.RELATIVE_INTERESTING_MIN)
    }

    @Test fun hotDownPullsInterestingDown() {
        val r = AlarmLinking.withRelativeHot(AlarmConfig(), 3.0)
        assertThat(r.relativeInteresting).isEqualTo(2.5)
        assertThat(r.relativeHot).isEqualTo(3.0)
        assertThat(AlarmValidation.blockingIssues(r)).isEmpty()
    }

    @Test fun hotDownToItsMinimumKeepsInterestingValid() {
        val r = AlarmLinking.withRelativeHot(AlarmConfig(), 2.0)
        assertThat(r.relativeInteresting).isEqualTo(1.5)
        assertThat(r.relativeHot).isEqualTo(2.0)
        assertThat(AlarmValidation.blockingIssues(r)).isEmpty()
    }

    @Test fun hotUpLeavesInterestingAlone() {
        val r = AlarmLinking.withRelativeHot(AlarmConfig(), 20.0)
        assertThat(r.relativeInteresting).isEqualTo(3.0)
        assertThat(r.relativeHot).isEqualTo(20.0)
    }

    // ---- no-data watchdog (warn < alarm) ----------------------------------------------------------

    @Test fun warnUpPullsAlarmWithIt() {
        val r = AlarmLinking.withNoDataWarn(AlarmConfig(), 20_000)
        assertThat(r.noDataWarnMs).isEqualTo(20_000)
        assertThat(r.noDataAlarmMs).isEqualTo(21_000)
        assertThat(AlarmValidation.blockingIssues(r)).isEmpty()
    }

    @Test fun warnUpOnlyPullsWhatItCrosses() {
        val r = AlarmLinking.withNoDataWarn(AlarmConfig(), 10_000)
        assertThat(r.noDataWarnMs).isEqualTo(10_000)
        assertThat(r.noDataAlarmMs).isEqualTo(15_000)
    }

    @Test fun alarmDownPullsWarnDown() {
        val r = AlarmLinking.withNoDataAlarm(AlarmConfig(), 3_000)
        assertThat(r.noDataWarnMs).isEqualTo(2_000)
        assertThat(r.noDataAlarmMs).isEqualTo(3_000)
        assertThat(AlarmValidation.blockingIssues(r)).isEmpty()
    }

    @Test fun alarmUpLeavesWarnAlone() {
        val r = AlarmLinking.withNoDataAlarm(AlarmConfig(), 30_000)
        assertThat(r.noDataWarnMs).isEqualTo(5_000)
        assertThat(r.noDataAlarmMs).isEqualTo(30_000)
    }

    @Test fun warnIsNeverBelowTheMinimum() {
        val r = AlarmLinking.withNoDataWarn(AlarmConfig(), 500)
        assertThat(r.noDataWarnMs).isEqualTo(AlarmValidation.MIN_NO_DATA_MS)
        assertThat(r.noDataAlarmMs).isEqualTo(15_000)
    }

    // ---- battery pairs (critical below warn: severity runs backwards) ------------------------------

    @Test fun detectorBatteryKeepsCriticalBelowWarn() {
        val r = AlarmLinking.withDetectorBattery(AlarmConfig(), warnPct = 10, criticalPct = 10)
        assertThat(r.detectorBatteryWarnPct).isEqualTo(10)
        assertThat(r.detectorBatteryCriticalPct).isEqualTo(5)
        // The phone pair is untouched.
        assertThat(r.phoneBatteryWarnPct).isEqualTo(20)
        assertThat(r.phoneBatteryCriticalPct).isEqualTo(10)
    }

    @Test fun batteryPairsAreClampedToTheirRanges() {
        val r = AlarmLinking.withDetectorBattery(AlarmConfig(), warnPct = 99, criticalPct = 1)
        assertThat(r.detectorBatteryWarnPct).isEqualTo(50)
        assertThat(r.detectorBatteryCriticalPct).isEqualTo(5)
        val low = AlarmLinking.withPhoneBattery(AlarmConfig(), warnPct = 1, criticalPct = 99)
        assertThat(low.phoneBatteryWarnPct).isEqualTo(10)
        assertThat(low.phoneBatteryCriticalPct).isEqualTo(5)
    }

    @Test fun batteryOrderIsPreservedFromEitherSide() {
        // Critical dragged up to the warn level: pushed back down by the gap.
        val r = AlarmLinking.withPhoneBattery(AlarmConfig(phoneBatteryWarnPct = 20, phoneBatteryCriticalPct = 10), 20, 20)
        assertThat(r.phoneBatteryCriticalPct).isEqualTo(15)
        // Warn dragged down to the critical level: critical stays below it.
        val s = AlarmLinking.withPhoneBattery(AlarmConfig(phoneBatteryWarnPct = 20, phoneBatteryCriticalPct = 10), 10, 10)
        assertThat(s.phoneBatteryWarnPct).isEqualTo(10)
        assertThat(s.phoneBatteryCriticalPct).isEqualTo(5)
        assertThat(AlarmValidation.blockingIssues(r)).isEmpty()
        assertThat(AlarmValidation.blockingIssues(s)).isEmpty()
    }

    // ---- cross-group ------------------------------------------------------------------------------

    @Test fun linkedDragsLeaveTheWholeConfigValid() {
        var c = AlarmConfig()
        c = AlarmLinking.withDoseStep(c, AlarmField.DOSE_NOTICE, 300.0)
        c = AlarmLinking.withDoseStep(c, AlarmField.DOSE_DANGER, 0.3)
        c = AlarmLinking.withRelativeInteresting(c, 10.0)
        c = AlarmLinking.withRelativeHot(c, 2.0)
        c = AlarmLinking.withNoDataWarn(c, 30_000)
        c = AlarmLinking.withNoDataAlarm(c, 3_000)
        c = AlarmLinking.withDetectorBattery(c, 10, 5)
        c = AlarmLinking.withPhoneBattery(c, 50, 45)
        assertThat(AlarmValidation.blockingIssues(c)).isEmpty()
    }
}
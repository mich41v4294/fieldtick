package app.fieldtick.carapp

import app.fieldtick.alarms.AlarmEventType
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.Trend
import app.fieldtick.widget.WidgetConnection
import app.fieldtick.widget.WidgetPresentation
import app.fieldtick.widget.WidgetSnapshot
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class CarLogicTest {
    private val now = 1_000_000L

    private fun live(level: AlarmLevel = AlarmLevel.NONE) = WidgetSnapshot(
        updatedAtWallMs = now,
        connection = WidgetConnection.LIVE,
        surveyRunning = true,
        surveyStartedWallMs = now - 5 * 60_000L,
        value = "0.12",
        unit = "µSv/h",
        level = level,
        trend = Trend.RISING,
    )

    // ---- the view -------------------------------------------------------------------------------

    @Test fun noSurveyIsIdleAndKeepsTheStartAbility() {
        val v = CarSurveyView.from(WidgetPresentation.of(WidgetSnapshot.IDLE, now), canStart = true)
        assertThat(v.running).isFalse()
        assertThat(v.link).isEqualTo(CarLink.IDLE)
        assertThat(v.canStart).isTrue()
        assertThat(v.canMark).isFalse()
    }

    @Test fun liveSurveyCarriesValueLevelAndElapsedTime() {
        val v = CarSurveyView.from(WidgetPresentation.of(live(AlarmLevel.WARNING), now), canStart = true)
        assertThat(v.running).isTrue()
        assertThat(v.link).isEqualTo(CarLink.LIVE)
        assertThat(v.value).isEqualTo("0.12")
        assertThat(v.level).isEqualTo(AlarmLevel.WARNING)
        assertThat(v.elapsedMinutes).isEqualTo(5L)
        assertThat(v.canMark).isTrue()
    }

    @Test fun staleSnapshotIsNoDataWithoutAlarmLevelAndCannotMark() {
        val v = CarSurveyView.from(WidgetPresentation.of(live(AlarmLevel.DANGER), now + 2 * 60_000L), canStart = false)
        assertThat(v.link).isEqualTo(CarLink.NO_DATA)
        assertThat(v.level).isEqualTo(AlarmLevel.NONE)
        assertThat(v.canMark).isFalse()
    }

    // ---- refresh gate ---------------------------------------------------------------------------

    private val base = CarSurveyView(running = true, link = CarLink.LIVE, value = "0.12", unit = "µSv/h", canMark = true)

    @Test fun firstViewIsSentAtOnce() {
        assertThat(CarRefreshGate().delayFor(base, 0L)).isEqualTo(0L)
    }

    @Test fun anUnchangedViewNeverRefreshes() {
        val gate = CarRefreshGate().apply { onRendered(base, 0L) }
        assertThat(gate.delayFor(base.copy(), 60_000L)).isNull()
    }

    @Test fun aChangedNumberWaitsForTheValueInterval() {
        val gate = CarRefreshGate().apply { onRendered(base, 0L) }
        val next = base.copy(value = "0.13")
        assertThat(gate.delayFor(next, 500L)).isEqualTo(CarRefreshGate.VALUE_MIN_MS - 500L)
        assertThat(gate.delayFor(next, CarRefreshGate.VALUE_MIN_MS)).isEqualTo(0L)
    }

    @Test fun aChangeOfMeaningGoesOutFasterThanANumber() {
        val gate = CarRefreshGate().apply { onRendered(base, 0L) }
        assertThat(gate.delayFor(base.copy(level = AlarmLevel.DANGER), 200L)).isEqualTo(CarRefreshGate.SEMANTIC_MIN_MS - 200L)
        assertThat(gate.delayFor(base.copy(running = false), 5_000L)).isEqualTo(0L)
    }

    @Test fun aSecondPerSecondNumberStreamIsLimitedToOneTemplatePerInterval() {
        val gate = CarRefreshGate()
        var sent = 0
        var t = 0L
        var n = 0
        while (t < 60_000L) {
            val v = base.copy(value = "0.${100 + n++}")
            if (gate.delayFor(v, t) == 0L) {
                gate.onRendered(v, t)
                sent++
            }
            t += 1_000L
        }
        assertThat(sent).isAtMost(60_000 / CarRefreshGate.VALUE_MIN_MS.toInt() + 1)
    }

    // ---- alert log ------------------------------------------------------------------------------

    @Test fun raisedAndEscalatedAlarmsAreListedClearedBecomesBackToNormal() {
        assertThat(CarAlertLog.toAlert(AlarmEventType.RAISED, AlarmLevel.WARNING, "High dose rate", 5L))
            .isEqualTo(CarAlert(5L, AlarmLevel.WARNING, "High dose rate", cleared = false))
        assertThat(CarAlertLog.toAlert(AlarmEventType.ESCALATED, AlarmLevel.DANGER, "x", 6L)?.level).isEqualTo(AlarmLevel.DANGER)
        assertThat(CarAlertLog.toAlert(AlarmEventType.CLEARED, AlarmLevel.NONE, "", 7L)?.cleared).isTrue()
    }

    @Test fun repeatsAndDeescalationsAreNotListed() {
        assertThat(CarAlertLog.toAlert(AlarmEventType.REALERT, AlarmLevel.WARNING, "x", 1L)).isNull()
        assertThat(CarAlertLog.toAlert(AlarmEventType.DEESCALATED, AlarmLevel.NOTICE, "x", 1L)).isNull()
        assertThat(CarAlertLog.toAlert(AlarmEventType.RAISED, AlarmLevel.NONE, "x", 1L)).isNull()
    }

    @Test fun logKeepsTheNewestFirstAndIsBounded() {
        CarAlertLog.clear()
        var calls = 0
        val sub = CarAlertLog.observe { calls++ }
        repeat(CarAlertLog.CAPACITY + 5) { CarAlertLog.record(CarAlert(it.toLong(), AlarmLevel.WARNING, "a$it", false)) }
        sub.close()
        CarAlertLog.record(CarAlert(999L, AlarmLevel.DANGER, "after", false))
        val all = CarAlertLog.snapshot()
        assertThat(all).hasSize(CarAlertLog.CAPACITY)
        assertThat(all.first().atWallMs).isEqualTo(999L)
        assertThat(calls).isEqualTo(CarAlertLog.CAPACITY + 5)
        CarAlertLog.clear()
    }

    // ---- notification rate limit ----------------------------------------------------------------

    @Test fun noticesNeverReachTheCar() {
        assertThat(CarAlertGate().decide(AlarmLevel.NOTICE, alert = true, nowMs = 0L)).isEqualTo(CarNotifyMode.NONE)
        assertThat(CarAlertGate().decide(AlarmLevel.NONE, alert = true, nowMs = 0L)).isEqualTo(CarNotifyMode.NONE)
    }

    @Test fun aWarningPopsUpOnceThenStaysQuietUntilTheIntervalOrAWorseLevel() {
        val g = CarAlertGate()
        assertThat(g.decide(AlarmLevel.WARNING, true, 0L)).isEqualTo(CarNotifyMode.HEADS_UP)
        assertThat(g.decide(AlarmLevel.WARNING, true, 10_000L)).isEqualTo(CarNotifyMode.QUIET)
        assertThat(g.decide(AlarmLevel.DANGER, true, 12_000L)).isEqualTo(CarNotifyMode.HEADS_UP)
        assertThat(g.decide(AlarmLevel.DANGER, true, 30_000L)).isEqualTo(CarNotifyMode.QUIET)
        assertThat(g.decide(AlarmLevel.DANGER, true, 12_000L + CarAlertGate.MIN_INTERVAL_MS)).isEqualTo(CarNotifyMode.HEADS_UP)
    }

    @Test fun silentUpdatesStayInTheNotificationCentre() {
        assertThat(CarAlertGate().decide(AlarmLevel.DANGER, alert = false, nowMs = 0L)).isEqualTo(CarNotifyMode.QUIET)
    }

    @Test fun popUpsAreCappedPerHour() {
        val g = CarAlertGate(minIntervalMs = 0L, maxPerHour = 3)
        val modes = (0 until 5).map { g.decide(if (it % 2 == 0) AlarmLevel.WARNING else AlarmLevel.DANGER, true, it * 1_000L) }
        assertThat(modes.count { it == CarNotifyMode.HEADS_UP }).isEqualTo(3)
        assertThat(g.decide(AlarmLevel.DANGER, true, 3_600_000L + 10_000L)).isEqualTo(CarNotifyMode.HEADS_UP)
    }
}

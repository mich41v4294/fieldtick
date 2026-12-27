package app.fieldtick.widget

import app.fieldtick.engine.AlarmInfo
import app.fieldtick.engine.LinkInfo
import app.fieldtick.engine.RecordingInfo
import app.fieldtick.engine.SurveyPhase
import app.fieldtick.engine.SurveyState
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.DisplayConfig
import app.fieldtick.model.DoseRateUnit
import app.fieldtick.model.HeroValue
import app.fieldtick.model.LinkState
import app.fieldtick.model.Trend
import app.fieldtick.ui.live.LiveFixtures
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.util.Locale

class WidgetSnapshotTest {
    private val now = LiveFixtures.NOW
    private val cs = Locale.forLanguageTag("cs")

    private fun running(
        link: LinkState = LinkState.CONNECTED,
        stale: Boolean = false,
        level: AlarmLevel = AlarmLevel.NONE,
        cps: Double? = 18.0,
    ) = SurveyState(
        phase = SurveyPhase.RUNNING,
        link = LinkInfo(state = link, readingStale = stale),
        reading = cps?.let { LiveFixtures.reading(it) },
        alarms = AlarmInfo(level = level),
        recording = RecordingInfo(active = true, startedAtWallMs = now - 90_000),
    )

    @Test fun idleSurveyIsNotConnected() {
        val s = WidgetSnapshot.from(SurveyState(), DisplayConfig(), Locale.ROOT, now)
        assertThat(s.connection).isEqualTo(WidgetConnection.IDLE)
        assertThat(s.surveyRunning).isFalse()
        assertThat(s.value).isNull()
    }

    @Test fun liveReadingUsesTheUsersUnitAndLocale() {
        val s = WidgetSnapshot.from(running(), DisplayConfig(doseRateUnit = DoseRateUnit.MICRO_SV_H), cs, now)
        assertThat(s.connection).isEqualTo(WidgetConnection.LIVE)
        assertThat(s.value).isEqualTo("0,12")
        assertThat(s.unit).isEqualTo("\u03BCSv/h")
        assertThat(s.trend).isEqualTo(Trend.RISING)
        assertThat(s.surveyStartedWallMs).isEqualTo(now - 90_000)
    }

    @Test fun cpsHeroShowsCounts() {
        val s = WidgetSnapshot.from(running(), DisplayConfig(hero = HeroValue.CPS), Locale.ROOT, now)
        assertThat(s.unit).isEqualTo("cps")
        assertThat(s.value).isEqualTo("18.0")
    }

    @Test fun connectionStatesMap() {
        fun conn(st: SurveyState) = WidgetSnapshot.from(st, DisplayConfig(), Locale.ROOT, now).connection
        assertThat(conn(running(link = LinkState.CONNECTING, cps = null))).isEqualTo(WidgetConnection.CONNECTING)
        assertThat(conn(running(link = LinkState.RECONNECTING))).isEqualTo(WidgetConnection.CONNECTING)
        assertThat(conn(running(link = LinkState.NO_DATA))).isEqualTo(WidgetConnection.NO_DATA)
        assertThat(conn(running(stale = true))).isEqualTo(WidgetConnection.NO_DATA)
        assertThat(conn(running(level = AlarmLevel.CONNECTION_LOST))).isEqualTo(WidgetConnection.LOST)
    }

    @Test fun staleReadingKeepsItsValueButNoTrend() {
        val s = WidgetSnapshot.from(running(stale = true), DisplayConfig(), Locale.ROOT, now)
        assertThat(s.value).isNotNull()
        assertThat(s.trend).isNull()
    }

    @Test fun codecRoundTripsAndToleratesGarbage() {
        val s = WidgetSnapshot(now, WidgetConnection.LIVE, true, now - 5, "1.2", "µSv/h", AlarmLevel.WARNING, Trend.FALLING, 3)
        assertThat(WidgetSnapshot.decode(s.encode())).isEqualTo(s)
        assertThat(WidgetSnapshot.decode("{not json")).isNull()
        assertThat(WidgetSnapshot.decode(null)).isNull()
    }

    @Test fun startedFallbackUsedWithoutRecording() {
        val st = running().copy(recording = RecordingInfo())
        val s = WidgetSnapshot.from(st, DisplayConfig(), Locale.ROOT, now, startedFallbackWallMs = now - 1000)
        assertThat(s.surveyStartedWallMs).isEqualTo(now - 1000)
    }
}

class WidgetPresentationTest {
    private val now = 1_000_000_000L
    private fun snap(age: Long = 1_000, conn: WidgetConnection = WidgetConnection.LIVE, running: Boolean = true, value: String? = "0.12") =
        WidgetSnapshot(now - age, conn, running, now - 125_000, value, "µSv/h", AlarmLevel.NOTICE, Trend.RISING)

    @Test fun freshLiveSnapshotIsCurrent() {
        val p = WidgetPresentation.of(snap(), now)
        assertThat(p.freshness).isEqualTo(WidgetFreshness.CURRENT)
        assertThat(p.level).isEqualTo(AlarmLevel.NOTICE)
        assertThat(p.trend).isEqualTo(Trend.RISING)
        assertThat(p.elapsedMinutes).isEqualTo(2)
        assertThat(p.canMarkFind).isTrue()
        assertThat(p.lastAtWallMs).isNull()
    }

    @Test fun oldSnapshotOfARunningSurveyIsStaleWithLastValueAndTime() {
        val p = WidgetPresentation.of(snap(age = 60_000), now)
        assertThat(p.freshness).isEqualTo(WidgetFreshness.STALE)
        assertThat(p.connection).isEqualTo(WidgetConnection.NO_DATA)
        assertThat(p.value).isEqualTo("0.12")
        assertThat(p.lastAtWallMs).isEqualTo(now - 60_000)
        assertThat(p.level).isEqualTo(AlarmLevel.NONE)
        assertThat(p.canMarkFind).isFalse()
        assertThat(p.canStop).isTrue()
    }

    @Test fun clockSetBackIsStaleToo() {
        assertThat(WidgetPresentation.of(snap(age = -3_600_000), now).freshness).isEqualTo(WidgetFreshness.STALE)
    }

    @Test fun idleHasNoValueAndNoButtonsToPress() {
        val p = WidgetPresentation.of(snap(running = false), now)
        assertThat(p.freshness).isEqualTo(WidgetFreshness.IDLE)
        assertThat(p.value).isNull()
        assertThat(p.canMarkFind).isFalse()
        assertThat(p.canStop).isFalse()
    }

    @Test fun lostConnectionShowsLastValueTime() {
        val p = WidgetPresentation.of(snap(age = 2_000, conn = WidgetConnection.LOST), now)
        assertThat(p.lastAtWallMs).isEqualTo(now - 2_000)
        assertThat(p.trend).isNull()
    }
}

class WidgetPushPolicyTest {
    private fun s(value: String = "0.1", conn: WidgetConnection = WidgetConnection.LIVE, level: AlarmLevel = AlarmLevel.NONE, t: Long = 0) =
        WidgetSnapshot(t, conn, true, 0, value, "µSv/h", level, Trend.STEADY)

    @Test fun firstSnapshotGoesOut() {
        assertThat(WidgetPushPolicy().shouldPush(s(), 0)).isTrue()
    }

    @Test fun changedNumberWaitsForTheValueInterval() {
        val p = WidgetPushPolicy()
        p.shouldPush(s("0.1"), 0)
        assertThat(p.shouldPush(s("0.2"), 3_000)).isFalse()
        assertThat(p.shouldPush(s("0.3"), 7_999)).isFalse()
        assertThat(p.shouldPush(s("0.3"), 8_000)).isTrue()
    }

    @Test fun levelChangeGoesOutAtOnceButNotFasterThanOncePerSecond() {
        val p = WidgetPushPolicy()
        p.shouldPush(s(), 0)
        assertThat(p.shouldPush(s(level = AlarmLevel.DANGER), 500)).isFalse()
        assertThat(p.shouldPush(s(level = AlarmLevel.DANGER), 1_000)).isTrue()
    }

    @Test fun connectionChangeIsSemantic() {
        val p = WidgetPushPolicy()
        p.shouldPush(s(), 0)
        assertThat(p.shouldPush(s(conn = WidgetConnection.LOST), 1_500)).isTrue()
    }

    @Test fun unchangedSnapshotIsRefreshedSoItNeverTurnsStale() {
        val p = WidgetPushPolicy()
        p.shouldPush(s(), 0)
        assertThat(p.shouldPush(s(), 10_000)).isFalse()
        assertThat(p.shouldPush(s(), WidgetPushPolicy.REFRESH_MS)).isTrue()
        assertThat(WidgetPushPolicy.REFRESH_MS).isLessThan(WidgetPresentation.STALE_AFTER_MS)
    }

    @Test fun steadyStateWritesAtMostEveryEightSeconds() {
        val p = WidgetPushPolicy()
        var writes = 0
        for (sec in 0..60) if (p.shouldPush(s(value = "0.${sec % 7}"), sec * 1_000L)) writes++
        assertThat(writes).isAtMost(9)
    }

    @Test fun resetAllowsAnImmediatePush() {
        val p = WidgetPushPolicy()
        p.shouldPush(s(), 0)
        p.reset()
        assertThat(p.shouldPush(s(), 100)).isTrue()
    }
}

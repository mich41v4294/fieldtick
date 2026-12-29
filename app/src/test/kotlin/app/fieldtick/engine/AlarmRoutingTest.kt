package app.fieldtick.engine

import app.fieldtick.detector.AlertSource
import app.fieldtick.detector.DetectorEvent
import app.fieldtick.detector.DeviceAlarmSettings
import app.fieldtick.detector.NoticeKind
import app.fieldtick.detector.DeviceAlarmKind as DetectorAlarmKind
import app.fieldtick.alarms.AlarmEvent
import app.fieldtick.alarms.AlarmEventType
import app.fieldtick.alarms.AlarmKind
import app.fieldtick.alarms.DeviceAlarmKind
import app.fieldtick.audio.AlertKind
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.AlarmConfig
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AlarmRoutingTest {
    private fun ev(type: AlarmEventType, kind: AlarmKind, level: AlarmLevel, value: Double? = null, announce: Boolean = true) =
        AlarmEvent(type, kind, level, AlarmLevel.NONE, value, null, 0, announce)

    private val ctx = AlarmRouting.Context(AlarmLevel.NONE, 0.2, 1.1, 55)

    @Test
    fun connectionClearIsRestoredNotBackToNormal() {
        val a = AlarmRouting.audioAlert(ev(AlarmEventType.CLEARED, AlarmKind.CONNECTION, AlarmLevel.NONE), ctx.copy(overallAfter = AlarmLevel.NOTICE))
        assertThat(a?.kind).isEqualTo(AlertKind.CONNECTION_RESTORED)
    }

    @Test
    fun connectionAlertsOffSilencesNoDataAndLostButNotOtherAlarms() {
        val off = ctx.copy(connectionAlerts = false)
        assertThat(AlarmRouting.audioAlert(ev(AlarmEventType.RAISED, AlarmKind.CONNECTION, AlarmLevel.WARNING), off)).isNull()
        assertThat(AlarmRouting.audioAlert(ev(AlarmEventType.ESCALATED, AlarmKind.CONNECTION, AlarmLevel.CONNECTION_LOST), off)).isNull()
        assertThat(AlarmRouting.audioAlert(ev(AlarmEventType.REALERT, AlarmKind.CONNECTION, AlarmLevel.CONNECTION_LOST), off)).isNull()
        assertThat(AlarmRouting.audioAlert(ev(AlarmEventType.RAISED, AlarmKind.DOSE_RATE, AlarmLevel.DANGER, 150.0), off)?.kind)
            .isEqualTo(AlertKind.DOSE_RATE)
        assertThat(AlarmRouting.audioAlert(ev(AlarmEventType.ESCALATED, AlarmKind.CONNECTION, AlarmLevel.CONNECTION_LOST), ctx)?.kind)
            .isEqualTo(AlertKind.CONNECTION_LOST)
    }

    @Test
    fun reconnectAnnouncementHasItsOwnSwitch() {
        val clear = ev(AlarmEventType.CLEARED, AlarmKind.CONNECTION, AlarmLevel.NONE)
        assertThat(AlarmRouting.audioAlert(clear, ctx.copy(announceReconnect = false))).isNull()
        assertThat(AlarmRouting.audioAlert(clear, ctx.copy(connectionAlerts = false))?.kind).isEqualTo(AlertKind.CONNECTION_RESTORED)
        assertThat(AlarmRouting.audioAlerts(listOf(clear), ctx.copy(announceReconnect = false))).isEmpty()
    }

    @Test
    fun alertViewDropsTheConnectionAlarmOnlyWhenAlertsAreOff() {
        fun active(kind: AlarmKind, level: AlarmLevel) = app.fieldtick.alarms.ActiveAlarm(kind, level, null, null, 0, 0, false)
        val lost = app.fieldtick.alarms.AlarmState(AlarmLevel.CONNECTION_LOST, listOf(active(AlarmKind.CONNECTION, AlarmLevel.CONNECTION_LOST)))
        assertThat(AlarmRouting.alertView(lost, connectionAlerts = true)).isEqualTo(lost)
        val v = AlarmRouting.alertView(lost, connectionAlerts = false)
        assertThat(v.level).isEqualTo(AlarmLevel.NONE)
        assertThat(v.active).isEmpty()
        val mixed = app.fieldtick.alarms.AlarmState(
            AlarmLevel.CONNECTION_LOST,
            listOf(active(AlarmKind.CONNECTION, AlarmLevel.CONNECTION_LOST), active(AlarmKind.DOSE_RATE, AlarmLevel.WARNING)),
        )
        assertThat(AlarmRouting.alertView(mixed, false).level).isEqualTo(AlarmLevel.WARNING)
        assertThat(lost.level).isEqualTo(AlarmLevel.CONNECTION_LOST) // the real state is untouched
    }

    @Test
    fun otherClearIsBackToNormalOnlyWhenEverythingCleared() {
        val e = ev(AlarmEventType.CLEARED, AlarmKind.HOTSPOT, AlarmLevel.NONE)
        assertThat(AlarmRouting.audioAlert(e, ctx)?.kind).isEqualTo(AlertKind.BACK_TO_NORMAL)
        assertThat(AlarmRouting.audioAlert(e, ctx.copy(overallAfter = AlarmLevel.WARNING))).isNull()
    }

    @Test
    fun quietEventsAreNotSpoken() {
        assertThat(AlarmRouting.audioAlert(ev(AlarmEventType.RAISED, AlarmKind.DOSE_RATE, AlarmLevel.NOTICE, 1.2, announce = false), ctx)).isNull()
    }

    @Test
    fun kindsMapToAlerts() {
        val m = mapOf(
            AlarmKind.CONNECTION to AlertKind.NO_DATA,
            AlarmKind.DOSE_RATE to AlertKind.DOSE_RATE,
            AlarmKind.RELATIVE to AlertKind.RELATIVE,
            AlarmKind.HOTSPOT to AlertKind.HOTSPOT,
            AlarmKind.SESSION_DOSE to AlertKind.SESSION_DOSE,
            AlarmKind.DETECTOR_BATTERY to AlertKind.DETECTOR_BATTERY,
            AlarmKind.PHONE_BATTERY to AlertKind.PHONE_BATTERY,
            AlarmKind.DEVICE_BATTERY to AlertKind.DETECTOR_BATTERY,
            AlarmKind.DEVICE_TEMPERATURE to AlertKind.DETECTOR_TEMPERATURE,
            AlarmKind.DEVICE_DOSE_RATE to AlertKind.DEVICE_ALARM,
            AlarmKind.DEVICE_DOSE to AlertKind.DEVICE_ALARM,
            AlarmKind.DEVICE_COUNT_RATE to AlertKind.DEVICE_ALARM,
        )
        assertThat(m.keys).containsExactlyElementsIn(AlarmKind.entries)
        for ((k, a) in m) {
            assertThat(AlarmRouting.audioAlert(ev(AlarmEventType.RAISED, k, AlarmLevel.WARNING, 3.0), ctx)?.kind).isEqualTo(a)
        }
        val lost = AlarmRouting.audioAlert(ev(AlarmEventType.ESCALATED, AlarmKind.CONNECTION, AlarmLevel.CONNECTION_LOST), ctx)
        assertThat(lost?.kind).isEqualTo(AlertKind.CONNECTION_LOST)
        val hot = AlarmRouting.audioAlert(ev(AlarmEventType.RAISED, AlarmKind.HOTSPOT, AlarmLevel.NOTICE, 6.0), ctx)!!
        assertThat(hot.sigma).isEqualTo(6.0)
        assertThat(hot.backgroundRatio).isEqualTo(1.1)
    }

    @Test
    fun deviceEventsAreMappedWithUnits() {
        val e = DetectorEvent.DeviceAlarm(1, 0, DetectorAlarmKind.DOSE_RATE, 1, value = 1.5, vendorCode = 9)
        val d = AlarmRouting.deviceAlarm(e)!!
        assertThat(d.kind).isEqualTo(DeviceAlarmKind.DOSE_RATE_ALARM1)
        assertThat(d.value!!).isWithin(1e-9).of(1.5)
        assertThat(AlarmRouting.deviceAlarm(e.copy(level = DetectorEvent.DeviceAlarm.OUT_OF_SCALE))!!.kind).isEqualTo(DeviceAlarmKind.DOSE_RATE_OFFSCALE)
        assertThat(AlarmRouting.deviceAlarm(e.copy(kind = DetectorAlarmKind.COUNT_RATE, level = 2))!!.kind).isEqualTo(DeviceAlarmKind.COUNT_RATE_ALARM2)
        assertThat(AlarmRouting.deviceAlarm(e.copy(kind = DetectorAlarmKind.BATTERY, level = 0))!!.kind).isEqualTo(DeviceAlarmKind.BATTERY_EMPTY_ALARM)
        // Dose alarms carry no rate value.
        assertThat(AlarmRouting.deviceAlarm(e.copy(kind = DetectorAlarmKind.DOSE))!!.value).isNull()
        // A low-battery shutdown notice is an alarm (DEVICE_BATTERY), as before the driver layer.
        assertThat(AlarmRouting.deviceAlarm(DetectorEvent.DeviceNotice(1, 0, NoticeKind.LOW_BATTERY_SHUTDOWN, 2))!!.kind)
            .isEqualTo(DeviceAlarmKind.LOW_BATTERY_SHUTDOWN)
        // Charging is not an alarm.
        assertThat(AlarmRouting.deviceAlarm(DetectorEvent.DeviceNotice(2, 0, NoticeKind.CHARGE_START, 7))).isNull()
    }

    @Test
    fun deviceDoseRateLevelsAreMirroredOnlyWhenAppDataIsDegraded() {
        // Fresh app data: the app's own ladder covers DR_LEV1/2 (no double alarm).
        assertThat(AlarmRouting.shouldMirror(DeviceAlarmKind.DOSE_RATE_ALARM1, appDataDegraded = false)).isFalse()
        assertThat(AlarmRouting.shouldMirror(DeviceAlarmKind.DOSE_RATE_ALARM2, appDataDegraded = false)).isFalse()
        // Stale data / link degraded: the detector's event is the only dose-rate signal left.
        assertThat(AlarmRouting.shouldMirror(DeviceAlarmKind.DOSE_RATE_ALARM1, appDataDegraded = true)).isTrue()
        assertThat(AlarmRouting.shouldMirror(DeviceAlarmKind.DOSE_RATE_ALARM2, appDataDegraded = true)).isTrue()
        // No app-side equivalent: always.
        for (degraded in listOf(false, true)) {
            assertThat(AlarmRouting.shouldMirror(DeviceAlarmKind.DOSE_RATE_OFFSCALE, degraded)).isTrue()
            assertThat(AlarmRouting.shouldMirror(DeviceAlarmKind.BATTERY_EMPTY_ALARM, degraded)).isTrue()
            assertThat(AlarmRouting.shouldMirror(DeviceAlarmKind.COUNT_RATE_ALARM1, degraded)).isTrue()
        }
    }

    @Test
    fun deviceAlarmLevelsFollowTheRegisterValues() {
        val cfg = AlarmConfig() // 1 / 10 / 100 µSv/h
        // What the app writes: DR_LEV1 = 100 µR/h (1 µSv/h), DR_LEV2 = 1000 µR/h (10 µSv/h).
        assertThat(SurveyEngine.deviceAlarmLevelsFor(levels(1.0, 10.0), cfg))
            .containsExactly(DeviceAlarmKind.DOSE_RATE_ALARM1, AlarmLevel.NOTICE, DeviceAlarmKind.DOSE_RATE_ALARM2, AlarmLevel.WARNING)
        // Registers set by the user to 10 / 100 µSv/h in the official app.
        assertThat(SurveyEngine.deviceAlarmLevelsFor(levels(10.0, 100.0), cfg))
            .containsExactly(DeviceAlarmKind.DOSE_RATE_ALARM1, AlarmLevel.WARNING, DeviceAlarmKind.DOSE_RATE_ALARM2, AlarmLevel.DANGER)
        // Unknown registers: the alarm engine's default mapping.
        assertThat(SurveyEngine.deviceAlarmLevelsFor(null, cfg)).isNull()
        assertThat(SurveyEngine.deviceAlarmLevelsFor(DeviceAlarmState(), cfg)).isNull()
    }

    private fun levels(l1: Double, l2: Double) = DeviceAlarmState(DeviceAlarmSettings(doseRateLevelsMicroSvH = listOf(l1, l2)))

    @Test
    fun backupAlarmSettingsAreClicksOffAlarmsOnAtTheAppThresholds() {
        val rc = app.fieldtick.detector.radiacode.RadiacodeConnection.CAPABILITIES
        val t = SurveyEngine.backupAlarmSettings(AlarmConfig(doseRateNotice = 1.0, doseRateWarning = 10.0, doseRateDanger = 100.0), rc)!!
        assertThat(t.doseRateLevelsMicroSvH).containsExactly(1.0, 10.0).inOrder()
        assertThat(t.soundSources).doesNotContain(AlertSource.CLICKS)
        assertThat(t.soundSources).doesNotContain(AlertSource.BUTTONS)
        assertThat(t.soundSources).contains(AlertSource.DOSE_RATE_ALARM_1)
        assertThat(t.vibrationSources).doesNotContain(AlertSource.CLICKS)
        assertThat(t.soundOn).isTrue()
        assertThat(t.vibrationOn).isTrue()
        // A detector with one level gets the NOTICE threshold only.
        val one = rc.copy(deviceAlarms = rc.deviceAlarms!!.copy(levels = 1))
        assertThat(SurveyEngine.backupAlarmSettings(AlarmConfig(), one)!!.doseRateLevelsMicroSvH).hasSize(1)
        // A detector without alarm levels gets nothing written.
        assertThat(SurveyEngine.backupAlarmSettings(AlarmConfig(), app.fieldtick.detector.Capabilities(setOf(app.fieldtick.detector.Capability.LIVE_COUNT_RATE), 1000))).isNull()
    }

    @Test
    fun payloadIsJson() {
        val p = AlarmRouting.eventPayload(ev(AlarmEventType.RAISED, AlarmKind.DOSE_RATE, AlarmLevel.NOTICE, Double.NaN))
        assertThat(p).isEqualTo("{\"kind\":\"DOSE_RATE\",\"type\":\"RAISED\",\"from\":\"NONE\"}")
        org.json.JSONObject(p) // parses
    }

    // ---- One update → audio batch -------------------------------------------------------------------------

    @Test
    fun twoClearsInOneUpdateSayBackToNormalOnce() {
        val events = listOf(
            ev(AlarmEventType.CLEARED, AlarmKind.DOSE_RATE, AlarmLevel.NONE),
            ev(AlarmEventType.CLEARED, AlarmKind.RELATIVE, AlarmLevel.NONE),
        )
        val out = AlarmRouting.audioAlerts(events, ctx)
        assertThat(out.map { it.kind }).containsExactly(AlertKind.BACK_TO_NORMAL)
    }

    @Test
    fun raisesInOneUpdateAreSpokenMostSevereFirst() {
        val events = listOf(
            ev(AlarmEventType.RAISED, AlarmKind.HOTSPOT, AlarmLevel.NOTICE, 5.0),
            ev(AlarmEventType.RAISED, AlarmKind.DOSE_RATE, AlarmLevel.DANGER, 120.0),
            ev(AlarmEventType.RAISED, AlarmKind.RELATIVE, AlarmLevel.WARNING, 11.0),
        )
        val out = AlarmRouting.audioAlerts(events, ctx.copy(overallAfter = AlarmLevel.DANGER))
        assertThat(out.map { it.level }).containsExactly(AlarmLevel.DANGER, AlarmLevel.WARNING, AlarmLevel.NOTICE).inOrder()
    }

    @Test
    fun restoredLinkAndARaiseKeepBoth() {
        val events = listOf(
            ev(AlarmEventType.CLEARED, AlarmKind.CONNECTION, AlarmLevel.NONE),
            ev(AlarmEventType.RAISED, AlarmKind.DOSE_RATE, AlarmLevel.NOTICE, 1.5),
        )
        val out = AlarmRouting.audioAlerts(events, ctx.copy(overallAfter = AlarmLevel.NOTICE))
        assertThat(out.map { it.kind }).containsExactly(AlertKind.DOSE_RATE, AlertKind.CONNECTION_RESTORED).inOrder()
    }

    @Test
    fun quietEventsStayQuietInBatches() {
        val out = AlarmRouting.audioAlerts(listOf(ev(AlarmEventType.RAISED, AlarmKind.DOSE_RATE, AlarmLevel.NOTICE, announce = false)), ctx)
        assertThat(out).isEmpty()
    }
}

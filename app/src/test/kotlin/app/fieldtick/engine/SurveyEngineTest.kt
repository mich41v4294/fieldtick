package app.fieldtick.engine

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.alarms.AlarmKind
import app.fieldtick.audio.AlertKind
import app.fieldtick.audio.media.HeadsetGesture
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.AppSettings
import app.fieldtick.model.GeoFix
import app.fieldtick.model.LinkState
import app.fieldtick.model.MapConfig
import app.fieldtick.protocol.CtrlBits
import app.fieldtick.protocol.Vsfr
import app.fieldtick.protocol.sim.SimulatedRadiacode
import app.fieldtick.session.DeviceSession
import app.fieldtick.session.Target
import app.fieldtick.signal.BackgroundSource
import app.fieldtick.wearbridge.WatchAction
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.random.Random

/**
 * End-to-end engine tests: the real [DeviceSession] + `RadiacodeClient` talking the byte protocol to the
 * [SimulatedRadiacode], in virtual time, with fakes for audio, watch, notifications, storage and GPS.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SurveyEngineTest {

    /** True count rate the simulator produces; tests change it while running. */
    private class Field(var cps: Double = 20.0) : (Double) -> Double {
        override fun invoke(t: Double) = cps
    }

    private inner class Harness(val ts: TestScope, settings: AppSettings = AppSettings()) {
        val clock = object : SurveyClock {
            override fun elapsedMs() = 5_000_000L + ts.testScheduler.currentTime
            override fun wallMs() = 1_766_000_000_000L + ts.testScheduler.currentTime
        }
        val field = Field()
        val sim = SimulatedRadiacode(field, clockMs = { clock.wallMs() }, random = Random(7))
        val transport = PausableTransport(sim)
        val session = DeviceSession(
            ApplicationProvider.getApplicationContext(), ts.backgroundScope, clock,
            simulatorTransport = { transport }, captureDir = null,
        )
        val store = FakeStore(settings)
        val audio = FakeAudio()
        val watch = FakeWatch()
        val notifier = FakeNotifier()
        val location = FakeLocation()
        val dispatcher = StandardTestDispatcher(ts.testScheduler)
        val engine = SurveyEngine(
            session, store, audio, watch, notifier, location, FakeBattery(), clock, ts.backgroundScope,
            dispatcher = dispatcher, computeDispatcher = dispatcher,
        )
        val state get() = engine.state.value

        fun start(userVisible: Boolean = true) {
            engine.startSurvey(Target.Simulator, userVisible)
            ts.runCurrent()
        }

        fun advance(ms: Long) {
            ts.advanceTimeBy(ms)
            ts.runCurrent()
        }

        /** Starts, connects and captures a 60 s background at the current field. */
        fun startWithBackground() {
            start()
            advance(5_000)
            engine.captureBackground()
            advance(65_000)
            assertThat(state.background.source).isEqualTo(BackgroundSource.CAPTURED)
        }
    }

    @Test
    fun backgroundCaptureGivesRatioAndSigma() = runTest {
        val h = Harness(this)
        h.start()
        h.advance(5_000)
        assertThat(h.state.link.state).isEqualTo(LinkState.CONNECTED)
        assertThat(h.state.device?.serial).isEqualTo("RC-110-000001")
        assertThat(h.state.device?.cpsPerMicroSvH).isEqualTo(77.0)
        assertThat(h.state.reading).isNotNull()

        h.engine.captureBackground()
        h.advance(1_000)
        assertThat(h.state.background.captureProgress).isNotNull()
        h.advance(64_000)

        val bg = h.state.background
        assertThat(bg.source).isEqualTo(BackgroundSource.CAPTURED)
        assertThat(bg.cps!!).isWithin(4.0).of(20.0)
        assertThat(bg.captureProgress).isNull()
        assertThat(h.store.backgrounds["RC-110-000001"]?.cps!!).isWithin(4.0).of(20.0)
        val r = h.state.reading!!
        assertThat(r.ratio!!).isWithin(0.35).of(1.0)
        assertThat(r.sigma).isNotNull()
        assertThat(r.sigma!!).isLessThan(4.0)
        // The recording (default on) got the background too.
        assertThat(h.store.recorders.single().background?.first!!).isWithin(4.0).of(20.0)
        assertThat(h.state.alarms.level).isEqualTo(AlarmLevel.NONE)
        // Audio was started (visible start) and fed readings.
        assertThat(h.audio.started).isEqualTo(1)
        assertThat(h.audio.readings).isNotEmpty()
        assertThat(h.audio.readings.last().backgroundRatio!!).isWithin(0.35).of(1.0)
    }

    @Test
    fun backgroundIsRestoredPerSerialAfterRestart() = runTest {
        val h = Harness(this)
        h.store.backgrounds["RC-110-000001"] = app.fieldtick.data.settings.DeviceBackground(18.0, 0.23, 123L)
        h.start()
        h.advance(3_000)
        assertThat(h.state.background.source).isEqualTo(BackgroundSource.CAPTURED)
        assertThat(h.state.background.cps).isEqualTo(18.0)
        assertThat(h.state.background.capturedAtWallMs).isEqualTo(123L)
        h.engine.clearBackground()
        h.advance(1_000)
        assertThat(h.store.backgrounds).isEmpty()
        assertThat(h.state.background.source).isNotEqualTo(BackgroundSource.CAPTURED)
    }

    @Test
    fun hotspotRaisesNoticeAndReachesEarsWatchAndNotification() = runTest {
        val h = Harness(this)
        h.startWithBackground()
        h.audio.alerts.clear()
        // ~×2.5 background, well below 1 µSv/h and the ×3 rule: only the significance rule can fire.
        h.field.cps = 50.0
        var sawNotice = false
        repeat(12) {
            h.advance(1_000)
            if (h.state.alarms.active.any { it.kind == AlarmKind.HOTSPOT }) sawNotice = true
        }
        assertThat(sawNotice).isTrue()
        assertThat(h.audio.alerts.map { it.kind }).contains(AlertKind.HOTSPOT)
        assertThat(h.audio.alerts.first { it.kind == AlertKind.HOTSPOT }.level).isEqualTo(AlarmLevel.NOTICE)
        assertThat(h.watch.alarms.map { it.level }).contains(AlarmLevel.NOTICE)
        assertThat(h.notifier.shown.map { it.level }).contains(AlarmLevel.NOTICE)
        // The watch is reachable: the phone notification is local-only and silent for a NOTICE.
        val shown = h.notifier.shown.first { it.level == AlarmLevel.NOTICE }
        assertThat(shown.localOnly).isTrue()
        assertThat(shown.alert).isFalse()
        val frame = h.watch.frames.last()
        assertThat(frame.sigma.isNaN()).isFalse()
        assertThat(frame.backgroundRatio).isGreaterThan(1.5f)
        assertThat(h.state.alarms.active.none { it.kind == AlarmKind.DOSE_RATE || it.kind == AlarmKind.RELATIVE }).isTrue()
        // History buffer carries the episode.
        assertThat(h.state.history.maxOf { it.maxCps }).isGreaterThan(35.0)

        // Back to background: the hotspot clears and "back to normal" is announced once all is clear.
        h.field.cps = 20.0
        h.advance(60_000)
        assertThat(h.state.alarms.level).isEqualTo(AlarmLevel.NONE)
        assertThat(h.notifier.current).isNull()
        assertThat(h.watch.alarms.last().level).isEqualTo(AlarmLevel.NONE)
    }

    @Test
    fun connectionLossRaisesThenClearsOnReconnect() = runTest {
        val h = Harness(this)
        h.start()
        h.advance(5_000)
        assertThat(h.state.link.state).isEqualTo(LinkState.CONNECTED)
        h.audio.alerts.clear()

        h.transport.unplugged = true
        h.advance(7_000)
        assertThat(h.state.alarms.of(AlarmKind.CONNECTION)?.level).isEqualTo(AlarmLevel.WARNING)
        assertThat(h.audio.alerts.map { it.kind }).contains(AlertKind.NO_DATA)

        h.advance(10_000)
        assertThat(h.state.alarms.level).isEqualTo(AlarmLevel.CONNECTION_LOST)
        assertThat(h.audio.alerts.map { it.kind }).contains(AlertKind.CONNECTION_LOST)
        assertThat(h.notifier.current?.level).isEqualTo(AlarmLevel.CONNECTION_LOST)
        assertThat(h.notifier.current?.alert).isTrue()
        assertThat(h.watch.alarms.last().level).isEqualTo(AlarmLevel.CONNECTION_LOST)
        assertThat(h.watch.frames.last().alarm).isEqualTo(AlarmLevel.CONNECTION_LOST)

        // Still lost while reconnect attempts fail.
        h.advance(20_000)
        assertThat(h.state.alarms.level).isEqualTo(AlarmLevel.CONNECTION_LOST)
        assertThat(h.state.link.state).isAnyOf(LinkState.RECONNECTING, LinkState.CONNECTING, LinkState.NO_DATA)

        h.transport.unplugged = false
        h.advance(45_000)
        assertThat(h.state.link.state).isEqualTo(LinkState.CONNECTED)
        assertThat(h.state.link.reconnects).isAtLeast(1)
        assertThat(h.state.alarms.level).isEqualTo(AlarmLevel.NONE)
        assertThat(h.audio.alerts.map { it.kind }).contains(AlertKind.CONNECTION_RESTORED)
        assertThat(h.notifier.current).isNull()
        assertThat(h.watch.alarms.last().level).isEqualTo(AlarmLevel.NONE)
        // Recorded in the session.
        val events = h.store.recorders.single().events.map { it.first }
        assertThat(events).contains("alarm")
        assertThat(events).contains("disconnected")
        if (System.getenv("FT_DEBUG") != null) println(h.state.log.joinToString("\n"))
    }

    @Test
    fun noDataBeforeFirstSampleStillAlarms() = runTest {
        val h = Harness(this)
        h.transport.unplugged = true
        h.start()
        h.advance(14_000)
        assertThat(h.state.alarms.level).isEqualTo(AlarmLevel.NONE) // 10 s connect grace + 5 s warn
        h.advance(3_000)
        assertThat(h.state.alarms.of(AlarmKind.CONNECTION)?.level).isEqualTo(AlarmLevel.WARNING)
        h.advance(12_000)
        assertThat(h.state.alarms.level).isEqualTo(AlarmLevel.CONNECTION_LOST)
    }

    @Test
    fun watchActionsAreDispatched() = runTest {
        val h = Harness(this)
        h.start()
        h.advance(5_000)
        val act = { a: WatchAction -> h.watch.onAction!!.invoke(a); h.advance(500) }

        act(WatchAction.ANNOUNCE)
        assertThat(h.audio.announces).isEqualTo(1)

        act(WatchAction.MUTE_TOGGLE)
        assertThat(h.audio.isMuted).isTrue()
        assertThat(h.state.audio.muted).isTrue()
        act(WatchAction.MUTE_TOGGLE)
        assertThat(h.audio.isMuted).isFalse()

        act(WatchAction.MARK_FIND)
        assertThat(h.store.finds).hasSize(1)
        assertThat(h.state.finds.count).isEqualTo(1)

        act(WatchAction.SET_BACKGROUND)
        assertThat(h.state.background.captureProgress).isNotNull()

        act(WatchAction.LOCATOR_BEEP)
        assertThat(h.sim.locatorBeeps).isEqualTo(1)

        assertThat(h.state.recording.active).isTrue()
        act(WatchAction.TOGGLE_RECORDING)
        assertThat(h.state.recording.active).isFalse()
        assertThat(h.store.recorders.single().finished).isTrue()
        act(WatchAction.TOGGLE_RECORDING)
        assertThat(h.state.recording.active).isTrue()
        assertThat(h.store.recorders).hasSize(2)

        act(WatchAction.START_ROCK_MEASUREMENT)
        assertThat(h.state.rock.running).isTrue()

        // Acknowledge: raise a connection warning first.
        h.transport.unplugged = true
        h.advance(7_000)
        assertThat(h.state.alarms.active).isNotEmpty()
        act(WatchAction.ACK_ALARM)
        assertThat(h.state.alarms.active.all { it.acknowledged }).isTrue()

        // Earbuds: double = find, triple = acknowledge.
        h.audio.onHeadsetGesture!!.invoke(HeadsetGesture.DOUBLE)
        h.advance(500)
        assertThat(h.store.finds).hasSize(2)
    }

    @Test
    fun rockMeasurementSettlesAndSavesWithFindAndSpectrum() = runTest {
        val h = Harness(this)
        h.startWithBackground()
        h.engine.startRockMeasurement()
        h.advance(500)
        assertThat(h.state.rock.running).isTrue()
        h.field.cps = 300.0
        var maxProgress = 0f
        repeat(130) {
            h.advance(1_000)
            if (h.state.rock.running) maxProgress = maxOf(maxProgress, h.state.rock.progress)
        }
        assertThat(h.state.rock.running).isFalse()
        assertThat(maxProgress).isGreaterThan(0f) // warm-up progress was shown
        val rock = h.store.rocks.single()
        assertThat(rock.grossCps).isGreaterThan(150.0)
        assertThat(rock.ratio).isGreaterThan(5.0)
        assertThat(rock.contactMicroSvH).isGreaterThan(1.5)
        assertThat(rock.findId).isNotNull()
        assertThat(rock.deviceSerial).isEqualTo("RC-110-000001")
        assertThat(rock.sessionId).isEqualTo(h.store.recorders.single().sessionId)
        assertThat(h.store.finds.single().note).isEqualTo("Rock measurement")
        assertThat(h.audio.rockSettled).isEqualTo(1)
        val sp = h.store.spectra.single()
        assertThat(sp.findId).isEqualTo(rock.findId)
        assertThat(sp.totalCounts).isGreaterThan(0)
        assertThat(h.state.rock.savedRockId).isEqualTo(1L)
        assertThat(h.state.rock.savedSpectrumId).isEqualTo(1L)
        if (System.getenv("FT_DEBUG") != null) println(h.state.log.joinToString("\n"))
    }

    @Test
    fun rockLinksToRecentNearbyFind() = runTest {
        val h = Harness(this)
        h.startWithBackground()
        val fixAt = { GeoFix(h.clock.wallMs(), h.clock.elapsedMs(), 50.0870, 14.4210, 5f) }
        h.location.lastFix.value = fixAt()
        val findId = h.engine.markFind("pegmatite")
        assertThat(findId).isEqualTo(1L)
        h.engine.startRockMeasurement()
        h.field.cps = 200.0
        h.advance(20_000)
        h.location.lastFix.value = fixAt()
        h.engine.finishRockMeasurement()
        h.advance(5_000)
        val rock = h.store.rocks.single()
        assertThat(rock.findId).isEqualTo(findId)
        assertThat(h.store.finds).hasSize(1)
    }

    @Test
    fun findWithAndWithoutGps() = runTest {
        val h = Harness(this)
        h.startWithBackground()
        h.field.cps = 60.0
        h.advance(5_000)
        val noFix = h.engine.markFind()
        val f1 = h.store.finds.single { it.id == noFix }
        assertThat(f1.lat).isNull()
        assertThat(f1.peakCps).isGreaterThan(30.0)
        assertThat(f1.ratio!!).isGreaterThan(1.5)
        assertThat(f1.sessionId).isEqualTo(h.store.recorders.single().sessionId)

        h.location.lastFix.value = GeoFix(h.clock.wallMs(), h.clock.elapsedMs(), 49.1951, 16.6068, 4f)
        val withFix = h.engine.markFind("dump")
        val f2 = h.store.finds.single { it.id == withFix }
        assertThat(f2.lat).isEqualTo(49.1951)
        assertThat(f2.lon).isEqualTo(16.6068)
        assertThat(f2.note).isEqualTo("dump")
        assertThat(h.audio.finds).containsExactly(1, 2).inOrder()
        assertThat(h.state.finds.count).isEqualTo(2)

        // A stale fix (older than 30 s) is not used.
        h.advance(40_000)
        val stale = h.engine.markFind()
        assertThat(h.store.finds.single { it.id == stale }.lat).isNull()
    }

    @Test
    fun deviceBackupAlarmsAreWrittenOnConnect() = runTest {
        val h = Harness(this)
        h.start()
        h.advance(5_000)
        assertThat(h.sim.registers[Vsfr.SOUND_CTRL]).isEqualTo(CtrlBits.ALARMS_ONLY)
        assertThat(h.sim.registers[Vsfr.VIBRO_CTRL]!! and CtrlBits.CLICKS).isEqualTo(0)
        assertThat(h.sim.registers[Vsfr.SOUND_ON]).isEqualTo(1)
        assertThat(h.sim.registers[Vsfr.VIBRO_ON]).isEqualTo(1)
        assertThat(h.sim.registers[Vsfr.DR_LEV1_uR_h]).isEqualTo(100)
        assertThat(h.sim.registers[Vsfr.DR_LEV2_uR_h]).isEqualTo(1_000)
        assertThat(h.state.device?.alarmRegisters?.backupAlarmsWritten).isTrue()

        // Changing a threshold rewrites the level.
        h.store.settings.value = AppSettings(alarm = AppSettings().alarm.copy(doseRateNotice = 0.5))
        h.advance(2_000)
        assertThat(h.sim.registers[Vsfr.DR_LEV1_uR_h]).isEqualTo(50)

        // Device controls.
        assertThat(h.engine.resetDeviceDose().isSuccess).isTrue()
        assertThat(h.sim.registers[Vsfr.DOSE_RESET]).isEqualTo(0)
        assertThat(h.engine.setDeviceDisplay(brightness = 5, autoOffS = 30).isSuccess).isTrue()
        assertThat(h.sim.registers[Vsfr.DISP_BRT]).isEqualTo(5)
        assertThat(h.sim.registers[Vsfr.DISP_OFF_TIME]).isEqualTo(3)
        assertThat(h.engine.setDeviceDisplay(autoOffS = 7).isFailure).isTrue()
    }

    @Test
    fun spectrumReadClassifyAndSnapshot() = runTest {
        val h = Harness(this)
        h.start()
        h.advance(30_000)
        val r = h.engine.readSpectrum()
        assertThat(r.isSuccess).isTrue()
        assertThat(h.state.spectrum.latest).isNotNull()
        assertThat(h.state.spectrum.busy).isFalse()
        val id = h.engine.saveSpectrumSnapshot("bg", isBackground = true)
        assertThat(id.getOrThrow()).isEqualTo(1L)
        assertThat(h.store.spectra.single().isBackground).isTrue()
        h.advance(10_000)
        assertThat(h.engine.readSpectrum().isSuccess).isTrue()
        assertThat(h.state.spectrum.backgroundSubtracted).isTrue()
        assertThat(h.engine.resetSpectrum().isSuccess).isTrue()
        assertThat(h.state.spectrum.latest).isNull()
    }

    @Test
    fun backgroundStartWaitsForAudioTap() = runTest {
        val h = Harness(this)
        h.start(userVisible = false)
        h.advance(3_000)
        assertThat(h.audio.started).isEqualTo(0)
        assertThat(h.state.audio.backgroundAudioBlocked).isTrue()
        h.engine.enableAudio()
        h.advance(100)
        assertThat(h.audio.started).isEqualTo(1)
        assertThat(h.state.audio.backgroundAudioBlocked).isFalse()
    }

    @Test
    fun stopFinishesRecordingAndDisarmsWatch() = runTest {
        val h = Harness(this, AppSettings(map = MapConfig(recordTrack = true)))
        h.start()
        h.advance(10_000)
        val rec = h.store.recorders.single()
        assertThat(rec.samples.size).isAtLeast(15)
        // Strictly increasing sample times (batches are spread, never collapsed).
        val times = rec.samples.map { it.first.elapsedMs }
        assertThat(times.zipWithNext().all { (a, b) -> b > a }).isTrue()
        assertThat(h.state.sessionDoseMicroSv).isGreaterThan(0.0)
        assertThat(h.watch.frames).isNotEmpty()
        assertThat(h.watch.frames.last().recording).isTrue()

        h.engine.stopSurvey()
        h.advance(1_000)
        assertThat(rec.finished).isTrue()
        assertThat(h.audio.stopped).isEqualTo(1)
        assertThat(h.state.phase).isEqualTo(SurveyPhase.IDLE)
        assertThat(h.watch.finals).hasSize(1)
        assertThat(h.watch.finals.single().alarm).isEqualTo(AlarmLevel.NONE)
        val framesAfter = h.watch.frames.size
        h.advance(5_000)
        assertThat(h.watch.frames.size).isEqualTo(framesAfter)
        assertThat(h.watch.frames.last().link).isEqualTo(LinkState.DISCONNECTED)
    }

    @Test
    fun noRecordingWhenTrackRecordingOff() = runTest {
        val h = Harness(this, AppSettings(map = MapConfig(recordTrack = false)))
        h.start()
        h.advance(5_000)
        assertThat(h.store.recorders).isEmpty()
        h.engine.startRecording()
        h.advance(1_000)
        assertThat(h.store.recorders).hasSize(1)
        assertThat(h.state.recording.active).isTrue()
    }

    @Test
    fun failedBulkReadDoesNotFakeAConnectionRestore() = runTest {
        val h = Harness(this)
        h.start()
        h.advance(5_000)
        h.transport.unplugged = true
        h.advance(17_000)
        assertThat(h.state.alarms.level).isEqualTo(AlarmLevel.CONNECTION_LOST)
        h.audio.alerts.clear()
        val read = async { h.engine.readSpectrum() }
        h.advance(12_000)
        assertThat(read.await().isFailure).isTrue()
        assertThat(h.state.alarms.level).isEqualTo(AlarmLevel.CONNECTION_LOST)
        assertThat(h.audio.alerts.map { it.kind }).doesNotContain(AlertKind.CONNECTION_RESTORED)
    }

    @Test
    fun successfulBulkReadDoesNotRaiseNoData() = runTest {
        val h = Harness(this)
        h.start()
        h.advance(30_000)
        // A slow link: each spectrum read holds the client ~7 s, starving polling past the 5 s warning.
        repeat(3) {
            h.transport.replyDelayMs = 7_000
            assertThat(h.engine.readSpectrum().isSuccess).isTrue()
            h.transport.replyDelayMs = 0
            assertThat(h.state.alarms.of(AlarmKind.CONNECTION)).isNull()
            h.advance(1_000)
        }
        assertThat(h.state.alarms.of(AlarmKind.CONNECTION)).isNull()
        assertThat(h.state.link.state).isEqualTo(LinkState.CONNECTED)
    }

    @Test
    fun deviceDoseRateAlarmIsNotMirroredOnTopOfTheAppLadder() = runTest {
        val h = Harness(this)
        h.start()
        h.advance(5_000)
        h.field.cps = 115.0 // ≈ 1.5 µSv/h: above the 1 µSv/h NOTICE written to the detector as DR_LEV1
        h.advance(20_000)
        assertThat(h.state.alarms.of(AlarmKind.DOSE_RATE)?.level).isEqualTo(AlarmLevel.NOTICE)
        assertThat(h.state.alarms.of(AlarmKind.DEVICE_DOSE_RATE)).isNull()
        assertThat(h.state.log.any { "DOSE_RATE_ALARM1" in it }).isTrue() // the detector did fire
        assertThat(h.store.recorders.single().events.map { it.first }).contains("device_event")
    }

    @Test
    fun stopThenImmediateStartIsNotClobbered() = runTest {
        val h = Harness(this)
        h.start()
        h.advance(5_000)
        h.engine.stopSurvey()
        h.engine.startSurvey(Target.Simulator, userVisible = true)
        h.advance(5_000)
        assertThat(h.state.phase).isEqualTo(SurveyPhase.RUNNING)
        assertThat(h.state.link.state).isEqualTo(LinkState.CONNECTED)
        assertThat(h.audio.started).isEqualTo(2)
        assertThat(h.audio.stopped).isEqualTo(1)
        assertThat(h.audio.status.value.running).isTrue()
        // The new survey's frames are the last word on the watch.
        assertThat(h.watch.frames.last().link).isNotEqualTo(LinkState.DISCONNECTED)
        assertThat(h.store.recorders).hasSize(2)
        assertThat(h.store.recorders[0].finished).isTrue()
        assertThat(h.store.recorders[1].finished).isFalse()
    }
}

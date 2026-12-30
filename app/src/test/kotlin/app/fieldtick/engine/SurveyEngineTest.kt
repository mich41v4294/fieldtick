package app.fieldtick.engine

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.alarms.AlarmKind
import app.fieldtick.audio.AlertKind
import app.fieldtick.audio.media.HeadsetGesture
import app.fieldtick.data.db.Find
import app.fieldtick.data.settings.DeviceBackground
import app.fieldtick.detector.radiacode.RadiacodeDriver
import app.fieldtick.detector.radiacode.RadiacodeUsbBulkProfile
import app.fieldtick.detector.testkit.LoopbackStreamTransport
import app.fieldtick.detector.testkit.SimulatedStreamPeer
import app.fieldtick.detector.testkit.StreamPeerLink
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.AppSettings
import app.fieldtick.model.Clock
import app.fieldtick.model.GeoFix
import app.fieldtick.model.LinkState
import app.fieldtick.model.MapConfig
import app.fieldtick.model.Sample
import app.fieldtick.protocol.CtrlBits
import app.fieldtick.protocol.Vsfr
import app.fieldtick.detector.radiacode.SimulatorDriver
import app.fieldtick.protocol.sim.SimulatedRadiacode
import app.fieldtick.session.DeviceSession
import app.fieldtick.session.DeviceUpdate
import app.fieldtick.session.Target
import app.fieldtick.signal.BackgroundSource
import app.fieldtick.wearbridge.WatchAction
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import app.fieldtick.audio.speech.RockPrompt
import app.fieldtick.signal.RockFlag
import app.fieldtick.signal.RockGeometry
import app.fieldtick.signal.RockProtocol
import app.fieldtick.signal.RockProtocolSetup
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

    private inner class Harness(
        val ts: TestScope,
        settings: AppSettings = AppSettings(),
        texts: EngineTexts = EnglishEngineTexts,
        /**
         * True: every connect gets a fresh simulator over a fresh loopback link — what the app's
         * [app.fieldtick.detector.radiacode.SimulatorDriver] does for [Target.Simulator] in production
         * (`newSimulatorTransport`). [freshSims] collects them in connect order; the fixed [sim]/[transport]
         * above stays untouched.
         */
        freshSimulatorPerConnect: Boolean = false,
        /**
         * True: every [Target.Usb] connect gets a fresh simulated RC-110 behind a loopback USB bulk
         * transport — a stand-in for a *real* (non-simulated) detector, so the manual-stop test can
         * assert the power-off judgment stays off for hardware.
         */
        realUsbDetectorStandIn: Boolean = false,
        /** True: the shared [sim] is registered with the [SimulatorDriver] (as in production), so quiet mode reaches it. */
        quietCapableSimulator: Boolean = false,
    ) {
        val clock = object : Clock {
            override fun elapsedMs() = 5_000_000L + ts.testScheduler.currentTime
            override fun nowMs() = 1_766_000_000_000L + ts.testScheduler.currentTime
        }
        val field = Field()
        val sim = SimulatedRadiacode(field, clockMs = { clock.nowMs() }, random = Random(7))
        val transport = PausableTransport(sim)
        /** Simulators handed out by the fresh-per-connect factory (empty with the fixed default transport). */
        val freshSims = mutableListOf<SimulatedRadiacode>()
        val session = DeviceSession(
            ApplicationProvider.getApplicationContext(), ts.backgroundScope, clock,
            drivers = testDrivers(),
            simulatorTransport = if (freshSimulatorPerConnect) {
                {
                    SimulatedRadiacode(field, clockMs = { clock.nowMs() }, random = Random(7))
                        .also { freshSims += it }
                        .let { PausableTransport(it) }
                }
            } else if (quietCapableSimulator) {
                { driver -> (driver as SimulatorDriver).newTransport(sim) }
            } else {
                { transport }
            },
            usbTransportFactory = if (realUsbDetectorStandIn) {
                { _, _ ->
                    SimulatedRadiacode(field, clockMs = { clock.nowMs() }, random = Random(7))
                        .let { LoopbackStreamTransport(RadiacodeUsbBulkProfile, UsbRadiacodePeer(it)) }
                }
            } else {
                null
            },
            captureDir = { null },
        )
        val store = FakeStore(settings)
        val audio = FakeAudio()
        val watch = FakeWatch()
        val notifier = FakeNotifier()
        val location = FakeLocation()
        val dispatcher = StandardTestDispatcher(ts.testScheduler)
        val engine = SurveyEngine(
            session, store, audio, watch, notifier, location, FakeBattery(), clock, ts.backgroundScope,
            dispatcher = dispatcher, computeDispatcher = dispatcher, texts = texts,
        )
        val state get() = engine.state.value

        fun start(target: Target = Target.Simulator, userVisible: Boolean = true) {
            engine.startSurvey(target, userVisible)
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

    /** [SimulatedRadiacode] adapted to a [LoopbackStreamTransport] mimicking USB vendor bulk (0483:F123). */
    private class UsbRadiacodePeer(val sim: SimulatedRadiacode) : SimulatedStreamPeer {
        override fun attach(link: StreamPeerLink) {
            sim.setNotificationHandler { link.send(it) }
            sim.onPowerOff = { link.disconnect("detector switched off") }
        }

        override suspend fun onWrite(data: ByteArray) = sim.write(data)
    }

    /**
     * Regression: the engine's pipelines start in its `init` block. With an immediate dispatcher the first settings item
     * is handled during construction and reads the audio status; it used to be declared after `init` and still null
     * then ("AudioStatus.getMuted" NullPointerException logged at app start).
     */
    @Test
    fun constructionWithAnImmediateScopeDoesNotFailOnTheAudioStatus() = runTest {
        val clock = object : Clock {
            override fun elapsedMs() = 5_000_000L
            override fun nowMs() = 1_766_000_000_000L
        }
        val immediate = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val sim = SimulatedRadiacode(Field(), clockMs = { clock.nowMs() }, random = Random(7))
            val session = DeviceSession(
                ApplicationProvider.getApplicationContext(), immediate, clock, drivers = testDrivers(),
                simulatorTransport = { PausableTransport(sim) }, usbTransportFactory = null, captureDir = { null },
            )
            val engine = SurveyEngine(
                session, FakeStore(AppSettings()), FakeAudio(), FakeWatch(), FakeNotifier(), FakeLocation(), FakeBattery(), clock, immediate,
                dispatcher = Dispatchers.Unconfined, computeDispatcher = Dispatchers.Unconfined, texts = EnglishEngineTexts,
            )
            assertThat(engine.state.value.log.filter { "failed" in it && "NullPointer" in it }).isEmpty()
        } finally {
            immediate.cancel()
        }
    }

    @Test
    fun simulatorFieldIsHeldQuietAroundABackgroundCapture() = runTest {
        val h = Harness(this, quietCapableSimulator = true)
        h.start()
        h.advance(5_000)
        assertThat(h.sim.quiet).isFalse()
        h.engine.captureBackground()
        h.advance(1_000)
        // Settling lead: quiet is on, the wizard already sees the capture as started, the 60 s capture has not begun.
        assertThat(h.sim.quiet).isTrue()
        assertThat(h.state.background.captureProgress).isEqualTo(0f)
        h.advance(70_000)
        assertThat(h.state.background.source).isEqualTo(BackgroundSource.CAPTURED)
        assertThat(h.sim.quiet).isFalse()

        // Cancelling during the lead releases the field and never starts the capture.
        h.engine.captureBackground()
        h.advance(1_000)
        assertThat(h.sim.quiet).isTrue()
        h.engine.cancelBackgroundCapture()
        h.advance(1_000)
        assertThat(h.sim.quiet).isFalse()
        assertThat(h.state.background.captureProgress).isNull()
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
    fun connectionAlertsOffOnPhoneAndWatchKeepsTheLinkVisibleButSilent() = runTest {
        val alarm = AppSettings().alarm.copy(connectionAlertsEnabled = false, connectionAlertsOnWatch = false)
        val h = Harness(this, settings = AppSettings(alarm = alarm))
        h.start()
        h.advance(5_000)
        h.audio.alerts.clear()
        h.transport.unplugged = true
        h.advance(30_000)
        // The real state is lost: Live and the survey notification show it ...
        assertThat(h.state.alarms.level).isEqualTo(AlarmLevel.CONNECTION_LOST)
        assertThat(h.state.link.readingStale || h.state.link.state != LinkState.CONNECTED).isTrue()
        // ... but nothing sounds, buzzes, speaks, posts a heads-up or reaches the watch.
        assertThat(h.audio.alerts.map { it.kind }).containsNoneOf(AlertKind.NO_DATA, AlertKind.CONNECTION_LOST)
        assertThat(h.notifier.shown.filter { it.level != AlarmLevel.NONE }).isEmpty()
        assertThat(h.watch.alarms.map { it.level }).doesNotContain(AlarmLevel.CONNECTION_LOST)
        assertThat(h.watch.frames.last().alarm).isNotEqualTo(AlarmLevel.CONNECTION_LOST)
    }

    @Test
    fun connectionAlertsCanBeKeptOnThePhoneAndOffOnTheWatch() = runTest {
        val alarm = AppSettings().alarm.copy(connectionAlertsOnWatch = false)
        val h = Harness(this, settings = AppSettings(alarm = alarm))
        h.start()
        h.advance(5_000)
        h.transport.unplugged = true
        h.advance(30_000)
        assertThat(h.audio.alerts.map { it.kind }).contains(AlertKind.CONNECTION_LOST)
        assertThat(h.notifier.current?.level).isEqualTo(AlarmLevel.CONNECTION_LOST)
        assertThat(h.notifier.current?.localOnly).isTrue() // never bridged to the watch
        assertThat(h.watch.alarms.map { it.level }).doesNotContain(AlarmLevel.CONNECTION_LOST)
        assertThat(h.watch.frames.last().alarm).isNotEqualTo(AlarmLevel.CONNECTION_LOST)
    }

    @Test
    fun connectionAlertsCanBeKeptOnTheWatchAndOffOnThePhone() = runTest {
        val alarm = AppSettings().alarm.copy(connectionAlertsEnabled = false)
        val h = Harness(this, settings = AppSettings(alarm = alarm))
        h.start()
        h.advance(5_000)
        h.audio.alerts.clear()
        h.transport.unplugged = true
        h.advance(30_000)
        assertThat(h.audio.alerts.map { it.kind }).containsNoneOf(AlertKind.NO_DATA, AlertKind.CONNECTION_LOST)
        assertThat(h.notifier.shown.filter { it.level != AlarmLevel.NONE }).isEmpty()
        assertThat(h.watch.alarms.last().level).isEqualTo(AlarmLevel.CONNECTION_LOST)
    }

    @Test
    fun reconnectAnnouncementCanBeSwitchedOff() = runTest {
        val alarm = AppSettings().alarm.copy(announceReconnect = false)
        val h = Harness(this, settings = AppSettings(alarm = alarm))
        h.start()
        h.advance(5_000)
        h.transport.unplugged = true
        h.advance(30_000)
        h.transport.unplugged = false
        h.advance(60_000)
        assertThat(h.state.alarms.level).isEqualTo(AlarmLevel.NONE)
        assertThat(h.audio.alerts.map { it.kind }).doesNotContain(AlertKind.CONNECTION_RESTORED)
        assertThat(h.audio.alerts.map { it.kind }).contains(AlertKind.CONNECTION_LOST)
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
    fun samplesQueuedBeforeRestartCannotLeakIntoTheNewSurvey() = runTest {
        val h = Harness(this)
        h.start()
        h.advance(5_000)
        val previous = h.state.reading!!
        val stale = Sample(
            elapsedMs = previous.elapsedMs,
            wallMs = previous.wallMs,
            cps = 999.0,
            cpsErrPct = 1.0,
            doseRateMicroSvH = 1.0,
            doseRateErrPct = 1.0,
        )
        val engineSink = h.session.sink!!
        h.engine.stopSurvey()
        runCurrent()

        // Keep the new connection alive, but hold back its automatic samples. The queued batch from the
        // previous epoch is then delivered explicitly, exactly as it can be when stop/start overlap.
        h.session.sink = { update -> if (update !is DeviceUpdate.Samples) engineSink(update) }
        h.engine.startSurvey(Target.Simulator, userVisible = true)
        runCurrent()
        assertThat(h.state.isRunning).isTrue()
        assertThat(h.state.reading).isNull()

        engineSink(DeviceUpdate.Samples(listOf(stale)))
        runCurrent()
        assertThat(h.state.reading).isNull()
        assertThat(h.audio.readings.none { it.cps == 999.0 }).isTrue()
        h.engine.stopSurvey()
        runCurrent()
    }

    @Test
    fun powerOffIsAnExpectedDisconnectNotALinkLoss() = runTest {
        for (replies in listOf(true, false)) {
            val h = Harness(this)
            // Some units switch off before replying: the driver then sees a timeout / link drop, still a success.
            h.sim.powerOffReplies = replies
            h.start()
            h.advance(5_000)
            assertThat(h.state.link.state).isEqualTo(LinkState.CONNECTED)
            h.audio.alerts.clear()
            val off = async { h.engine.powerOffDetector() }
            h.advance(15_000)
            assertThat(off.await().isSuccess).isTrue()
            assertThat(h.sim.poweredOff).isTrue()
            // Survey over on purpose: watch disarmed with the final frame, no connection-lost alarm anywhere.
            assertThat(h.state.detectorPoweredOff).isTrue()
            assertThat(h.state.isRunning).isFalse()
            assertThat(h.watch.finals).isNotEmpty()
            h.advance(60_000)
            assertThat(h.state.alarms.of(AlarmKind.CONNECTION)).isNull()
            assertThat(h.audio.alerts.map { it.kind }).containsNoneOf(AlertKind.NO_DATA, AlertKind.CONNECTION_LOST)
            assertThat(h.watch.alarms.map { it.level }).doesNotContain(AlarmLevel.CONNECTION_LOST)
            assertThat(h.notifier.current?.level).isNotEqualTo(AlarmLevel.CONNECTION_LOST)
            // No auto-reconnect: the session ended and says why.
            assertThat(h.session.isActive).isFalse()
            assertThat(h.session.state.value.poweredOff).isTrue()
            h.engine.stopSurvey(); runCurrent()
        }
    }

    @Test
    fun powerOffFlagSurvivesAnImmediateStop() = runTest {
        // SurveyController stops the service as soon as the command returns, possibly before the session's
        // PoweredOff update arrives: the notice must still be shown.
        val h = Harness(this)
        h.start()
        h.advance(5_000)
        val off = async { h.engine.powerOffDetector() }
        while (!off.isCompleted) h.advance(100)
        assertThat(off.await().isSuccess).isTrue()
        h.engine.stopSurvey()
        h.advance(30_000)
        assertThat(h.state.detectorPoweredOff).isTrue()
        assertThat(h.state.isRunning).isFalse()
        assertThat(h.state.alarms.of(AlarmKind.CONNECTION)).isNull()
    }

    @Test
    fun refusedPowerOffDisarmsTheExpectedDisconnect() = runTest {
        val h = Harness(this)
        h.sim.rejectWrites += Vsfr.DEVICE_ON
        h.start()
        h.advance(5_000)
        val off = async { h.engine.powerOffDetector() }
        h.advance(2_000)
        assertThat(off.await().isFailure).isTrue()
        assertThat(h.state.isRunning).isTrue()
        assertThat(h.state.detectorPoweredOff).isFalse()
        // A real link loss afterwards alarms as always.
        h.transport.unplugged = true
        h.advance(17_000)
        assertThat(h.state.alarms.level).isEqualTo(AlarmLevel.CONNECTION_LOST)
        h.engine.stopSurvey(); runCurrent()
    }

    /**
     * The reported sequence on the simulated RC-110: Turn off → Reconnect → Turn off. Every connect gets a
     * fresh simulator (as the app's [app.fieldtick.detector.radiacode.SimulatorDriver] does), and the
     * controller's service stop can land before the session's PoweredOff update — the "Detector turned off"
     * notice ([SurveyState.detectorPoweredOff] with the survey stopped) must survive both power-offs.
     */
    @Test
    fun powerOffAfterReconnectShowsTheNoticeAgain() = runTest {
        val h = Harness(this, freshSimulatorPerConnect = true)
        h.start()
        h.advance(5_000)
        assertThat(h.state.link.state).isEqualTo(LinkState.CONNECTED)
        assertThat(h.state.detectorPoweredOff).isFalse()
        assertThat(h.freshSims).hasSize(1)

        // 1st power-off from the device menu.
        val off1 = async { h.engine.powerOffDetector() }
        while (!off1.isCompleted) h.advance(100)
        assertThat(off1.await().isSuccess).isTrue()
        // SurveyController stops the service as soon as the command returns, possibly before the session's
        // PoweredOff update arrives: the notice must still be shown.
        h.engine.stopSurvey()
        h.advance(30_000)
        assertThat(h.state.detectorPoweredOff).isTrue()
        assertThat(h.state.isRunning).isFalse()

        // Reconnect from the same menu.
        h.engine.startSurvey(Target.Simulator, userVisible = true)
        h.advance(5_000)
        assertThat(h.state.isRunning).isTrue()
        assertThat(h.state.link.state).isEqualTo(LinkState.CONNECTED)
        assertThat(h.state.detectorPoweredOff).isFalse()
        assertThat(h.freshSims).hasSize(2)

        // 2nd power-off: the notice must appear again.
        val off2 = async { h.engine.powerOffDetector() }
        while (!off2.isCompleted) h.advance(100)
        assertThat(off2.await().isSuccess).isTrue()
        h.engine.stopSurvey()
        h.advance(30_000)
        assertThat(h.state.detectorPoweredOff).isTrue()
        assertThat(h.state.isRunning).isFalse()
    }

    /** Same sequence, but neither power-off is followed by an explicit stop: the session's own
     *  [DeviceUpdate.PoweredOff] ends the survey (the ordering the service stop does not always win). */
    @Test
    fun powerOffAfterReconnectShowsTheNoticeAgainWithoutExplicitStop() = runTest {
        val h = Harness(this, freshSimulatorPerConnect = true)
        h.start()
        h.advance(5_000)
        assertThat(h.state.link.state).isEqualTo(LinkState.CONNECTED)

        val off1 = async { h.engine.powerOffDetector() }
        while (!off1.isCompleted) h.advance(100)
        assertThat(off1.await().isSuccess).isTrue()
        h.advance(30_000)
        assertThat(h.state.detectorPoweredOff).isTrue()
        assertThat(h.state.isRunning).isFalse()

        h.engine.startSurvey(Target.Simulator, userVisible = true)
        h.advance(5_000)
        assertThat(h.state.isRunning).isTrue()
        assertThat(h.state.link.state).isEqualTo(LinkState.CONNECTED)
        assertThat(h.state.detectorPoweredOff).isFalse()
        assertThat(h.freshSims).hasSize(2)

        val off2 = async { h.engine.powerOffDetector() }
        while (!off2.isCompleted) h.advance(100)
        assertThat(off2.await().isSuccess).isTrue()
        h.advance(30_000)
        assertThat(h.state.detectorPoweredOff).isTrue()
        assertThat(h.state.isRunning).isFalse()
    }

    /**
     * The reconnect can be tapped while the previous power-off's session update is still in flight:
     * the stale [DeviceUpdate.PoweredOff] must not stop (or mark) the new survey.
     */
    @Test
    fun stalePoweredOffUpdateDoesNotKillAReconnectedSurvey() = runTest {
        val h = Harness(this, freshSimulatorPerConnect = true)
        h.start()
        h.advance(5_000)
        assertThat(h.state.link.state).isEqualTo(LinkState.CONNECTED)

        val off1 = async { h.engine.powerOffDetector() }
        while (!off1.isCompleted) h.advance(100)
        assertThat(off1.await().isSuccess).isTrue()
        // Reconnect immediately: the session's PoweredOff update may still be queued for the engine.
        h.engine.startSurvey(Target.Simulator, userVisible = true)
        h.advance(5_000)
        assertThat(h.state.isRunning).isTrue()
        assertThat(h.state.link.state).isEqualTo(LinkState.CONNECTED)
        assertThat(h.state.detectorPoweredOff).isFalse()

        // Power off the reconnected survey: the notice must appear and stay.
        val off2 = async { h.engine.powerOffDetector() }
        while (!off2.isCompleted) h.advance(100)
        assertThat(off2.await().isSuccess).isTrue()
        h.engine.stopSurvey()
        h.advance(30_000)
        assertThat(h.state.detectorPoweredOff).isTrue()
        assertThat(h.state.isRunning).isFalse()
    }

    /**
     * Manually stopping a simulated session (the Live screen's Stop, a notification action, the service
     * teardown): the detector must be judged off. The session owns the simulator instance, so stopping
     * the session drops it — nothing is "still on" to reconnect to — and the "Detector turned off"
     * notice with its Connect action is the way back in.
     */
    @Test
    fun manualStopOfASimulatorSessionJudgesTheDetectorOff() = runTest {
        val h = Harness(this, freshSimulatorPerConnect = true)
        h.start()
        h.advance(5_000)
        assertThat(h.state.link.state).isEqualTo(LinkState.CONNECTED)
        assertThat(h.state.detectorPoweredOff).isFalse()

        // A manual stop: no power-off command, just stopSurvey() — what commands::stop calls.
        h.engine.stopSurvey()
        h.advance(30_000)
        assertThat(h.state.detectorPoweredOff).isTrue()
        assertThat(h.state.isRunning).isFalse()
        assertThat(h.state.link.state).isEqualTo(LinkState.DISCONNECTED)
        assertThat(h.session.isActive).isFalse()
        // Ended on purpose: no connection alarm, no no-data/connection-lost alert afterwards.
        assertThat(h.state.alarms.of(AlarmKind.CONNECTION)).isNull()

        // Reconnecting clears the notice; a real power-off still shows the banner afterwards.
        h.start()
        h.advance(5_000)
        assertThat(h.state.isRunning).isTrue()
        assertThat(h.state.link.state).isEqualTo(LinkState.CONNECTED)
        assertThat(h.state.detectorPoweredOff).isFalse()
        val off = async { h.engine.powerOffDetector() }
        while (!off.isCompleted) h.advance(100)
        assertThat(off.await().isSuccess).isTrue()
        h.advance(30_000)
        assertThat(h.state.detectorPoweredOff).isTrue()
        assertThat(h.state.isRunning).isFalse()
    }

    /**
     * A real detector keeps running after the app stops the survey: only the power-off flow judges it
     * off. A manual stop of a real (USB) session must not claim it is off — no notice, no "turn it on"
     * advice for hardware that is still on.
     */
    @Test
    fun manualStopOfARealDetectorKeepsItJudgedOn() = runTest {
        val h = Harness(this, realUsbDetectorStandIn = true)
        h.start(Target.Usb("usb-rc110", "RadiaCode", 0x0483, 0xF123, RadiacodeDriver.ID))
        h.advance(5_000)
        assertThat(h.state.link.state).isEqualTo(LinkState.CONNECTED)
        assertThat(h.state.detectorPoweredOff).isFalse()

        h.engine.stopSurvey()
        h.advance(30_000)
        assertThat(h.state.detectorPoweredOff).isFalse()
        assertThat(h.state.isRunning).isFalse()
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
        // Every start offers the data layer the interrupted-session window (30 min by default).
        assertThat(h.store.resumeWindows).containsExactly(30 * 60_000L, 30 * 60_000L)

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
        // The background was captured: stored explicitly (not derived from ratio/backgroundCps by core:data).
        assertThat(rock.backgroundKnown).isTrue()
        assertThat(rock.score).isGreaterThan(0.0)
        assertThat(h.state.rock.savedFindCreated).isTrue()
        assertThat(h.audio.rockSettled).isEqualTo(1)
        val sp = h.store.spectra.single()
        assertThat(sp.findId).isEqualTo(rock.findId)
        assertThat(sp.totalCounts).isGreaterThan(0)
        assertThat(h.state.rock.savedRockId).isEqualTo(1L)
        assertThat(h.state.rock.savedSpectrumId).isEqualTo(1L)
        if (System.getenv("FT_DEBUG") != null) println(h.state.log.joinToString("\n"))
    }

    @Test
    fun standardRockMeasurementFollowsProtocolAndStoresMetadata() = runTest {
        val h = Harness(this)
        h.startWithBackground()
        h.engine.startStandardRockMeasurement(RockProtocolSetup(searchPeakCps = 320.0))
        h.advance(500)
        assertThat(h.state.rock.running).isTrue()
        assertThat(h.state.rock.protocol).isNotNull()
        assertThat(h.audio.rockPrompts).contains(RockPrompt.COUNTING)
        h.field.cps = 300.0
        // A quick measurement would settle in ~10 s; the protocol counts ≥ 180 s after warm-up.
        h.advance(120_000)
        assertThat(h.state.rock.running).isTrue()
        repeat(120) { if (h.state.rock.running) h.advance(1_000) }
        h.advance(5_000)
        assertThat(h.state.rock.running).isFalse()
        val rock = h.store.rocks.single()
        assertThat(rock.protocolVersion).isEqualTo(RockProtocol.VERSION)
        assertThat(rock.accumulatedS!!).isAtLeast(180.0)
        assertThat(rock.geometry).isEqualTo("SPECIMEN")
        assertThat(rock.caseOn).isFalse()
        assertThat(rock.backgroundSource).isEqualTo("CAPTURED")
        assertThat(rock.backgroundAgeS!!).isAtLeast(0.0)
        assertThat(rock.searchPeakCps).isEqualTo(320.0)
        assertThat(rock.spectrumId).isEqualTo(h.store.spectra.single().id)
        assertThat(rock.compliant).isTrue()
        assertThat(RockFlag.fromMask(rock.protocolFlags).filter { it.blocking }).isEmpty()
        assertThat(h.state.rock.assessment!!.compliant).isTrue()
        assertThat(h.state.rock.spectrumPending).isFalse()
        assertThat(h.audio.rockPrompts).contains(RockPrompt.DONE)
    }

    @Test
    fun standardMeasurementStoppedEarlyIsNotCompliantAndQuickOneHasNoProtocol() = runTest {
        val h = Harness(this)
        h.startWithBackground()
        h.engine.startStandardRockMeasurement(RockProtocolSetup(caseOn = true, supportsSpectrum = false))
        h.field.cps = 300.0
        h.advance(40_000)
        h.engine.finishRockMeasurement()
        h.advance(5_000)
        val rock = h.store.rocks.single()
        assertThat(rock.compliant).isFalse()
        assertThat(RockFlag.fromMask(rock.protocolFlags)).containsAtLeast(RockFlag.TOO_SHORT, RockFlag.CASE_ON)
        // No spectrum capability: no spectrum read, no SPECTRUM_MISSING.
        assertThat(h.store.spectra).isEmpty()
        assertThat(RockFlag.fromMask(rock.protocolFlags)).doesNotContain(RockFlag.SPECTRUM_MISSING)

        h.engine.startRockMeasurement()
        h.advance(30_000)
        val quick = h.store.rocks.last()
        assertThat(h.store.rocks).hasSize(2)
        assertThat(quick.protocolVersion).isNull()
        assertThat(quick.compliant).isFalse()
    }

    @Test
    fun repeatStartedWhileThePreviousIsStillSavingKeepsItsProtocol() = runTest {
        val h = Harness(this)
        h.startWithBackground()
        h.engine.startStandardRockMeasurement(RockProtocolSetup())
        h.field.cps = 300.0
        h.advance(40_000)
        // Stop, and start the repeat at once: the first save (find, rock, spectrum read) is still in flight.
        h.engine.finishRockMeasurement()
        h.engine.startStandardRockMeasurement(RockProtocolSetup(repeatOfRockId = 1))
        h.advance(500)
        assertThat(h.state.rock.running).isTrue()
        assertThat(h.state.rock.protocol?.repeatOfRockId).isEqualTo(1L)
        h.advance(5_000)
        // The first save finishing must not clear the running repeat's protocol.
        assertThat(h.state.rock.protocol?.repeatOfRockId).isEqualTo(1L)
        h.advance(30_000)
        h.engine.finishRockMeasurement()
        h.advance(5_000)
        assertThat(h.store.rocks).hasSize(2)
        assertThat(h.store.rocks.map { it.protocolVersion }).containsExactly(1, 1)
        assertThat(h.store.rocks[1].repeatOfRockId).isEqualTo(1L)
        // Each has its own rock-only spectrum.
        assertThat(h.store.spectra).hasSize(2)
        assertThat(h.store.rocks.map { it.spectrumId }).containsExactly(1L, 2L)
    }

    @Test
    fun watchRockButtonStartsStandardMeasurementWhileWizardIsArmed() = runTest {
        val h = Harness(this)
        h.startWithBackground()
        h.engine.armRockProtocol(RockProtocolSetup(geometry = RockGeometry.OUTCROP))
        h.advance(500)
        h.watch.onAction!!.invoke(WatchAction.START_ROCK_MEASUREMENT)
        h.advance(500)
        assertThat(h.state.rock.running).isTrue()
        assertThat(h.state.rock.protocol?.geometry).isEqualTo(RockGeometry.OUTCROP)
        h.engine.cancelRockMeasurement()
        h.engine.armRockProtocol(null)
        h.advance(500)
        h.watch.onAction!!.invoke(WatchAction.START_ROCK_MEASUREMENT)
        h.advance(500)
        assertThat(h.state.rock.protocol).isNull()
    }

    @Test
    fun undoFindDeletesTheFindAndClearsSurveyState() = runTest {
        val h = Harness(this)
        h.startWithBackground()
        h.field.cps = 60.0
        h.advance(5_000)
        val id = h.engine.markFind()!!
        assertThat(h.state.finds.count).isEqualTo(1)
        assertThat(h.engine.undoFind(id)).isTrue()
        assertThat(h.store.finds).isEmpty()
        assertThat(h.state.finds.count).isEqualTo(0)
        assertThat(h.state.finds.last).isNull()
    }

    @Test
    fun undoStillDeletesTheFindAfterTheSurveyStopped() = runTest {
        val h = Harness(this)
        h.startWithBackground()
        h.field.cps = 60.0
        h.advance(5_000)
        val id = h.engine.markFind()!!
        h.engine.stopSurvey()
        h.advance(1_000)
        assertThat(h.state.phase).isEqualTo(SurveyPhase.IDLE)
        assertThat(h.engine.undoFind(id)).isTrue()
        assertThat(h.store.finds).isEmpty()
    }

    @Test
    fun undoOfAnUnknownFindReportsFailure() = runTest {
        val h = Harness(this)
        h.startWithBackground()
        assertThat(h.engine.undoFind(12345L)).isFalse()
    }

    @Test
    fun standardMeasurementCanTargetAnExistingFind() = runTest {
        val h = Harness(this)
        h.startWithBackground()
        val first = h.engine.markFind("first")!!
        h.engine.markFind("second")
        h.engine.startStandardRockMeasurement(RockProtocolSetup(supportsSpectrum = false), first)
        h.field.cps = 200.0
        h.advance(40_000)
        h.engine.finishRockMeasurement()
        h.advance(5_000)
        val rock = h.store.rocks.single()
        assertThat(rock.findId).isEqualTo(first)
        assertThat(h.store.finds).hasSize(2)
        assertThat(h.state.rock.savedFindCreated).isFalse()
    }

    @Test
    fun rockMeasuredFromExistingFindWithoutRecordingInheritsTheFindSession() = runTest {
        // Track recording off: no recorder session runs, so the measurement has no session of its own.
        val h = Harness(this, AppSettings(map = MapConfig(recordTrack = false)))
        h.startWithBackground()
        assertThat(h.store.recorders).isEmpty()
        // A find from an earlier (finished) recording session, measured through the wizard.
        h.store.finds += Find(id = 77, sessionId = 42, wallMs = h.clock.nowMs(), note = "earlier walk")
        h.engine.startStandardRockMeasurement(RockProtocolSetup(supportsSpectrum = false), 77)
        h.field.cps = 200.0
        h.advance(40_000)
        h.engine.finishRockMeasurement()
        h.advance(5_000)
        val rock = h.store.rocks.single()
        assertThat(rock.findId).isEqualTo(77)
        assertThat(h.state.rock.savedFindCreated).isFalse()
        // Provenance stays complete: the rock inherits the find's session.
        assertThat(rock.sessionId).isEqualTo(42)
    }

    @Test
    fun rockLinksToRecentNearbyFind() = runTest {
        val h = Harness(this)
        h.startWithBackground()
        val fixAt = { GeoFix(h.clock.nowMs(), h.clock.elapsedMs(), 50.0870, 14.4210, 5f) }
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
        // The user's find: a discarded measurement must not delete it.
        assertThat(h.state.rock.savedFindCreated).isFalse()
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

        h.location.lastFix.value = GeoFix(h.clock.nowMs(), h.clock.elapsedMs(), 49.1951, 16.6068, 4f)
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
        // The driver writes only registers that differ: compare what the detector reports, factory values included.
        assertThat(h.sim.readRegister(Vsfr.SOUND_CTRL)).isEqualTo(CtrlBits.ALARMS_ONLY)
        assertThat(h.sim.readRegister(Vsfr.VIBRO_CTRL)!! and CtrlBits.CLICKS).isEqualTo(0)
        assertThat(h.sim.readRegister(Vsfr.SOUND_ON)).isEqualTo(1)
        assertThat(h.sim.readRegister(Vsfr.VIBRO_ON)).isEqualTo(1)
        // The simulator already holds 100 / 1000 µR/h (the driver writes only what differs): checked via the read-back.
        assertThat(h.state.device?.alarmRegisters?.doseRateLevel1MicroSvH).isEqualTo(1.0)
        assertThat(h.state.device?.alarmRegisters?.doseRateLevel2MicroSvH).isEqualTo(10.0)
        assertThat(h.state.device?.alarmRegisters?.backupAlarmsWritten).isTrue()

        // Changing a threshold rewrites the level.
        h.store.settings.value = AppSettings(alarm = AppSettings().alarm.copy(doseRateNotice = 0.5))
        h.advance(2_000)
        assertThat(h.sim.registers[Vsfr.DR_LEV1_uR_h]).isEqualTo(50)

        // Device controls.
        assertThat(h.engine.resetDeviceDose().isSuccess).isTrue()
        assertThat(h.sim.registers[Vsfr.DOSE_RESET]).isEqualTo(0)
        assertThat(h.engine.setDeviceDisplay(brightness = 3, autoOffS = 30).isSuccess).isTrue()
        assertThat(h.sim.readRegister(Vsfr.DISP_BRT)).isEqualTo(3)
        assertThat(h.sim.readRegister(Vsfr.DISP_OFF_TIME)).isEqualTo(3)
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
    fun replayedHistoryIsRecordedWithPhonePositionsAndCountedInTheDoseButNeverShownLive() = runTest {
        val h = Harness(this, AppSettings(map = MapConfig(recordTrack = true)))
        h.start()
        // The phone keeps fixing once a second throughout.
        fun fixAt(t: Long) = GeoFix(h.clock.nowMs(), t, 49.0 + t * 1e-9, 16.0, 5f)
        h.location.emitFix(fixAt(h.clock.elapsedMs()))
        h.advance(5_000)
        val rec = h.store.recorders.single()
        val lastLive = rec.samples.last().first
        // The detector stops answering for 4 s (link gap; not long enough for a reconnect) …
        h.transport.unplugged = true
        repeat(4) { h.advance(1_000); h.location.emitFix(fixAt(h.clock.elapsedMs())) }
        val doseBefore = h.state.sessionDoseMicroSv
        val readingBefore = h.state.reading
        val alarmBefore = h.state.alarms.level
        // … and then replays what it measured meanwhile — a high rate that must not alarm or show as live.
        val gap = (1..6).map { i ->
            val t = lastLive.elapsedMs + i * 500L
            Sample(t, lastLive.wallMs + i * 500L, cps = 5_000.0, cpsErrPct = 1.0, doseRateMicroSvH = 60.0, doseRateErrPct = 1.0)
        }
        h.session.sink!!.invoke(app.fieldtick.session.DeviceUpdate.Backfill(gap))
        h.ts.runCurrent()
        assertThat(rec.samples.map { it.first.elapsedMs }).containsAtLeastElementsIn(gap.map { it.elapsedMs }).inOrder()
        val placed = rec.samples.filter { it.first.cps == 5_000.0 }
        assertThat(placed).hasSize(6)
        assertThat(placed.all { it.second != null && kotlin.math.abs(it.second!!.elapsedMs - it.first.elapsedMs) <= 1_000 }).isTrue()
        // 6 × 0.5 s at 60 µSv/h: the dose grows by ~0.05 µSv instead of nothing for the gap.
        assertThat(h.state.sessionDoseMicroSv - doseBefore).isWithin(0.02).of(60.0 * 3.0 / 3600.0)
        assertThat(h.state.reading).isEqualTo(readingBefore)
        assertThat(h.state.alarms.level).isEqualTo(alarmBefore)
        // A replay of the same span again adds nothing (de-duplication).
        h.session.sink!!.invoke(app.fieldtick.session.DeviceUpdate.Backfill(gap))
        h.ts.runCurrent()
        assertThat(rec.samples.count { it.first.cps == 5_000.0 }).isEqualTo(6)
        // The recording gets one "backfilled" marker once live data resumes.
        h.transport.unplugged = false
        h.advance(3_000)
        assertThat(rec.events.map { it.first }.count { it == "backfilled" }).isEqualTo(1)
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

    // ---- follow-ups: persisted background σ, device alarm levels, background spectrum cache, texts ------------

    @Test
    fun capturedBackgroundPersistsSigmaAndCaptureLength() = runTest {
        val h = Harness(this)
        h.startWithBackground()
        val saved = h.store.backgrounds.getValue("RC-110-000001")
        assertThat(saved.captureDurationS!!).isWithin(1.5).of(60.0)
        // core:signal's σ of the captured mean (not assumed from a 60 s Poisson capture).
        assertThat(saved.cpsSigma!!).isGreaterThan(0.0)
        assertThat(saved.cpsSigma!!).isLessThan(saved.cps)

        // A capture finished early keeps its real (shorter) length.
        h.engine.captureBackground()
        h.advance(20_000)
        h.engine.finishBackgroundCaptureNow()
        h.advance(500)
        val short = h.store.backgrounds.getValue("RC-110-000001")
        assertThat(short.captureDurationS!!).isWithin(2.0).of(20.0)
        assertThat(short.cpsSigma!!).isGreaterThan(saved.cpsSigma!!)
    }

    @Test
    fun restoredBackgroundUsesStoredSigmaThenStoredLengthThenTheLegacyDefault() {
        val legacy = SurveyEngine.restoredBackground("S", "RC-110", DeviceBackground(20.0, 0.26, 5), legacyCaptureMs = 60_000)
        assertThat(legacy.durationMs).isEqualTo(60_000)
        assertThat(legacy.cpsSigma).isWithin(1e-9).of(kotlin.math.sqrt(20.0 / 60.0))
        assertThat(legacy.doseRateSigma).isWithin(1e-9).of(0.26 * legacy.cpsSigma / 20.0)

        val withLength = SurveyEngine.restoredBackground("S", "RC-110", DeviceBackground(20.0, 0.26, 5, captureDurationS = 12.0), 60_000)
        assertThat(withLength.durationMs).isEqualTo(12_000)
        assertThat(withLength.cpsSigma).isWithin(1e-9).of(kotlin.math.sqrt(20.0 / 12.0))

        val full = SurveyEngine.restoredBackground("S", "RC-110", DeviceBackground(20.0, 0.26, 5, cpsSigma = 0.11, captureDurationS = 600.0), 60_000)
        assertThat(full.cpsSigma).isEqualTo(0.11)
        assertThat(full.durationMs).isEqualTo(600_000)
        assertThat(full.capturedWallMs).isEqualTo(5)

        // Garbage (NaN σ, zero length) falls back instead of poisoning the background.
        val bad = SurveyEngine.restoredBackground("S", "RC-110", DeviceBackground(20.0, 0.26, 5, cpsSigma = Double.NaN, captureDurationS = 0.0), 60_000)
        assertThat(bad.durationMs).isEqualTo(60_000)
        assertThat(bad.cpsSigma).isWithin(1e-9).of(kotlin.math.sqrt(20.0 / 60.0))

        // Round trip of what the engine persists.
        val st = full.copy(cpsSigma = 0.2, durationMs = 45_000)
        val p = SurveyEngine.persistedBackground(st)
        assertThat(p.cpsSigma).isEqualTo(0.2)
        assertThat(p.captureDurationS).isEqualTo(45.0)
        val back = SurveyEngine.restoredBackground("S", "RC-110", p, 60_000)
        assertThat(back.cpsSigma).isEqualTo(0.2)
        assertThat(back.durationMs).isEqualTo(45_000)
        assertThat(back.cps).isEqualTo(st.cps)
    }

    @Test
    fun restoredShortCaptureIsNotRejected() = runTest {
        val h = Harness(this)
        h.store.backgrounds["RC-110-000001"] = DeviceBackground(18.0, 0.23, 123L, cpsSigma = 1.2, captureDurationS = 12.0)
        h.start()
        h.advance(3_000)
        assertThat(h.state.background.source).isEqualTo(BackgroundSource.CAPTURED)
        assertThat(h.state.background.cps).isEqualTo(18.0)
    }

    @Test
    fun alarmRegistersAreOnlyReadWhenWritingIsOff() = runTest {
        val h = Harness(this, AppSettings(alarm = AppSettings().alarm.copy(writeDeviceAlarms = false)))
        h.sim.registers[Vsfr.DR_LEV1_uR_h] = 1_000
        h.sim.registers[Vsfr.DR_LEV2_uR_h] = 10_000
        h.start()
        h.advance(5_000)
        val regs = h.state.device?.alarmRegisters!!
        assertThat(regs.doseRateLevel1MicroSvH).isEqualTo(10.0)
        assertThat(regs.doseRateLevel2MicroSvH).isEqualTo(100.0)
        assertThat(regs.backupAlarmsWritten).isFalse()
        assertThat(h.sim.registers[Vsfr.DR_LEV1_uR_h]).isEqualTo(1_000) // untouched
        assertThat(h.sim.registers.containsKey(Vsfr.SOUND_CTRL)).isFalse()
    }

    /** A DOSE_RATE_ALARM1 event as the session delivers it (bypassing the simulator's own alarm logic). */
    private fun Harness.injectDeviceDoseRateAlarm(code: Int = 9) {
        val e = app.fieldtick.detector.DetectorEvent.DeviceAlarm(
            clock.elapsedMs(), clock.nowMs(), app.fieldtick.detector.DeviceAlarmKind.DOSE_RATE, level = code - 8, value = 2.0, vendorCode = code,
        )
        session.sink?.invoke(app.fieldtick.session.DeviceUpdate.DeviceEvents(listOf(e), clock.nowMs()))
        ts.runCurrent()
    }

    @Test
    fun deviceDoseRateAlarmIsMirroredWhenAppDataIsStaleAtTheRegisterLevel() = runTest {
        val h = Harness(this)
        h.start()
        h.advance(5_000)
        // Fresh data: an ALARM1 event is not mirrored (the app's ladder covers it).
        h.injectDeviceDoseRateAlarm()
        h.advance(1_000)
        assertThat(h.state.alarms.of(AlarmKind.DEVICE_DOSE_RATE)).isNull()

        // Stale data (≥ 5 s without samples): the same event is mirrored, at the level DR_LEV1 maps to (NOTICE).
        h.transport.unplugged = true
        h.advance(7_000)
        h.injectDeviceDoseRateAlarm()
        h.advance(1_000)
        val mirrored = h.state.alarms.of(AlarmKind.DEVICE_DOSE_RATE)
        assertThat(mirrored).isNotNull()
        assertThat(mirrored!!.level).isEqualTo(AlarmLevel.NOTICE)
        // ALARM2 (DR_LEV2 = the app's 10 µSv/h WARNING threshold) → WARNING, not DANGER.
        h.injectDeviceDoseRateAlarm(code = 10)
        h.advance(1_000)
        assertThat(h.state.alarms.of(AlarmKind.DEVICE_DOSE_RATE)!!.level).isEqualTo(AlarmLevel.WARNING)
    }

    @Test
    fun backgroundSpectrumChangesOutsideTheEngineApplyImmediately() = runTest {
        val h = Harness(this)
        h.start()
        h.advance(30_000)
        assertThat(h.engine.readSpectrum().isSuccess).isTrue()
        assertThat(h.state.spectrum.backgroundSubtracted).isFalse() // no background yet (cached as "none")
        val sp = h.state.spectrum.latest!!
        // The spectrum list flags a background directly in the database (not through the engine).
        h.store.spectra += app.fieldtick.data.db.SpectrumSnapshot(
            id = 77, startWallMs = 0, endWallMs = 1, realTimeS = sp.durationS.toDouble(), a0 = sp.a0, a1 = sp.a1, a2 = sp.a2,
            counts = sp.counts, deviceSerial = "RC-110-000001", deviceModel = "RC-110", name = "garden", isBackground = true,
        )
        h.store.backgroundChanges.emit(Unit)
        h.advance(100)
        assertThat(h.engine.readSpectrum().isSuccess).isTrue()
        assertThat(h.state.spectrum.backgroundSubtracted).isTrue()

        // …and deleting it takes effect too.
        h.store.spectra.clear()
        h.store.backgroundChanges.emit(Unit)
        h.advance(100)
        assertThat(h.engine.readSpectrum().isSuccess).isTrue()
        assertThat(h.state.spectrum.backgroundSubtracted).isFalse()
    }

    @Test
    fun snapshotSavesTheRequestedSpectrum() = runTest {
        val h = Harness(this)
        h.start()
        h.advance(30_000)
        h.engine.resetSpectrum()
        h.advance(5_000)
        val sinceReset = h.engine.saveSpectrumSnapshot("since reset").getOrThrow()
        val accumulated = h.engine.saveSpectrumSnapshot("accumulated", accumulated = true).getOrThrow()
        val a = h.store.spectra.single { it.id == sinceReset }
        val b = h.store.spectra.single { it.id == accumulated }
        assertThat(b.counts.sum()).isAtLeast(a.counts.sum())
        assertThat(h.state.log.any { "accumulated" in it && "spectrum saved" in it }).isTrue()
    }

    private object TestTexts : EngineTexts by EnglishEngineTexts {
        override fun alarmTitle(level: AlarmLevel) = "T:$level"
        override fun alarmText(alarm: app.fieldtick.alarms.ActiveAlarm) = "X:${alarm.kind}"
        override fun backToNormal() = "NORMAL"
        override fun findNoteFromWatch() = "z hodinek"
    }

    @Test
    fun userVisibleEngineTextsComeFromTheInjectedTexts() = runTest {
        val h = Harness(this, texts = TestTexts)
        h.start()
        h.advance(5_000)
        h.transport.unplugged = true
        h.advance(17_000)
        assertThat(h.notifier.current?.title).isEqualTo("T:CONNECTION_LOST")
        assertThat(h.notifier.current?.text).isEqualTo("X:CONNECTION")
        assertThat(h.watch.alarms.last().text).isEqualTo("X:CONNECTION")
        assertThat(h.state.alarms.active.first().text).isEqualTo("X:CONNECTION")
        h.transport.unplugged = false
        h.advance(45_000)
        assertThat(h.watch.alarms.last().text).isEqualTo("NORMAL")

        h.watch.onAction?.invoke(WatchAction.MARK_FIND)
        h.advance(500)
        assertThat(h.store.finds.last().note).isEqualTo("z hodinek")
    }

    // ---- Watch speaker -------------------------------------------------------------------------------------

    @Test
    fun surveyStartSendsWatchSpeakerSettings() = runTest {
        val settings = AppSettings(watch = app.fieldtick.model.WatchConfig(speaker = app.fieldtick.model.WatchSpeakerMode.ALARMS, speakerChangedAtMs = 7))
        val h = Harness(this, settings)
        h.start()
        h.advance(2_000)
        assertThat(h.watch.settings).isNotEmpty()
        assertThat(h.watch.settings.last().speaker).isEqualTo(app.fieldtick.model.WatchSpeakerMode.ALARMS)
        assertThat(h.watch.settings.last().speakerChangedAtMs).isEqualTo(7)
        h.engine.stopSurvey()
        h.advance(1_000)
    }

    @Test
    fun watchCoverageIsForwardedOnlyWhileTheWatchIsReachable() = runTest {
        val h = Harness(this)
        h.watch.audioReport.value = app.fieldtick.wearbridge.WatchAudioStatus(
            app.fieldtick.model.WatchSpeakerMode.EVERYTHING, ticks = true, readings = true, alarms = true, tts = true,
        )
        h.start()
        h.advance(3_000)
        assertThat(h.audio.coverage).isEqualTo(app.fieldtick.audio.WatchCoverage(ticks = true, readings = true))
        h.watch.reachable = false
        h.watch.frames.clear() // FakeWatch: deliveredRecently needs a delivered frame
        h.advance(2_000)
        h.watch.frames.clear()
        h.advance(1_000)
        assertThat(h.audio.coverage).isEqualTo(app.fieldtick.audio.WatchCoverage.NONE)
        h.engine.stopSurvey()
        h.advance(1_000)
    }

    @Test
    fun framesTellTheWatchWhetherThePhonePlaysInEarbuds() = runTest {
        val h = Harness(this)
        h.start()
        h.advance(2_000)
        h.audio.status.value = h.audio.status.value.copy(outputRoute = "BLUETOOTH")
        h.advance(2_000)
        assertThat(h.watch.frames.last().phoneAudioOnHeadset).isTrue()
        h.audio.status.value = h.audio.status.value.copy(outputRoute = "SPEAKER")
        h.advance(2_000)
        assertThat(h.watch.frames.last().phoneAudioOnHeadset).isFalse()
        h.engine.stopSurvey()
        h.advance(1_000)
    }

    /** Walks east at 1 m/s past a source 2 m to the side at x = 40 m, then stands still until the hotspot has ended. */
    private suspend fun Harness.walkPastSource(finish: Boolean = true) {
        val lat0 = 50.0
        val lon0 = 14.0
        val mPerLon = 111_195.0 * Math.cos(Math.toRadians(lat0))
        for (t in 0..80) {
            val x = t.toDouble()
            val r2 = (x - 40.0) * (x - 40.0) + 4.0
            field.cps = 20.0 + 200.0 / (0.5 + r2)
            location.lastFix.value = GeoFix(clock.nowMs(), clock.elapsedMs(), lat0, lon0 + x / mPerLon, 4f, speedMps = 1f, bearingDeg = 90f)
            advance(1_000)
        }
        if (finish) {
            field.cps = 20.0
            repeat(40) {
                location.lastFix.value = GeoFix(clock.nowMs(), clock.elapsedMs(), lat0, lon0 + 80.0 / mPerLon, 4f)
                advance(1_000)
            }
        }
    }

    @Test
    fun peakLocatorEstimatesWhereTheHotspotWasAndSpeaksItOnce() = runTest {
        val h = Harness(this)
        h.startWithBackground()
        h.engine.enableAudio()
        h.advance(1_000)
        h.walkPastSource()
        val e = h.state.peak.estimate
        assertThat(e).isNotNull()
        // The source is at x = 40 m, 2 m beside the path: the pin is within its own radius of it.
        val mPerLon = 111_195.0 * Math.cos(Math.toRadians(50.0))
        val x = (e!!.lon - 14.0) * mPerLon
        assertThat(x).isWithin(12.0).of(40.0)
        assertThat(e.radiusM).isAtMost(12.0)
        // Said once per estimate, and it says the peak is behind the walker (who stopped past it).
        val spoken = h.audio.guidance.filterIsInstance<app.fieldtick.audio.speech.GuidanceSpeech.PeakLocated>()
        val estimates = h.state.log.count { it.contains("peak estimated") }
        assertThat(estimates).isAtLeast(1)
        assertThat(spoken).hasSize(estimates)
        assertThat(spoken.all { it.turn == app.fieldtick.audio.speech.GuideTurn.BEHIND }).isTrue()
        // The estimate is kept with the session (an event, no schema change) for playback.
        assertThat(h.store.recorders.flatMap { r -> r.events }.map { it.first }).contains("peak_estimate")
        h.engine.stopSurvey()
        h.advance(1_000)
    }

    @Test
    fun peakLocatorStaysSilentWhenMutedAndMarksTheFindAtTheEstimate() = runTest {
        val h = Harness(this)
        h.startWithBackground()
        h.engine.enableAudio()
        h.engine.setMuted(true)
        h.advance(1_000)
        h.walkPastSource()
        val e = h.state.peak.estimate
        assertThat(e).isNotNull()
        assertThat(h.audio.guidance).isEmpty()
        val id = h.engine.markPeakFind()
        assertThat(id).isNotNull()
        val find = h.store.finds.first { it.id == id }
        assertThat(find.lat).isWithin(1e-9).of(e!!.lat)
        assertThat(find.lon).isWithin(1e-9).of(e.lon)
        assertThat(find.accuracyM).isWithin(1e-3f).of(e.radiusM.toFloat())
        // The estimate is spent once it became a find.
        assertThat(h.state.peak.estimate).isNull()
        assertThat(h.state.peak.markedFindId).isEqualTo(id)
        h.engine.stopSurvey()
        h.advance(1_000)
    }

    @Test
    fun peakLocatorUnavailable_estimatesNothing_cannotPinpoint_andEndsARunningPinpoint() = runTest {
        val off = Harness(this, settings = AppSettings(alarm = AppSettings().alarm.copy(peakLocatorAvailable = false)))
        off.startWithBackground()
        off.walkPastSource()
        assertThat(off.state.peak.available).isFalse()
        assertThat(off.state.peak.enabled).isFalse()
        assertThat(off.state.peak.estimate).isNull()
        off.engine.startPinpoint()
        off.advance(1_000)
        assertThat(off.state.peak.pinpointActive).isFalse()
        off.engine.stopSurvey()
        off.advance(1_000)

        val h = Harness(this)
        h.startWithBackground()
        h.walkPastSource()
        h.engine.startPinpoint()
        h.advance(2_000)
        assertThat(h.state.peak.pinpointActive).isTrue()
        h.store.settings.value = h.store.settings.value.let { it.copy(alarm = it.alarm.copy(peakLocatorAvailable = false)) }
        h.advance(2_500)
        assertThat(h.state.peak.pinpointActive).isFalse()
        assertThat(h.state.peak.estimate).isNull()
        assertThat(h.state.peak.available).isFalse()
        assertThat(h.watch.pinpoints.last().active).isFalse()
        h.engine.stopSurvey()
        h.advance(1_000)
    }

    @Test
    fun peakLocatorOffEstimatesNothing_andPinpointRunsAgainstTheEpisodePeak() = runTest {
        val off = Harness(this, settings = AppSettings(alarm = AppSettings().alarm.copy(peakLocatorEnabled = false)))
        off.startWithBackground()
        off.walkPastSource()
        assertThat(off.state.peak.enabled).isFalse()
        assertThat(off.state.peak.estimate).isNull()
        off.engine.stopSurvey()
        off.advance(1_000)

        val h = Harness(this)
        h.startWithBackground()
        h.walkPastSource()
        assertThat(h.state.peak.estimate).isNotNull()
        h.engine.startPinpoint()
        h.advance(500)
        h.field.cps = 20.0 + 100.0
        h.advance(5_000)
        val st = h.state.peak
        assertThat(st.pinpointActive).isTrue()
        assertThat(st.pinpoint).isNotNull()
        assertThat(st.pinpoint!!.percent).isGreaterThan(0)
        // While pinpointing, the audio pitch follows the share of the peak instead of the anomaly intensity.
        assertThat(h.audio.readings.last().intensity).isAtLeast(0.0)
        // The watch gets the pinpoint state about once a second while it runs, and a final inactive message.
        assertThat(h.watch.pinpoints.any { it.active && !it.waiting }).isTrue()
        h.engine.stopPinpoint()
        h.advance(2_500)
        assertThat(h.state.peak.pinpointActive).isFalse()
        assertThat(h.watch.pinpoints.last().active).isFalse()
        // The watch can leave the mode as well.
        h.engine.startPinpoint()
        h.advance(1_000)
        assertThat(h.state.peak.pinpointActive).isTrue()
        h.watch.onAction!!.invoke(WatchAction.EXIT_PINPOINT)
        h.advance(500)
        assertThat(h.state.peak.pinpointActive).isFalse()
        h.engine.stopSurvey()
        h.advance(1_000)
    }
}

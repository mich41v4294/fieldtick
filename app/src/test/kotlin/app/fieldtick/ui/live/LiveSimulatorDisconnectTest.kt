package app.fieldtick.ui.live

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.engine.FakeAudio
import app.fieldtick.engine.FakeBattery
import app.fieldtick.engine.FakeLocation
import app.fieldtick.engine.FakeNotifier
import app.fieldtick.engine.FakeStore
import app.fieldtick.engine.FakeWatch
import app.fieldtick.engine.PausableTransport
import app.fieldtick.engine.SurveyClock
import app.fieldtick.engine.SurveyEngine
import app.fieldtick.engine.testDrivers
import app.fieldtick.live.BackgroundPhase
import app.fieldtick.live.LiveVisuals
import app.fieldtick.live.LiveVisuals.HeroMode
import app.fieldtick.model.LinkState
import app.fieldtick.model.TransportKind
import app.fieldtick.protocol.sim.SimulatedRadiacode
import app.fieldtick.session.DeviceSession
import app.fieldtick.session.Target
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
 * Regression: disconnecting the simulator survey must leave the Live screen with the standard
 * disconnected look (no SIMULATOR badge, no chart, no device label), even though the engine keeps the
 * session's target, device and chart history after a stop for the Detector and Settings screens.
 * Same harness as [app.fieldtick.engine.SurveyEngineTest]: the real [DeviceSession] and engine talking
 * to the byte-level simulator, in virtual time.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class LiveSimulatorDisconnectTest {

    private inner class Harness(val ts: TestScope) {
        val clock = object : SurveyClock {
            override fun elapsedMs() = 5_000_000L + ts.testScheduler.currentTime
            override fun wallMs() = 1_766_000_000_000L + ts.testScheduler.currentTime
        }
        val sim = SimulatedRadiacode({ 20.0 }, clockMs = { clock.wallMs() }, random = Random(7))
        val transport = PausableTransport(sim)
        val session = DeviceSession(
            ApplicationProvider.getApplicationContext(), ts.backgroundScope, clock,
            drivers = testDrivers(), simulatorTransport = { transport }, captureDir = { null },
        )
        val store = FakeStore()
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

        fun start() {
            engine.startSurvey(Target.Simulator, userVisible = true)
            ts.runCurrent()
        }

        fun stop() {
            engine.stopSurvey()
            advance(5_000)
        }

        fun advance(ms: Long) {
            ts.advanceTimeBy(ms)
            ts.runCurrent()
        }

        /** Maps the engine state exactly the way the Live screen does. */
        fun live() = LiveMapping.map(
            state,
            LiveExtras(nowWallMs = clock.wallMs(), nowElapsedMs = clock.elapsedMs()),
            LiveFixtures.Strings,
        )
    }

    @Test
    fun stoppingTheSimulatorSurveyLeavesTheStandardDisconnectedLiveScreen() = runTest {
        val h = Harness(this)
        h.start()
        h.advance(10_000)
        assertThat(h.state.isRunning).isTrue()
        assertThat(h.state.link.state).isEqualTo(LinkState.CONNECTED)
        assertThat(h.state.reading).isNotNull()
        assertThat(h.state.history).isNotEmpty()

        // While the survey runs, the Live screen shows the simulator UI.
        val running = h.live()
        assertThat(running.link.simulator).isTrue()
        assertThat(running.link.deviceName).isNotNull()
        assertThat(running.link.transport).isEqualTo(TransportKind.SIMULATOR)
        assertThat(running.reading).isNotNull()
        assertThat(running.chart.history).isNotEmpty()

        // Disconnect ("Stop survey" on Live, the notification or the simulator switch): the engine
        // deliberately keeps the session's target, device and history for the other screens …
        h.stop()
        assertThat(h.state.isRunning).isFalse()
        assertThat(h.state.target).isEqualTo(Target.Simulator)
        assertThat(h.state.device).isNotNull()
        assertThat(h.state.history).isNotEmpty()

        // … but the Live screen must fall back to the standard disconnected look.
        val stopped = h.live()
        assertThat(stopped.surveying).isFalse()
        assertThat(LiveVisuals.heroMode(stopped)).isEqualTo(HeroMode.DISCONNECTED)
        assertThat(stopped.link.simulator).isFalse()
        assertThat(stopped.link.deviceName).isNull()
        assertThat(stopped.link.transport).isNull()
        assertThat(stopped.reading).isNull()
        assertThat(stopped.chart.history).isEmpty()
        assertThat(stopped.background.phase).isEqualTo(BackgroundPhase.NOT_SET)

        // Reconnect and disconnect again: the simulator UI returns while the survey runs and is
        // cleared again on every stop.
        repeat(2) {
            h.start()
            h.advance(10_000)
            val again = h.live()
            assertThat(again.link.simulator).isTrue()
            assertThat(again.chart.history).isNotEmpty()

            h.stop()
            val reStopped = h.live()
            assertThat(LiveVisuals.heroMode(reStopped)).isEqualTo(HeroMode.DISCONNECTED)
            assertThat(reStopped.link.simulator).isFalse()
            assertThat(reStopped.link.deviceName).isNull()
            assertThat(reStopped.chart.history).isEmpty()
        }
    }
}
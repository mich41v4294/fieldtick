package app.fieldtick.session

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.detector.BaseDetectorConnection
import app.fieldtick.detector.Capabilities
import app.fieldtick.detector.Capability
import app.fieldtick.detector.DetectorCommand
import app.fieldtick.detector.DetectorConnection
import app.fieldtick.detector.DetectorEvent
import app.fieldtick.detector.DetectorIdentity
import app.fieldtick.detector.DetectorLinkLostException
import app.fieldtick.detector.DetectorProfile
import app.fieldtick.detector.DetectorTransport
import app.fieldtick.detector.DriverEnvironment
import app.fieldtick.detector.DriverRegistry
import app.fieldtick.detector.HandshakeResult
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.SimulatedDetectorDriver
import app.fieldtick.detector.UsbId
import app.fieldtick.detector.testkit.LoopbackStreamTransport
import app.fieldtick.detector.testkit.SimulatedStreamPeer
import app.fieldtick.detector.testkit.StreamPeerLink
import app.fieldtick.engine.SurveyClock
import app.fieldtick.model.LinkState
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The session log must tell a data gap on a live link (the app's NO DATA watchdog) apart from a real link loss,
 * and time both, so one exported log answers "did the detector really disconnect?". Virtual time.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class DeviceSessionLinkDiagnosticsTest {

    private sealed interface Step {
        data object Reading : Step
        data class Drop(val reason: String) : Step
        /** A reading the detector recorded itself at [elapsedMs] and replays now. */
        data class Backfill(val elapsedMs: Long) : Step
    }

    /** A detector whose readings and link drops the test scripts through [steps]. */
    private class ScriptedDriver(private val steps: Channel<Step>, private val clock: () -> Long) : SimulatedDetectorDriver {
        override val id = "scripted"
        override val displayName = "Scripted"
        override val vendor = "Test"
        override val sensorKind = app.fieldtick.detector.DetectorSensorKind.UNKNOWN
        override val links = listOf(LinkProfile.UsbSerial("test", listOf(UsbId(1, 2, UsbId.CLASS_VENDOR)), 115_200))
        var connections = 0
        override fun newSimulatorTransport(scope: CoroutineScope): DetectorTransport = error("injected")
        override fun create(transport: DetectorTransport, env: DriverEnvironment): DetectorConnection {
            connections++
            return object : BaseDetectorConnection(id, env) {
                override suspend fun doHandshake() = HandshakeResult(
                    DetectorIdentity(id, vendor, "M", "S1", emptyList(), storageKey = "$id:S1", simulated = true),
                    Capabilities(setOf(Capability.LIVE_COUNT_RATE), 1_000),
                    DetectorProfile(10.0),
                )

                override fun events(): Flow<DetectorEvent> = flow {
                    for (s in steps) when (s) {
                        Step.Reading -> emit(DetectorEvent.Reading(clock(), 1_798_027_200_000L + clock(), cps = 5.0))
                        is Step.Drop -> throw DetectorLinkLostException(s.reason)
                        is Step.Backfill -> emit(DetectorEvent.Reading(s.elapsedMs, 1_798_027_200_000L - 1_000_000L + s.elapsedMs, cps = 7.0, backfilled = true))
                    }
                }

                override suspend fun <R> perform(command: DetectorCommand<R>): R = error("unused")
            }
        }
    }

    private fun TestScope.clock() = object : SurveyClock {
        override fun elapsedMs() = 1_000_000L + testScheduler.currentTime
        override fun wallMs() = 1_798_027_200_000L + testScheduler.currentTime
    }

    private fun TestScope.advance(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    @Test
    fun aDataGapOnALiveLinkAndARealLinkLossAreLoggedDifferently() = runTest {
        val steps = Channel<Step>(Channel.UNLIMITED)
        val c = clock()
        val driver = ScriptedDriver(steps) { c.elapsedMs() }
        val peer = object : SimulatedStreamPeer { override fun attach(link: StreamPeerLink) = Unit }
        val session = DeviceSession(
            ApplicationProvider.getApplicationContext(), backgroundScope, c,
            drivers = DriverRegistry(listOf(driver)),
            simulatorTransport = { LoopbackStreamTransport(driver.links.first(), peer) },
            captureDir = { null },
        )
        session.start(Target.DriverSimulator(driver.id))
        runCurrent()
        steps.send(Step.Reading)
        advance(100)
        assertThat(session.state.value.link).isEqualTo(LinkState.CONNECTED)

        // 7 s without a reading on a link that stays up: NO DATA, logged as the watchdog with the link still up.
        advance(7_000)
        assertThat(session.state.value.link).isEqualTo(LinkState.NO_DATA)
        assertThat(session.log.value.any { "showing NO DATA (link still up)" in it }).isTrue()
        steps.send(Step.Reading)
        advance(100)
        assertThat(session.state.value.link).isEqualTo(LinkState.CONNECTED)
        assertThat(session.log.value.any { "data resumed after" in it }).isTrue()
        assertThat(session.log.value.none { "link lost" in it }).isTrue()

        // A real drop: logged as such, with how long the link had been up; the reconnect is timed too.
        steps.send(Step.Drop("GATT disconnected (status 8)"))
        advance(100)
        assertThat(session.log.value.any { "link lost after" in it && "(the link dropped)" in it }).isTrue()
        advance(1_500)
        assertThat(driver.connections).isEqualTo(2)
        assertThat(session.state.value.link).isEqualTo(LinkState.CONNECTED)
        assertThat(session.log.value.any { it.contains(Regex("reconnected \\d+\\.\\d s after the link was lost")) }).isTrue()
        session.stop()
        runCurrent()
    }

    @Test
    fun aKickSpentWhileConnectingDoesNotSkipTheBackoffAfterALaterLoss() = runTest {
        val steps = Channel<Step>(Channel.UNLIMITED)
        val c = clock()
        val driver = ScriptedDriver(steps) { c.elapsedMs() }
        val peer = object : SimulatedStreamPeer { override fun attach(link: StreamPeerLink) = Unit }
        val session = DeviceSession(
            ApplicationProvider.getApplicationContext(), backgroundScope, c,
            drivers = DriverRegistry(listOf(driver)),
            simulatorTransport = { LoopbackStreamTransport(driver.links.first(), peer) },
            captureDir = { null },
        )
        session.start(Target.DriverSimulator(driver.id))
        session.kick() // e.g. CompanionDeviceManager "detector in range" while the connect is under way
        runCurrent()
        steps.send(Step.Reading)
        advance(100)
        assertThat(driver.connections).isEqualTo(1)
        steps.send(Step.Drop("link lost"))
        advance(100)
        assertThat(driver.connections).isEqualTo(1) // backing off, not retrying on a stale kick
        advance(1_000)
        assertThat(driver.connections).isEqualTo(2)
        session.stop()
        runCurrent()
    }

    @Test
    fun replayedHistoryIsDeliveredOnlyForTheGapItClosesAndNeverAsLiveData() = runTest {
        val steps = Channel<Step>(Channel.UNLIMITED)
        val c = clock()
        val driver = ScriptedDriver(steps) { c.elapsedMs() }
        val peer = object : SimulatedStreamPeer { override fun attach(link: StreamPeerLink) = Unit }
        val session = DeviceSession(
            ApplicationProvider.getApplicationContext(), backgroundScope, c,
            drivers = DriverRegistry(listOf(driver)),
            simulatorTransport = { LoopbackStreamTransport(driver.links.first(), peer) },
            captureDir = { null },
        )
        val backfill = mutableListOf<Long>()
        val live = mutableListOf<Long>()
        session.addObserver { u ->
            when (u) {
                is DeviceUpdate.Backfill -> u.samples.forEach { backfill += it.elapsedMs }
                is DeviceUpdate.Samples -> u.samples.forEach { live += it.elapsedMs }
                else -> Unit
            }
        }
        session.start(Target.DriverSimulator(driver.id))
        runCurrent()
        // First connection of the session: whatever the detector kept before it belongs to no gap of this survey.
        steps.send(Step.Backfill(c.elapsedMs() - 5_000))
        steps.send(Step.Reading)
        advance(100)
        val lastLive = live.single()
        assertThat(backfill).isEmpty()

        steps.send(Step.Drop("GATT disconnected (status 8)"))
        advance(1_500) // reconnected after the 1 s backoff
        assertThat(driver.connections).isEqualTo(2)
        val reconnectedAt = c.elapsedMs()
        val dataAgeBefore = session.state.value.lastDataElapsed
        steps.send(Step.Backfill(lastLive - 50)) // before the gap: already recorded live
        steps.send(Step.Backfill(lastLive + 400)) // in the gap
        steps.send(Step.Backfill(lastLive + 400)) // duplicate
        steps.send(Step.Backfill(lastLive + 900)) // in the gap
        steps.send(Step.Backfill(reconnectedAt + 10)) // after the reconnect: not history of this gap
        advance(10)
        assertThat(backfill).containsExactly(lastLive + 400, lastLive + 900).inOrder()
        // Past data never counts as fresh: the watchdog's clock and the live stream are untouched.
        assertThat(session.state.value.lastDataElapsed).isEqualTo(dataAgeBefore)
        assertThat(live).containsExactly(lastLive)
        steps.send(Step.Reading)
        advance(10)
        assertThat(live).hasSize(2)
        assertThat(session.log.value.any { "backfilled 2 reading(s)" in it && "3 outside the gap" in it }).isTrue()
        session.stop()
        runCurrent()
    }
}

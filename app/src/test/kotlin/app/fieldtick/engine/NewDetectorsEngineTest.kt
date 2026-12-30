package app.fieldtick.engine

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.detector.DetectorConnection
import app.fieldtick.detector.DetectorDriver
import app.fieldtick.detector.DetectorTransport
import app.fieldtick.detector.DriverEnvironment
import app.fieldtick.detector.DriverRegistry
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.LoopbackGattTransport
import app.fieldtick.detector.SimulatedDetectorDriver
import app.fieldtick.detector.bgeigie.BGeigieDriver
import app.fieldtick.detector.bgeigie.FakeBGeigie
import app.fieldtick.detector.kc761.FakeKc761
import app.fieldtick.detector.kc761.Kc761Driver
import app.fieldtick.model.Clock
import app.fieldtick.model.GeoFix
import app.fieldtick.model.LinkState
import app.fieldtick.session.DeviceSession
import app.fieldtick.session.LinkProblem
import app.fieldtick.session.Target
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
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

/** A real driver behind a loopback "simulator" link, so the engine tests can run the WP-A drivers end to end. */
private class LoopbackDriver(
    private val real: DetectorDriver,
    override val id: String,
    private val transport: (CoroutineScope) -> DetectorTransport,
) : SimulatedDetectorDriver {
    var transports = 0
        private set
    override val displayName = real.displayName
    override val vendor = real.vendor
    override val sensorKind = real.sensorKind
    override val links = real.links
    override val matcher = real.matcher
    override fun create(transport: DetectorTransport, env: DriverEnvironment): DetectorConnection = real.create(transport, env)
    override fun newSimulatorTransport(scope: CoroutineScope): DetectorTransport = transport(scope).also { transports++ }
}

/** KC761 MTU floor and bGeigie device GPS through the real session + engine (Robolectric, virtual time). */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class NewDetectorsEngineTest {

    private inner class H(val ts: TestScope, driver: LoopbackDriver) {
        val clock = object : Clock {
            override fun elapsedMs() = 5_000_000L + ts.testScheduler.currentTime
            override fun nowMs() = 1_766_000_000_000L + ts.testScheduler.currentTime
        }
        val session = DeviceSession(
            ApplicationProvider.getApplicationContext(), ts.backgroundScope, clock, drivers = DriverRegistry(listOf(driver)), captureDir = { null },
        )
        val store = FakeStore()
        val location = FakeLocation()
        val dispatcher = StandardTestDispatcher(ts.testScheduler)
        val engine = SurveyEngine(
            session, store, FakeAudio(), FakeWatch(), FakeNotifier(), location, FakeBattery(), clock, ts.backgroundScope,
            dispatcher = dispatcher, computeDispatcher = dispatcher,
        )
        val state get() = engine.state.value

        fun start(id: String) {
            engine.startSurvey(Target.DriverSimulator(id), userVisible = true)
            ts.runCurrent()
        }

        fun advance(ms: Long) {
            ts.advanceTimeBy(ms)
            ts.runCurrent()
        }
    }

    @Test
    fun kc761OnAPhoneWithASmallMtuReportsWhyAndDoesNotHammerTheLink() = runTest {
        // The phone's stack only negotiated 23: the KC761 would never answer.
        val driver = LoopbackDriver(Kc761Driver(), "kc761-loop") { scope ->
            LoopbackGattTransport((Kc761Driver().links.first() as LinkProfile.BleGatt).gatt, FakeKc761(scope), mtu = 23)
        }
        val h = H(this, driver)
        h.start("kc761-loop")
        h.advance(5_000)
        assertThat(h.state.link.state).isNotEqualTo(LinkState.CONNECTED)
        assertThat(h.state.link.problem).isEqualTo(LinkProblem.MtuTooSmall("KC761", 185, 23))
        // Retrying can't help on this phone: one attempt per minute, not the fast backoff.
        h.advance(50_000)
        assertThat(driver.transports).isEqualTo(1)
        h.engine.stopSurvey(); runCurrent()
    }

    @Test
    fun kc761WithALargeMtuConnects() = runTest {
        val driver = LoopbackDriver(Kc761Driver(), "kc761-loop") { scope ->
            LoopbackGattTransport((Kc761Driver().links.first() as LinkProfile.BleGatt).gatt, FakeKc761(scope), mtu = 247)
        }
        val h = H(this, driver)
        h.start("kc761-loop")
        h.advance(10_000)
        assertThat(h.state.link.state).isEqualTo(LinkState.CONNECTED)
        assertThat(h.state.link.problem).isNull()
        assertThat(h.state.reading).isNotNull()
        h.engine.stopSurvey(); runCurrent()
    }

    @Test
    fun bGeigieGpsIsUsedWhenThePhoneHasNoFixOrAWorseOne() = runTest {
        val driver = LoopbackDriver(BGeigieDriver(), "bgeigie-loop") { scope ->
            LoopbackGattTransport((BGeigieDriver().links.first() as LinkProfile.BleGatt).gatt, FakeBGeigie(scope), mtu = 23, peerName = "bGeigieBLE")
        }
        val h = H(this, driver)
        h.start("bgeigie-loop")
        h.advance(30_000)
        assertThat(h.state.link.state).isEqualTo(LinkState.CONNECTED)
        // No phone fix: track points and finds take the detector's GPS, and the UI is told so.
        assertThat(h.state.gps.fromDetector).isTrue()
        val rec = h.store.recorders.single()
        val (_, fix) = rec.samples.last()
        assertThat(fix!!.lat).isWithin(1e-3).of(50.0755)
        assertThat(fix.lon).isWithin(1e-3).of(14.4378)
        val id = h.engine.markFind("bgeigie")!!
        assertThat(h.store.finds.single { it.id == id }.lat!!).isWithin(1e-3).of(50.0755)

        // A fresh, accurate phone fix wins again.
        h.location.lastFix.value = GeoFix(h.clock.nowMs(), h.clock.elapsedMs(), 49.1951, 16.6068, 4f)
        h.advance(5_000)
        assertThat(h.state.gps.fromDetector).isFalse()
        val id2 = h.engine.markFind("phone")!!
        assertThat(h.store.finds.single { it.id == id2 }.lat).isEqualTo(49.1951)

        // The phone fix goes stale (> 30 s): the detector's takes over.
        h.advance(40_000)
        assertThat(h.state.gps.fromDetector).isTrue()
        h.engine.stopSurvey(); runCurrent()
    }
}

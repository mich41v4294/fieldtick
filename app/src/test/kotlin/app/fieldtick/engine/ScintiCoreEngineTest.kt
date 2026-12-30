package app.fieldtick.engine

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.detector.Capability
import app.fieldtick.detector.DriverRegistry
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.LoopbackGattTransport
import app.fieldtick.detector.scinticore.ScintiCoreCommon
import app.fieldtick.detector.scinticore.ScintiCoreSimulatorDriver
import app.fieldtick.detector.scinticore.ScintiCoreWimSimulator
import app.fieldtick.model.Clock
import app.fieldtick.model.LinkState
import app.fieldtick.session.DeviceSession
import app.fieldtick.session.Target
import app.fieldtick.signal.BackgroundSource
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
 * End-to-end tests of the ScintiCore simulator through the real [DeviceSession] + [SurveyEngine]
 * (Robolectric, virtual time): connect/handshake identity and capabilities, 1 Hz readings with the
 * device's own dose rate, the battery + polled-HW_STATS temperature cadence, spectrum read/clear,
 * background capture keyed by the simulator's storage key, and the graceful power-off (the WIM's
 * ~3 s link drop must end the survey as a success, not as a link loss with reconnects).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class ScintiCoreEngineTest {

    private inner class H(val ts: TestScope, cps: Double = 40.0, temp: Double = 22.4) {
        val clock = object : Clock {
            override fun elapsedMs() = 5_000_000L + ts.testScheduler.currentTime
            override fun nowMs() = 1_766_000_000_000L + ts.testScheduler.currentTime
        }

        /** The simulated WIM handed out by the transport factory (set on the first connect). */
        lateinit var sim: ScintiCoreWimSimulator

        val session = DeviceSession(
            ApplicationProvider.getApplicationContext(), ts.backgroundScope, clock,
            drivers = DriverRegistry(listOf(ScintiCoreSimulatorDriver())),
            simulatorTransport = { driver ->
                LoopbackGattTransport(
                    (driver.links.first() as LinkProfile.BleGatt).gatt,
                    ScintiCoreWimSimulator(ts.backgroundScope, cps, Random(7)).also { it.temperatureC = temp; sim = it },
                    mtu = 512,
                    peerAddress = "SC-000042",
                )
            },
            captureDir = { null },
        )
        val store = FakeStore()
        val location = FakeLocation()
        val dispatcher = StandardTestDispatcher(ts.testScheduler)
        val engine = SurveyEngine(
            session, store, FakeAudio(), FakeWatch(), FakeNotifier(), location, FakeBattery(), clock, ts.backgroundScope,
            dispatcher = dispatcher, computeDispatcher = dispatcher,
        )
        val state get() = engine.state.value

        fun start() {
            engine.startSurvey(Target.DriverSimulator(ScintiCoreSimulatorDriver.ID), userVisible = true)
            ts.runCurrent()
        }

        fun advance(ms: Long) {
            ts.advanceTimeBy(ms)
            ts.runCurrent()
        }
    }

    @Test
    fun connectsStreamsReadingsAndPollsBatteryAndTemperature() = runTest {
        val h = H(this, temp = 25.0)
        h.start()
        h.advance(3_000)
        assertThat(h.state.link.state).isEqualTo(LinkState.CONNECTED)
        val dev = h.state.device!!
        assertThat(dev.model).isEqualTo("ScintiCore V1")
        assertThat(dev.serial).isEqualTo("SC-000042")
        assertThat(dev.driverId).isEqualTo(ScintiCoreSimulatorDriver.ID)
        assertThat(dev.storageKey).isEqualTo("scinticore-sim:SC-000042")
        assertThat(dev.simulated).isTrue()
        assertThat(dev.cpsPerMicroSvH).isEqualTo(ScintiCoreCommon.CPS_PER_MICRO_SV_H)

        // 1 Hz readings carrying the device's own dose rate (cps / the profile's sensitivity).
        val r = h.state.reading!!
        assertThat(r.cps).isNotNull()
        assertThat(r.cps!!).isAtLeast(0.0)
        assertThat(r.doseRateMicroSvH!!).isWithin(1e-6).of(r.cps!! / ScintiCoreCommon.CPS_PER_MICRO_SV_H)

        // Battery and temperature reach the UI state: battery from telemetry, temperature from the
        // polled READ-only HW_STATS characteristic, both on the ~10 s status cadence.
        h.advance(9_000) // t = 12 s: past the first 10 s status cycle
        assertThat(h.state.device!!.batteryPct).isEqualTo(83)
        assertThat(h.state.device!!.temperatureC).isWithin(1e-6).of(25.0)
        h.engine.stopSurvey()
        runCurrent()
    }

    @Test
    fun capabilitiesGateTheUiHonestly() = runTest {
        val h = H(this)
        h.start()
        h.advance(2_000)
        val dev = h.state.device!!
        // Advertised and exercisable on this device…
        assertThat(dev.has(Capability.TEMPERATURE)).isTrue() // HW_STATS readable on the simulated WIM
        assertThat(dev.has(Capability.BATTERY)).isTrue()
        assertThat(dev.has(Capability.SPECTRUM)).isTrue()
        assertThat(dev.has(Capability.SPECTRUM_RESET)).isTrue()
        assertThat(dev.has(Capability.POWER_OFF)).isTrue()
        // Pulse events only when the WIM's BLE click stream is already on: it boots off (ble_clicks_enabled is
        // RAM-only) and the driver no longer switches it on at handshake (that rewrote WIM flash on every connect).
        assertThat(dev.has(Capability.PULSE_EVENTS)).isFalse()
        // …and never more: the WIM stack does not forward buzzer/vibrator to the DPU (known issue).
        assertThat(dev.has(Capability.VIBRATION_CONTROL)).isFalse()
        assertThat(dev.has(Capability.LOCATOR_BEEP)).isFalse()
        h.engine.stopSurvey()
        runCurrent()
    }

    @Test
    fun spectrumReadResetAndBackgroundCaptureUseTheSimulatorStorageKey() = runTest {
        val h = H(this)
        h.start()
        h.advance(3_000)

        // Full 4096-channel spectrum from the warmed WIM cache, Cs-137 peak at channel 662.
        val sp = h.engine.readSpectrum(false).getOrThrow()
        assertThat(sp.channels).isEqualTo(4096)
        assertThat(sp.counts[662]).isGreaterThan(0L)
        assertThat(sp.a0).isEqualTo(0.0) // default linear calibration [offset, mult]
        assertThat(sp.a1).isWithin(1e-6).of(1.0)
        assertThat(h.state.spectrum.latest).isNotNull()
        assertThat(h.state.spectrum.busy).isFalse()

        // Reset: the clear command reaches the simulated WIM.
        h.engine.resetSpectrum().getOrThrow()
        assertThat(h.sim.clearCount).isEqualTo(1)

        // Background capture is stored under the simulator's storage key, never a bare serial.
        h.engine.captureBackground()
        h.advance(65_000)
        assertThat(h.state.background.source).isEqualTo(BackgroundSource.CAPTURED)
        assertThat(h.store.backgrounds.keys).containsExactly("scinticore-sim:SC-000042")
        h.engine.stopSurvey()
        runCurrent()
    }

    @Test
    fun powerOffEndsTheSurveyWithoutANoDataReconnect() = runTest {
        val h = H(this)
        h.start()
        h.advance(3_000)
        val r = h.engine.powerOffDetector()
        assertThat(r.isSuccess).isTrue()
        assertThat(r.getOrThrow().acknowledged).isTrue()
        assertThat(h.state.detectorPoweredOff).isTrue()

        // The WIM shows a ~3 s countdown, then cuts battery power: that link drop is the success
        // signal — the session ends the survey instead of raising a link loss and reconnecting.
        h.advance(6_000)
        assertThat(h.state.isRunning).isFalse()
        assertThat(h.state.link.state).isEqualTo(LinkState.DISCONNECTED)

        // No fresh transport/simulator afterwards: the power-off is terminal.
        val stopped = h.sim
        h.advance(10_000)
        assertThat(h.sim).isSameInstanceAs(stopped)
        assertThat(h.state.detectorPoweredOff).isTrue()
    }
}
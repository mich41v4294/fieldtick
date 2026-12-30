package app.fieldtick.engine

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.detector.Capability
import app.fieldtick.detector.DetectorCommand
import app.fieldtick.detector.DriverRegistry
import app.fieldtick.detector.UnsupportedCapabilityException
import app.fieldtick.detector.radiacode.RadiacodeDriver
import app.fieldtick.detector.radiacode.SimulatorDriver
import app.fieldtick.detector.scinticore.ScintiCoreDriver
import app.fieldtick.model.Clock
import app.fieldtick.model.LinkState
import app.fieldtick.protocol.sim.SimulatedRadiacode
import app.fieldtick.session.DeviceSession
import app.fieldtick.session.Target
import app.fieldtick.settings.ScanUiState
import app.fieldtick.signal.RockFlag
import app.fieldtick.signal.RockProtocolSetup
import app.fieldtick.ui.device.mapDeviceUiState
import app.fieldtick.ui.records.SpectrumViewModel
import app.fieldtick.ui.connect.TextResolver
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

/**
 * A count-only push detector ([CountOnlyTestDriver]: no DOSE_RATE, no SPECTRUM, no device alarms)
 * through the real [DeviceSession] and [SurveyEngine]: dose rate derived and flagged, spectrum paths
 * skipped and refused without touching the link, controls hidden.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class CapabilityGatingTest {

    private inner class H(val ts: TestScope) {
        val clock = object : Clock {
            override fun elapsedMs() = 5_000_000L + ts.testScheduler.currentTime
            override fun nowMs() = 1_766_000_000_000L + ts.testScheduler.currentTime
        }
        val drivers = DriverRegistry(listOf(
            RadiacodeDriver(), ScintiCoreDriver(),
            SimulatorDriver { SimulatedRadiacode(clockMs = { clock.nowMs() }) }, CountOnlyTestDriver(),
        ))
        val session = DeviceSession(ApplicationProvider.getApplicationContext(), ts.backgroundScope, clock, drivers = drivers, captureDir = { null })
        val store = FakeStore()
        val audio = FakeAudio()
        val watch = FakeWatch()
        val dispatcher = StandardTestDispatcher(ts.testScheduler)
        val engine = SurveyEngine(
            session, store, audio, watch, FakeNotifier(), FakeLocation(), FakeBattery(), clock, ts.backgroundScope,
            dispatcher = dispatcher, computeDispatcher = dispatcher,
        )
        val state get() = engine.state.value

        fun start() {
            engine.startSurvey(Target.DriverSimulator(CountOnlyTestDriver().id), userVisible = true)
            ts.runCurrent()
        }

        fun advance(ms: Long) {
            ts.advanceTimeBy(ms)
            ts.runCurrent()
        }
    }

    @Test
    fun countOnlyDetectorGetsADerivedFlaggedDoseRate() = runTest {
        val h = H(this)
        h.start()
        h.advance(15_000)
        assertThat(h.state.link.state).isEqualTo(LinkState.CONNECTED)
        val d = h.state.device!!
        assertThat(d.driverId).isEqualTo(CountOnlyTestDriver().id)
        assertThat(d.storageKey).isEqualTo("count-only-test:TEST-0001")
        assertThat(d.simulated).isTrue()
        assertThat(d.doseRateDerived).isTrue()
        assertThat(d.has(Capability.DOSE_RATE)).isFalse()
        val r = h.state.reading!!
        // CountOnlyTestDriver pushes 40..42 cps; the test profile says 50 cps per µSv/h.
        assertThat(r.cps).isWithin(15.0).of(40.0)
        assertThat(r.doseRateMicroSvH).isWithin(1e-9).of(r.cps / d.cpsPerMicroSvH)
        assertThat(r.cpsErrPct.isFinite()).isTrue()
        assertThat(h.watch.frames.last().doseRateMicroSvH.isNaN()).isFalse()
        assertThat(h.state.sessionDoseMicroSv).isGreaterThan(0.0)
        // Backgrounds are keyed by the storage key, never the bare serial (no clash with a RadiaCode "TEST-0001").
        h.engine.captureBackground()
        h.advance(65_000)
        assertThat(h.store.backgrounds.keys).containsExactly("count-only-test:TEST-0001")
    }

    @Test
    fun noSpectrumCapabilityHidesAndSkipsEverySpectrumPath() = runTest {
        val h = H(this)
        h.start()
        h.advance(15_000)
        val writes = h.state.log.size
        // Refused without touching the link.
        val read = h.engine.readSpectrum()
        assertThat(read.exceptionOrNull()).isInstanceOf(UnsupportedCapabilityException::class.java)
        assertThat(h.engine.resetSpectrum().exceptionOrNull()).isInstanceOf(UnsupportedCapabilityException::class.java)
        assertThat(h.engine.saveSpectrumSnapshot("x").isFailure).isTrue()
        assertThat(h.engine.writeDeviceAlarms().isFailure).isTrue()
        assertThat(h.engine.setDeviceDisplay(brightness = 3).exceptionOrNull()).isInstanceOf(UnsupportedCapabilityException::class.java)
        assertThat(h.engine.executeDetector(DetectorCommand.ReadSpectrum()).isFailure).isTrue()
        assertThat(h.state.log.drop(writes).none { "spectrum: ok" in it }).isTrue()
        // Supported commands still work.
        assertThat(h.engine.syncDeviceTime().isSuccess).isTrue()
        assertThat(h.engine.executeDetector(DetectorCommand.ReadDiagnostics()).isSuccess).isTrue()
        // The connect-time device-alarm read is skipped (no DEVICE_ALARM_LEVELS).
        assertThat(h.state.log.none { "device alarm registers" in it }).isTrue()

        // Standard rock measurement on a detector without spectra (the wizard passes supportsSpectrum = false).
        h.engine.captureBackground()
        h.advance(65_000)
        h.engine.startStandardRockMeasurement(RockProtocolSetup(supportsSpectrum = false))
        h.advance(400_000)
        if (h.store.rocks.isEmpty()) { h.engine.finishRockMeasurement(); h.advance(5_000) }
        val rock = h.store.rocks.single()
        assertThat(rock.deviceKey).isEqualTo("count-only-test:TEST-0001")
        assertThat(rock.deviceDriver).isEqualTo(CountOnlyTestDriver().id)
        assertThat(h.store.spectra).isEmpty()
        assertThat(RockFlag.fromMask(rock.protocolFlags)).doesNotContain(RockFlag.SPECTRUM_MISSING)
        assertThat(h.state.rock.spectrumPending).isFalse()
        // A quick measurement doesn't try either.
        h.engine.startRockMeasurement()
        h.advance(40_000)
        h.engine.finishRockMeasurement()
        h.advance(5_000)
        assertThat(h.store.spectra).isEmpty()
        assertThat(h.state.log.none { "rock spectrum" in it || "rock baseline spectrum" in it }).isTrue()

        // UI: spectrum live view unavailable, detector controls hidden, details offered.
        assertThat(SpectrumViewModel.isConnected(h.state)).isFalse()
        val ui = mapDeviceUiState(h.state, null, app.fieldtick.ui.device.DeviceLocal(), ScanUiState(), null, true, TextResolver { _, _ -> "" })
        assertThat(ui.features.display).isFalse()
        assertThat(ui.features.sound).isFalse()
        assertThat(ui.features.deviceAlarms).isFalse()
        assertThat(ui.features.spectrumReset).isFalse()
        assertThat(ui.features.doseReset).isFalse()
        // The harness target is a driver simulator: DeviceViewModel deliberately disables the hardware-only controls
        // (locator beep, clock sync, power-off, register write) there, so nothing pretends to act on a real detector.
        assertThat(ui.simulated).isTrue()
        assertThat(ui.features.locator).isFalse()
        assertThat(ui.features.timeSync).isFalse()
        assertThat(ui.features.powerOff).isFalse()
        assertThat(ui.features.registerWrite).isFalse()
        // The same detector state without the simulated target shows the capability-derived controls (count-only
        // driver: locator offered).
        val real = mapDeviceUiState(h.state.copy(target = null), null, app.fieldtick.ui.device.DeviceLocal(), ScanUiState(), null, true, TextResolver { _, _ -> "" })
        assertThat(real.simulated).isFalse()
        assertThat(real.features.locator).isTrue()
        assertThat(ui.features.details).isTrue()
        assertThat(ui.doseRateDerived).isTrue()
        assertThat(ui.controls.brightness).isNull()
    }

    @Test
    fun radiacodeSimulatorKeepsEveryControlAndADeviceDoseRate() = runTest {
        val h = H(this)
        h.engine.startSurvey(Target.Simulator, userVisible = true)
        h.advance(5_000)
        val d = h.state.device!!
        assertThat(d.doseRateDerived).isFalse()
        assertThat(d.storageKey).isEqualTo("RC-110-000001")
        assertThat(SpectrumViewModel.isConnected(h.state)).isTrue()
        val ui = mapDeviceUiState(h.state, null, app.fieldtick.ui.device.DeviceLocal(), ScanUiState(), null, true, TextResolver { _, _ -> "" })
        assertThat(ui.features.brightnessLevels).isEqualTo(0..9)
        // From the detector's own configuration ([DeviceParams] VSFR_DISP_OFF_TIME), not a hard-coded list.
        assertThat(ui.features.displayOffChoices).containsExactly(5, 10, 15, 30, 120, 300).inOrder()
        assertThat(ui.features.deviceAlarms).isTrue()
        assertThat(h.engine.readSpectrum().isSuccess).isTrue()
    }
}

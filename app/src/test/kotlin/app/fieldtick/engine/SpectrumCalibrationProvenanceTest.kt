package app.fieldtick.engine

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.data.db.calibrationProvenance
import app.fieldtick.detector.calibration.CalibrationOrigin
import app.fieldtick.detector.calibration.CalibrationRecord
import app.fieldtick.detector.calibration.CalibrationStorage
import app.fieldtick.detector.calibration.CalibrationStore
import app.fieldtick.model.CalibrationSourceKind
import app.fieldtick.model.Clock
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
 * The engine end to end (simulated RC-110 over the real [DeviceSession]): which calibration a spectrum read used, the
 * in-app override replacing every term, staleness judged on the same coefficients the read reports, and the provenance
 * landing in saved snapshots.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SpectrumCalibrationProvenanceTest {
    private class Memory : CalibrationStorage {
        var text: String? = null
        override fun read() = text
        override fun write(text: String) { this.text = text }
    }

    private var ids = 0

    private inner class H(val ts: TestScope) {
        val clock = object : Clock {
            override fun elapsedMs() = 5_000_000L + ts.testScheduler.currentTime
            override fun nowMs() = 1_766_000_000_000L + ts.testScheduler.currentTime
        }
        val sim = SimulatedRadiacode({ 20.0 }, clockMs = { clock.nowMs() }, random = Random(7))
        val session = DeviceSession(
            ApplicationProvider.getApplicationContext(), ts.backgroundScope, clock,
            drivers = testDrivers(), simulatorTransport = { PausableTransport(sim) }, captureDir = { null },
        )
        val store = FakeStore()
        val calibrations = CalibrationStore(Memory(), { 1_765_000_000_000L }, { "rec-${++ids}" })
        val dispatcher = StandardTestDispatcher(ts.testScheduler)
        val engine = SurveyEngine(
            session, store, FakeAudio(), FakeWatch(), FakeNotifier(), FakeLocation(), FakeBattery(), clock, ts.backgroundScope,
            dispatcher = dispatcher, computeDispatcher = dispatcher, spectrumCalibration = calibrations,
        )

        fun advance(ms: Long) { ts.advanceTimeBy(ms); ts.runCurrent() }
    }

    @Test fun `a read records the detector's own calibration, an applied one replaces it and staleness follows the detector`() = runTest {
        val h = H(this)
        h.engine.startSurvey(Target.Simulator, true)
        runCurrent()
        h.advance(30_000)
        val own = h.engine.readSpectrum().getOrThrow()
        val device = listOf(SimulatedRadiacode.A0.toDouble(), SimulatedRadiacode.A1.toDouble(), SimulatedRadiacode.A2.toDouble())
        assertThat(own.provenance!!.source).isEqualTo(CalibrationSourceKind.DEVICE)
        assertThat(own.provenance!!.deviceCoefficients).isEqualTo(device)
        assertThat(own.coefficients).isEqualTo(device)

        // A calibration made from this read (as the wizard does: the detector's coefficients from the read's provenance).
        val key = h.engine.state.value.device!!.storageKey
        val applied = listOf(-4.0, 2.9, 3.0e-5)
        h.calibrations.apply(
            key,
            h.calibrations.newRecord(
                key,
                CalibrationRecord("", 0, 0, CalibrationOrigin.WIZARD, applied, channels = own.channels, deviceCoefficients = own.provenance!!.deviceCoefficients),
            ),
        )
        h.advance(5_000)
        val inApp = h.engine.readSpectrum().getOrThrow()
        assertThat(inApp.coefficients).isEqualTo(applied)
        assertThat(inApp.a3).isEqualTo(0.0)
        val p = inApp.provenance!!
        assertThat(p.source).isEqualTo(CalibrationSourceKind.IN_APP)
        assertThat(p.inAppVersion).isEqualTo(1)
        assertThat(p.inAppId).isEqualTo("rec-1")
        assertThat(p.inAppCreatedWallMs).isEqualTo(1_765_000_000_000L)
        assertThat(p.deviceCoefficients).isEqualTo(device)
        assertThat(p.stale).isFalse() // made from the same kind of read seconds ago: never "outdated"

        // The snapshot stores which calibration it was saved with.
        h.engine.saveSpectrumSnapshot("rock").getOrThrow()
        val saved = h.store.spectra.last()
        assertThat(saved.calibrationProvenance).isEqualTo(p)
        assertThat(saved.calibrationCoefficients()).isEqualTo(applied)

        // A calibration made while the detector reported other coefficients (its own calibration changed since): stale.
        h.calibrations.apply(
            key,
            h.calibrations.newRecord(
                key,
                CalibrationRecord("", 0, 0, CalibrationOrigin.WIZARD, applied, channels = own.channels, deviceCoefficients = listOf(-2.0, 2.95, 1.0e-5)),
            ),
        )
        h.advance(5_000)
        val after = h.engine.readSpectrum().getOrThrow()
        assertThat(after.provenance!!.stale).isTrue()
        assertThat(after.provenance!!.inAppVersion).isEqualTo(2)
        assertThat(after.coefficients).isEqualTo(applied)
        h.engine.stopSurvey()
        runCurrent()
    }
}

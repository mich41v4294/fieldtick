package app.fieldtick.session

import app.fieldtick.detector.Capabilities
import app.fieldtick.detector.Capability
import app.fieldtick.detector.DetectorEvent
import app.fieldtick.detector.DetectorIdentity
import app.fieldtick.detector.DetectorProfile
import app.fieldtick.detector.HandshakeResult
import app.fieldtick.model.Sample
import app.fieldtick.signal.SignalProcessor
import com.google.common.truth.Truth.assertThat
import kotlin.math.sqrt
import org.junit.Test

/** How a driver reading becomes the Sample the signal chain and the Live hero work on. */
class DeviceSessionToSampleTest {
    private fun hs(vararg caps: Capability) = HandshakeResult(
        identity = DetectorIdentity("test", "Test", "T-1", "T-1-000001", emptyList(), storageKey = "test:T-1-000001"),
        capabilities = Capabilities(supported = caps.toSet(), nominalReadingIntervalMs = 1_000),
        profile = DetectorProfile(cpsPerMicroSvH = 30.0),
    )

    /** A 1 s counting detector (ScintiCore-like): exact counts, a 1 s window, no device error. */
    @Test fun oneSecondCountingDetectorGetsPoissonErrorsAndAOneSecondWindow() {
        val h = hs(Capability.DOSE_RATE, Capability.INTERVAL_COUNTS)
        val r = DetectorEvent.Reading(5_000, 5_000, cps = 25.0, doseRateMicroSvH = 0.8, counts = 25, intervalMs = 1_000)
        val s: Sample = DeviceSession.toSample(r, h, null)!!
        assertThat(s.cpsErrPct).isWithin(1e-9).of(100.0 / sqrt(25.0))
        assertThat(s.doseRateErrPct).isWithin(1e-9).of(100.0 / sqrt(25.0))
        // The smoother's counting time follows from that error: N = (100/err)^2 = 25 counts over cps = 25 -> 1 s, not the 2 s fallback.
        val snap = SignalProcessor(h.profile.toModelProfile(h.identity)).onSample(s)!!
        assertThat(snap.countingTimeS).isWithin(1e-9).of(1.0)
    }

    /** A detector with its own uncertainty (RadiaCode): its dose-rate error is kept apart from the count-rate error. */
    @Test fun deviceErrorsArePassedThroughPerMetric() {
        val h = hs(Capability.DOSE_RATE, Capability.DEVICE_UNCERTAINTY)
        val r = DetectorEvent.Reading(5_000, 5_000, cps = 40.0, cpsErrPct = 4.3, doseRateMicroSvH = 0.3, doseRateErrPct = 15.0)
        val s = DeviceSession.toSample(r, h, null)!!
        assertThat(s.cpsErrPct).isEqualTo(4.3)
        assertThat(s.doseRateErrPct).isEqualTo(15.0)
    }
}

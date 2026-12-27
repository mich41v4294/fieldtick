package app.fieldtick.signal

import com.google.common.truth.Truth.assertThat
import kotlin.math.sqrt
import org.junit.Test

class CheckSourceTest {
    private fun est(cps: Double, sigma: Double, accumulatedMs: Long = 60_000, dose: Double = 0.0) =
        RateEstimate(cps, sigma, dose, 60, accumulatedMs, 2.0)

    private val day = 86_400_000L

    // ---- net rate and uncertainty -------------------------------------------------------------------------------

    @Test fun `net rate propagates uncertainties in quadrature`() {
        val net = CheckSourceMath.net(est(100.0, 2.0), est(10.0, 1.0))
        assertThat(net.cps).isWithin(1e-9).of(90.0)
        assertThat(net.sigma).isWithin(1e-9).of(sqrt(5.0)) // 2.236
        assertThat(net.relativeUncertainty).isWithin(1e-6).of(sqrt(5.0) / 90.0)
        assertThat(net.doseMicroSvH).isNull()
    }

    @Test fun `net dose uses the source dose per count`() {
        // Source 100 cps = 0.50 uSv/h (0.005 per cps); background 10 cps = 0.05 uSv/h. Net 0.45 +- 2.236 * 0.005.
        val net = CheckSourceMath.net(est(100.0, 2.0, dose = 0.50), est(10.0, 1.0, dose = 0.05))
        assertThat(net.doseMicroSvH).isWithin(1e-9).of(0.45)
        assertThat(net.doseSigma).isWithin(1e-9).of(sqrt(5.0) * 0.005)
    }

    @Test fun `no dose when the detector reports none`() {
        assertThat(CheckSourceMath.net(est(100.0, 2.0), est(10.0, 1.0, dose = 0.05)).doseMicroSvH).isNull()
    }

    // ---- counting ------------------------------------------------------------------------------------------------

    @Test fun `counter discards warm-up and reports the Poisson sigma of the counting time`() {
        val c = RateCounter(startElapsedMs = 0)
        // err 10 % at 50 cps = 100 counts = 2 s filter; warm-up = 2 s.
        for (s in 0..60) c.add(s * 1000L, 50.0, 10.0, 0.25)
        val e = c.estimate()!!
        assertThat(e.samples).isEqualTo(59)
        assertThat(e.accumulatedMs).isEqualTo(58_000)
        assertThat(e.cps).isWithin(1e-9).of(50.0)
        assertThat(e.doseMicroSvH).isWithin(1e-9).of(0.25)
        // t = M^2 / (M - m/3) with M = 58 s, m = 2 s
        val t = 58.0 * 58.0 / (58.0 - 2.0 / 3.0)
        assertThat(e.sigma).isWithin(1e-9).of(sqrt(50.0 / t))
    }

    @Test fun `counter ignores readings before the start and repeats`() {
        val c = RateCounter(startElapsedMs = 10_000)
        assertThat(c.add(5_000, 50.0, 10.0, 0.0)).isFalse()
        assertThat(c.add(12_000, 50.0, 10.0, 0.0)).isTrue()
        assertThat(c.add(12_000, 99.0, 10.0, 0.0)).isFalse()
        assertThat(c.estimate()!!.cps).isWithin(1e-9).of(50.0)
    }

    @Test fun `a data gap is credited at most two seconds`() {
        val c = RateCounter(startElapsedMs = 0)
        c.add(2_000, 50.0, 10.0, 0.0)
        c.add(32_000, 50.0, 10.0, 0.0)
        assertThat(c.accumulatedMs).isEqualTo(2_000)
    }

    // ---- stopping rule -------------------------------------------------------------------------------------------

    private val config = CheckSourceConfig()

    @Test fun `stops exactly when the net uncertainty reaches the target`() {
        val bg = est(10.0, 1.0)
        // net 90; 3 % = 2.7; sigma_s^2 <= 7.29 - 1 = 6.29, sigma_s <= 2.508.
        assertThat(CheckSourceStopRule.sourceDecision(est(100.0, 2.6), bg, 30_000, config)).isNull()
        assertThat(CheckSourceStopRule.sourceDecision(est(100.0, 2.5), bg, 30_000, config)).isEqualTo(CheckStopReason.TARGET_REACHED)
    }

    @Test fun `does not stop before the minimum accumulated time`() {
        val d = CheckSourceStopRule.sourceDecision(est(100.0, 0.1, accumulatedMs = 5_000), est(10.0, 1.0), 6_000, config)
        assertThat(d).isNull()
    }

    @Test fun `background-limited result stops once the source term stops mattering`() {
        val bg = est(10.0, 3.0) // floor 3 / 90 = 3.3 % > 3 %
        assertThat(CheckSourceStopRule.sourceDecision(est(100.0, 2.0), bg, 60_000, config)).isNull()
        assertThat(CheckSourceStopRule.sourceDecision(est(100.0, 1.0), bg, 60_000, config)).isEqualTo(CheckStopReason.LIMITED_BY_BACKGROUND)
    }

    @Test fun `time cap ends a source that never gets there`() {
        val weak = est(11.0, 0.5)
        assertThat(CheckSourceStopRule.sourceDecision(weak, est(10.0, 0.2), 599_000, config)).isNull()
        assertThat(CheckSourceStopRule.sourceDecision(weak, est(10.0, 0.2), 600_000, config)).isEqualTo(CheckStopReason.TIME_CAP)
    }

    @Test fun `background ends at its target after the minimum or at its cap`() {
        assertThat(CheckSourceStopRule.backgroundDone(est(100.0, 2.0, accumulatedMs = 59_000), 59_000, config)).isFalse() // too short
        assertThat(CheckSourceStopRule.backgroundDone(est(100.0, 2.0, accumulatedMs = 60_000), 60_000, config)).isTrue() // 2 %
        assertThat(CheckSourceStopRule.backgroundDone(est(5.0, 0.5, accumulatedMs = 120_000), 120_000, config)).isFalse() // 10 %
        assertThat(CheckSourceStopRule.backgroundDone(est(5.0, 0.5, accumulatedMs = 175_000), 180_000, config)).isTrue()
    }

    @Test fun `runner goes background then source then done`() {
        val r = CheckSourceRunner(config, startElapsedMs = 0)
        var t = 0L
        while (r.progress.phase == CheckPhase.BACKGROUND) { t += 1000; r.add(t, 5.0, 30.0, 0.0) }
        assertThat(t).isEqualTo(180_000) // 5 cps never reaches 3 %: the cap ends it
        assertThat(r.progress.phase).isEqualTo(CheckPhase.AWAIT_SOURCE)
        r.add(t + 1000, 55.0, 10.0, 0.0) // ignored while waiting
        t += 2000
        r.beginSource(t)
        while (r.progress.phase == CheckPhase.SOURCE) { t += 1000; r.add(t, 55.0, 10.0, 0.0) }
        val result = r.progress.result!!
        assertThat(result.stopReason).isEqualTo(CheckStopReason.TARGET_REACHED)
        assertThat(result.net.cps).isWithin(1e-6).of(50.0)
        assertThat(result.net.relativeUncertainty).isAtMost(0.03)
        assertThat(result.backgroundReused).isFalse()
        assertThat(result.sourceElapsedMs).isLessThan(60_000)
    }

    @Test fun `a reused background skips straight to waiting for the source`() {
        val r = CheckSourceRunner(config, startElapsedMs = 0, reusedBackground = est(5.0, 0.2))
        assertThat(r.progress.phase).isEqualTo(CheckPhase.AWAIT_SOURCE)
        r.beginSource(0)
        for (s in 1..400) r.add(s * 1000L, 55.0, 10.0, 0.0)
        assertThat(r.progress.result!!.backgroundReused).isTrue()
    }

    @Test fun `user stop reports the current net rate`() {
        val r = CheckSourceRunner(config, startElapsedMs = 0, reusedBackground = est(5.0, 0.2))
        assertThat(r.finish()).isNull()
        r.beginSource(0)
        for (s in 1..8) r.add(s * 1000L, 55.0, 10.0, 0.0)
        val result = r.finish()!!
        assertThat(result.stopReason).isEqualTo(CheckStopReason.STOPPED_BY_USER)
        assertThat(result.net.cps).isWithin(1e-6).of(50.0)
    }

    // ---- decay ---------------------------------------------------------------------------------------------------

    @Test fun `decay correction follows the half-life`() {
        assertThat(CheckSourceMath.decayCorrection(30.0, 30 * day)).isWithin(1e-12).of(2.0)
        assertThat(CheckSourceMath.decayCorrection(30.0, 15 * day)).isWithin(1e-12).of(sqrt(2.0))
        assertThat(CheckSourceMath.decayCorrection(null, 3650 * day)).isEqualTo(1.0)
        assertThat(CheckSourceMath.decayCorrection(0.0, 3650 * day)).isEqualTo(1.0)
    }

    @Test fun `caesium-137 loses about 2_3 percent per year`() {
        val cs137Days = 30.08 * 365.25
        assertThat(CheckSourceMath.annualDecayFraction(cs137Days)).isWithin(1e-4).of(0.0228)
    }

    // ---- reference and drift -------------------------------------------------------------------------------------

    private fun pt(i: Long, dayOffset: Long, net: Double, sigma: Double) = CheckPoint(i, dayOffset * day, net, sigma)

    @Test fun `reference is the inverse-variance mean of the first runs`() {
        val ref = CheckSourceHistory.reference(
            listOf(pt(1, 0, 100.0, 2.0), pt(2, 1, 100.0, 2.0), pt(3, 2, 100.0, 2.0), pt(4, 3, 10.0, 1.0)), null, DriftSettings(),
        )!!
        assertThat(ref.netCps).isWithin(1e-9).of(100.0)
        assertThat(ref.netSigma).isWithin(1e-9).of(2.0 / sqrt(3.0))
        assertThat(ref.runs).isEqualTo(3)
        assertThat(CheckSourceHistory.reference(listOf(pt(1, 0, 100.0, 2.0)), null, DriftSettings())).isNull()
    }

    @Test fun `weights favour the more precise run`() {
        val ref = CheckSourceHistory.reference(listOf(pt(1, 0, 100.0, 1.0), pt(2, 1, 110.0, 3.0)), null, DriftSettings(referenceRuns = 2))!!
        assertThat(ref.netCps).isWithin(1e-9).of((100.0 / 1 + 110.0 / 9) / (1.0 + 1.0 / 9))
    }

    private fun history(next: CheckPoint, refSigma: Double = 2.0) = listOf(
        pt(1, 0, 100.0, refSigma), pt(2, 1, 100.0, refSigma), pt(3, 2, 100.0, refSigma), next,
    )

    @Test fun `first runs are the reference, then flags apply`() {
        val e = CheckSourceHistory.evaluate(history(pt(4, 30, 99.0, 2.0)), null, DriftSettings())
        assertThat(e.take(3).map { it.state }).containsExactly(DriftState.REFERENCE_RUN, DriftState.REFERENCE_RUN, DriftState.REFERENCE_RUN)
        assertThat(e[3].state).isEqualTo(DriftState.WITHIN_LIMITS)
        assertThat(e[3].flagged).isFalse()
        assertThat(e[3].deviationPercent).isWithin(1e-9).of(-1.0)
    }

    @Test fun `fewer runs than the reference needs gives no verdict`() {
        val e = CheckSourceHistory.evaluate(listOf(pt(1, 0, 100.0, 2.0), pt(2, 1, 50.0, 2.0)), null, DriftSettings())
        assertThat(e.map { it.state }).containsExactly(DriftState.NO_REFERENCE, DriftState.NO_REFERENCE)
    }

    @Test fun `sigma test alone flags a small but significant shift`() {
        // reference 100 +- 0.2887, run 97 +- 0.5: z = -3 / 0.577 = -5.2, only -3 %.
        val e = CheckSourceHistory.evaluate(history(pt(4, 30, 97.0, 0.5), refSigma = 0.5), null, DriftSettings())[3]
        assertThat(e.beyondSpread).isTrue()
        assertThat(e.beyondPercent).isFalse()
        assertThat(e.state).isEqualTo(DriftState.BELOW)
        assertThat(e.z!!).isWithin(0.01).of(-3.0 / sqrt(0.25 + 0.25 / 3.0))
    }

    @Test fun `percent test alone flags a large but noisy deviation`() {
        // reference 100 +- 0.577, run 88 +- 6: z = -12 / 6.03 = -1.99, -12 %.
        val e = CheckSourceHistory.evaluate(history(pt(4, 30, 88.0, 6.0), refSigma = 1.0), null, DriftSettings())[3]
        assertThat(e.beyondSpread).isFalse()
        assertThat(e.beyondPercent).isTrue()
        assertThat(e.state).isEqualTo(DriftState.BELOW)
        assertThat(e.deviationPercent).isWithin(1e-9).of(-12.0)
    }

    @Test fun `both tests fire for a clear drop and the percent test can be turned off`() {
        val e = CheckSourceHistory.evaluate(history(pt(4, 30, 86.0, 2.0)), null, DriftSettings())[3]
        assertThat(e.beyondSpread).isTrue()
        assertThat(e.beyondPercent).isTrue()
        assertThat(e.deviationPercent).isWithin(1e-9).of(-14.0)
        val off = CheckSourceHistory.evaluate(history(pt(4, 30, 88.0, 6.0), refSigma = 1.0), null, DriftSettings(percentLimit = 0.0))[3]
        assertThat(off.state).isEqualTo(DriftState.WITHIN_LIMITS)
    }

    @Test fun `a rise is flagged as above`() {
        val e = CheckSourceHistory.evaluate(history(pt(4, 30, 120.0, 2.0)), null, DriftSettings())[3]
        assertThat(e.state).isEqualTo(DriftState.ABOVE)
    }

    @Test fun `decay-corrected reference expects a lower rate later`() {
        // T1/2 = 30 d; reference runs on days 0, 15, 30 read 100, 70.71, 50 (all 100 at day 0); day 60 expects 25.
        val pts = listOf(
            pt(1, 0, 100.0, 1.0), pt(2, 15, 100.0 / sqrt(2.0), 1.0), pt(3, 30, 50.0, 1.0),
            pt(4, 60, 25.0, 1.0), pt(5, 60, 20.0, 1.0),
        )
        val e = CheckSourceHistory.evaluate(pts, 30.0, DriftSettings(referenceRuns = 3))
        assertThat(e[3].expectedCps!!).isWithin(1e-9).of(25.0)
        assertThat(e[3].state).isEqualTo(DriftState.WITHIN_LIMITS)
        assertThat(e[4].state).isEqualTo(DriftState.BELOW)
        assertThat(e[4].deviationPercent).isWithin(1e-9).of(-20.0)
        // without the half-life the same data is a 75 % drop
        val raw = CheckSourceHistory.evaluate(pts, null, DriftSettings(referenceRuns = 3))
        assertThat(raw[3].state).isEqualTo(DriftState.BELOW)
    }

    @Test fun `a zero reference cannot be judged`() {
        val e = CheckSourceHistory.evaluate(listOf(pt(1, 0, 0.0, 1.0), pt(2, 1, 0.0, 1.0), pt(3, 2, 0.0, 1.0), pt(4, 3, 5.0, 1.0)), null, DriftSettings())
        assertThat(e.map { it.state }.toSet()).containsExactly(DriftState.INDETERMINATE)
    }

    // ---- reminder ------------------------------------------------------------------------------------------------

    @Test fun `reminder is due when the newest run is old and none was sent recently`() {
        val now = 100 * day
        assertThat(CheckSourceReminder.due(now - 29 * day, null, 30, now)).isFalse()
        assertThat(CheckSourceReminder.due(now - 30 * day, null, 30, now)).isTrue()
        assertThat(CheckSourceReminder.due(now - 60 * day, now - 5 * day, 30, now)).isFalse()
        assertThat(CheckSourceReminder.due(null, null, 30, now)).isTrue()
    }
}

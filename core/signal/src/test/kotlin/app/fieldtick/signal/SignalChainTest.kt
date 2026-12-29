package app.fieldtick.signal

import app.fieldtick.model.AlarmConfig
import app.fieldtick.model.DetectorProfile
import app.fieldtick.model.Sample
import app.fieldtick.model.Trend
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SignalChainTest {
    private val rc110 = DetectorProfile("RC-110", "SN110", 77.0)
    private val rc103 = DetectorProfile("RC-103", "SN103", 30.0)

    private fun SignalProcessor.feed(sim: DeviceSim, rate: Double, seconds: Double): List<SignalSnapshot> =
        (0 until (seconds * 2).toInt()).map { onSample(sim.next(rate))!! }

    private fun withBackground(profile: DetectorProfile = rc110, bg: Double = 20.0, seed: Long = 1): Pair<SignalProcessor, DeviceSim> {
        val sim = DeviceSim(seed, microSvHPerCps = 1.0 / profile.cpsPerMicroSvH)
        val p = SignalProcessor(profile)
        p.startBackgroundCapture(0)
        p.feed(sim, bg, 65.0)
        assertThat(p.currentBackground.source).isEqualTo(BackgroundSource.CAPTURED)
        return p to sim
    }

    // ---- Facade honesty ------------------------------------------------------------------------

    @Test
    fun noFakeStatisticsBeforeBackgroundIsKnown() {
        val p = SignalProcessor(rc110)
        val snaps = p.feed(DeviceSim(2), 20.0, 20.0)
        for (s in snaps) {
            assertThat(s.background.source).isEqualTo(BackgroundSource.UNKNOWN)
            assertThat(s.ratio).isNull()
            assertThat(s.smoothedRatio).isNull()
            assertThat(s.sigma).isNull()
            assertThat(s.intensity).isEqualTo(0f)
            assertThat(s.hotspot.active).isFalse()
        }
    }

    @Test
    fun ignoresInvalidAndOutOfOrderSamples() {
        val p = SignalProcessor(rc110)
        assertThat(p.onSample(Sample(1000, 0, Double.NaN, 5.0, 0.1, 5.0))).isNull()
        val a = p.onSample(Sample(1000, 0, 20.0, 5.0, 0.26, 5.0))
        assertThat(a).isNotNull()
        assertThat(p.onSample(Sample(1000, 0, 99.0, 5.0, 0.26, 5.0))).isSameInstanceAs(a)
        assertThat(p.onSample(Sample(900, 0, 99.0, 5.0, 0.26, 5.0))).isSameInstanceAs(a)
        assertThat(p.onSample(Sample(1500, 0, -1.0, 5.0, 0.26, 5.0))).isSameInstanceAs(a)
        // A valid count rate with an unknown dose rate is accepted, but the dose stays unknown (never 0).
        val b = p.onSample(Sample(1500, 0, 21.0, 5.0, Double.NaN, 5.0))!!
        assertThat(b.elapsedMs).isEqualTo(1500)
        assertThat(b.doseRateMicroSvH.isNaN()).isTrue()
    }

    /** Regression (safety review #2): a NaN dose rate used to become 0 µSv/h — "all clear" — and clear dose alarms. */
    @Test
    fun unknownDoseRateIsCarriedAsUnknownNotZero() {
        val p = SignalProcessor(rc110)
        var snap = p.onSample(Sample(1_000, 1_000, 500.0, 5.0, 6.5, 5.0))!!
        assertThat(snap.doseRateMicroSvH).isEqualTo(6.5)
        for (bad in listOf(Double.NaN, Double.POSITIVE_INFINITY, -1.0)) {
            val at = snap.elapsedMs + 500
            snap = p.onSample(Sample(at, at, 500.0, 5.0, bad, 5.0))!!
            assertThat(snap.elapsedMs).isEqualTo(at) // accepted: the count rate is valid
            assertThat(snap.doseRateMicroSvH.isNaN()).isTrue()
            assertThat(snap.smoothedDoseRateMicroSvH.isNaN()).isTrue()
            assertThat(snap.cps).isEqualTo(500.0)
        }
    }

    @Test
    fun unknownDoseBurstDoesNotPoisonTheAccumulators() {
        val (p, _) = withBackground()
        p.startRockMeasurement()
        var t = p.snapshot!!.elapsedMs
        repeat(20) {
            t += 500
            p.onSample(Sample(t, t, 20.0, 5.0, Double.NaN, 5.0))
        }
        // Valid dose again: displayed and smoothed values are finite (the EMA was not poisoned) …
        var last: SignalSnapshot? = null
        repeat(10) {
            t += 500
            last = p.onSample(Sample(t, t, 20.0, 5.0, 0.26, 5.0))
        }
        assertThat(last!!.doseRateMicroSvH).isEqualTo(0.26)
        assertThat(last!!.smoothedDoseRateMicroSvH.isFinite()).isTrue()
        assertThat(last!!.smoothedDoseRateMicroSvH).isWithin(0.1).of(0.26)
        // … and neither are the background or the rock measurement.
        assertThat(p.currentBackground.doseRateMicroSvH.isFinite()).isTrue()
        repeat(200) { t += 500; p.onSample(Sample(t, t, 20.0, 5.0, 0.26, 5.0)) }
        val rock = p.finishRockMeasurement()
        if (rock != null) {
            assertThat(rock.grossMicroSvH.isFinite()).isTrue()
            assertThat(rock.peakMicroSvH.isFinite()).isTrue()
        }
    }

    @Test
    fun gapResetsShortTermStateButKeepsBackground() {
        val (p, _) = withBackground()
        val last = p.snapshot!!
        val s = p.onSample(Sample(last.elapsedMs + 30_000, 0, 20.0, 5.0, 0.26, 5.0))!!
        assertThat(s.afterGap).isTrue()
        assertThat(s.background.source).isEqualTo(BackgroundSource.CAPTURED)
        assertThat(s.trend).isEqualTo(Trend.STEADY)
    }

    @Test
    fun snapshotReportsCompletedCaptureOnce() {
        val sim = DeviceSim(3)
        val p = SignalProcessor(rc110)
        p.startBackgroundCapture(0)
        val snaps = p.feed(sim, 20.0, 65.0)
        assertThat(snaps.count { it.backgroundCaptured != null }).isEqualTo(1)
        assertThat(snaps.first().backgroundCapture).isNotNull()
        assertThat(snaps.last().backgroundCapture).isNull()
        assertThat(p.capturedBackground).isNotNull()
        // Restore into a fresh processor for the same detector.
        val q = SignalProcessor(rc110)
        assertThat(q.restoreBackground(p.capturedBackground!!)).isTrue()
        assertThat(SignalProcessor(rc103).restoreBackground(p.capturedBackground!!)).isFalse()
    }

    // ---- Hotspot --------------------------------------------------------------------------------

    @Test
    fun hotspotEntersTracksPeakAndExitsOnce() {
        val (p, sim) = withBackground(seed = 4)
        val snaps = p.feed(sim, 20.0, 10.0) + p.feed(sim, 100.0, 8.0) + p.feed(sim, 160.0, 3.0) + p.feed(sim, 20.0, 40.0)
        val events = snaps.mapNotNull { it.hotspotEvent }
        assertThat(events.map { it.type }).containsExactly(HotspotEventType.ENTERED, HotspotEventType.EXITED).inOrder()
        val exit = events[1]
        assertThat(exit.peak.cps).isGreaterThan(120.0)
        assertThat(exit.peak.ratio).isGreaterThan(6.0)
        assertThat(exit.durationMs).isAtLeast(10_000L)
        val inside = snaps.first { it.hotspot.active }
        assertThat(inside.hotspot.startedAtMs).isNotNull()
        assertThat(inside.hotspot.peak).isNotNull()
        assertThat(snaps.last().hotspot.active).isFalse()
    }

    @Test
    fun refractoryPreventsImmediateRetrigger() {
        val config = SignalConfig(hotspotRefractoryMs = 60_000)
        val sim = DeviceSim(9)
        val p = SignalProcessor(rc110, config)
        p.startBackgroundCapture(0)
        p.feed(sim, 20.0, 65.0)
        val snaps = p.feed(sim, 200.0, 5.0) + p.feed(sim, 20.0, 15.0) + p.feed(sim, 200.0, 5.0) + p.feed(sim, 20.0, 15.0)
        assertThat(snaps.count { it.hotspotEvent?.type == HotspotEventType.ENTERED }).isEqualTo(1)
        // Default config: the second pass is detected.
        val (q, sim2) = withBackground(seed = 9)
        val snaps2 = q.feed(sim2, 200.0, 5.0) + q.feed(sim2, 20.0, 15.0) + q.feed(sim2, 200.0, 5.0) + q.feed(sim2, 20.0, 15.0)
        assertThat(snaps2.count { it.hotspotEvent?.type == HotspotEventType.ENTERED }).isEqualTo(2)
    }

    @Test
    fun hotspotThresholdFollowsAlarmConfig() {
        val (p, sim) = withBackground(seed = 10)
        p.updateAlarmConfig(AlarmConfig(hotspotSigma = 50.0))
        val snaps = p.feed(sim, 40.0, 10.0)
        assertThat(snaps.none { it.hotspot.active }).isTrue()
        p.updateAlarmConfig(AlarmConfig(hotspotSigma = 4.0))
        val snaps2 = p.feed(sim, 60.0, 5.0)
        assertThat(snaps2.any { it.hotspot.active }).isTrue()
    }

    // ---- Trend ----------------------------------------------------------------------------------

    @Test
    fun trendIsSteadyAtBackgroundAndFollowsRealChanges() {
        val (p, sim) = withBackground(seed = 20)
        val bgSnaps = p.feed(sim, 20.0, 1800.0)
        val nonSteady = bgSnaps.count { it.trend != Trend.STEADY }.toDouble() / bgSnaps.size
        assertThat(nonSteady).isLessThan(0.01)
        val up = p.feed(sim, 60.0, 4.0)
        assertThat(up.any { it.trend == Trend.RISING }).isTrue()
        p.feed(sim, 60.0, 30.0)
        val down = p.feed(sim, 20.0, 5.0)
        assertThat(down.any { it.trend == Trend.FALLING }).isTrue()
        val settled = p.feed(sim, 20.0, 40.0)
        assertThat(settled.last().trend).isEqualTo(Trend.STEADY)
    }

    @Test
    fun trendDetectsSlowRamp() {
        val (p, sim) = withBackground(seed = 21)
        var rate = 20.0
        val snaps = ArrayList<SignalSnapshot>()
        repeat(60) { rate *= 1.03; snaps += p.feed(sim, rate, 0.5) }
        assertThat(snaps.takeLast(20).count { it.trend == Trend.RISING }).isAtLeast(10)
    }

    // ---- Smoothing ------------------------------------------------------------------------------

    @Test
    fun smoothingIsQuietAtBackgroundAndFastOnSteps() {
        val (p, sim) = withBackground(seed = 30, bg = 20.0)
        val snaps = p.feed(sim, 20.0, 300.0)
        fun sd(xs: List<Double>): Double { val m = xs.average(); return kotlin.math.sqrt(xs.sumOf { (it - m) * (it - m) } / xs.size) }
        assertThat(sd(snaps.map { it.smoothedCps })).isAtMost(sd(snaps.map { it.cps }) * 1.0001)
        assertThat(snaps.map { it.smoothedCps }.average()).isWithin(1.0).of(20.0)
        val step = p.feed(sim, 100.0, 3.0)
        assertThat(step.last().smoothedCps).isGreaterThan(70.0)
        assertThat(step.last().smoothedDoseRateMicroSvH).isGreaterThan(70.0 / 77.0)
    }

    // ---- Errors that match the displayed value ------------------------------------------------------

    @Test
    fun snapshotCarriesTheDoseRateErrorSeparatelyFromTheCountRateError() {
        val p = SignalProcessor(rc110)
        val s = p.onSample(Sample(500, 0, cps = 20.0, cpsErrPct = 4.3, doseRateMicroSvH = 0.26, doseRateErrPct = 15.0))!!
        assertThat(s.cpsErrPct).isEqualTo(4.3)
        assertThat(s.doseRateErrPct).isEqualTo(15.0)
        // Right after a reset the smoothed value is the raw sample, so its error is the raw error.
        assertThat(s.smoothedCpsErrPct).isEqualTo(4.3)
        assertThat(s.smoothedDoseRateErrPct).isEqualTo(15.0)
    }

    @Test
    fun unknownDoseGivesUnknownDoseErrors() {
        val p = SignalProcessor(rc110)
        val s = p.onSample(Sample(500, 0, cps = 20.0, cpsErrPct = 4.3, doseRateMicroSvH = Double.NaN, doseRateErrPct = 15.0))!!
        assertThat(s.doseRateErrPct.isNaN()).isTrue()
        assertThat(s.smoothedDoseRateErrPct.isNaN()).isTrue()
        assertThat(s.smoothedCpsErrPct).isEqualTo(4.3)
    }

    @Test
    fun smoothedErrorOfOneSecondPoissonRecordsShrinksLikeTheWindow() {
        // A 1 s counting detector (no device error): 400 counts per record = 5 % each.
        val p = SignalProcessor(DetectorProfile("SC", "SN", 30.0))
        var last: SignalSnapshot? = null
        for (i in 1..10) last = p.onSample(Sample(i * 1_000L, 0, 400.0, 5.0, 13.0, 5.0))
        // Ten records over a 9 s span plus the 1 s window: ~10 s of counting, so 5 % / sqrt(10) = 1.6 %.
        assertThat(last!!.smoothedCpsErrPct).isWithin(0.15).of(5.0 / kotlin.math.sqrt(10.0))
        assertThat(last.smoothedCpsErrPct).isLessThan(last.cpsErrPct)
        assertThat(last.smoothedDoseRateErrPct).isEqualTo(last.smoothedCpsErrPct)
    }

    @Test
    fun smoothedErrorOfOverlappingDeviceRecordsShrinksLessThanIndependentOnes() {
        // Device-filtered records already average ~8 s (err 5 % at 400 cps -> N = 400, teff = 1 s; use 20 cps: N = 400, 20 s).
        val p = SignalProcessor(rc110)
        var last: SignalSnapshot? = null
        for (i in 1..10) last = p.onSample(Sample(i * 1_000L, 0, 20.0, 5.0, 0.26, 5.0))
        val independent = 5.0 / kotlin.math.sqrt(10.0)
        assertThat(last!!.smoothedCpsErrPct).isGreaterThan(independent)
        assertThat(last.smoothedCpsErrPct).isLessThan(5.0)
    }

    @Test
    fun smootherUnit() {
        val sm = AdaptiveSmoother()
        val a = sm.update(Sample(500, 0, 20.0, 5.0, 0.26, 5.0), 20.0)
        assertThat(a.reset).isTrue()
        val b = sm.update(Sample(1000, 0, 20.4, 5.0, 0.27, 5.0), 20.0)
        assertThat(b.reset).isFalse()
        assertThat(b.cps).isWithin(1e-9).of(20.2)
        assertThat(b.samplesAveraged).isEqualTo(2)
        val c = sm.update(Sample(1500, 0, 80.0, 10.0, 1.0, 10.0), 1.0)
        assertThat(c.reset).isTrue()
        assertThat(c.cps).isEqualTo(80.0)
        assertThat(c.doseRateMicroSvH).isEqualTo(1.0)
    }

    // ---- Variometer -----------------------------------------------------------------------------

    @Test
    fun variometerDeadBandHysteresisAndScale() {
        val v = VariometerMapper()
        assertThat(v.map(null, null)).isEqualTo(0f)
        assertThat(v.map(1.4, 1.05)).isEqualTo(0f)
        val on = v.map(1.6, 1.1)
        assertThat(on).isGreaterThan(0f)
        assertThat(v.map(1.2, 1.05)).isGreaterThan(0f) // still on (hysteresis)
        assertThat(v.map(0.9, 1.0)).isEqualTo(0f)
        assertThat(v.map(1.2, 1.05)).isEqualTo(0f) // off until 1.5 again
        assertThat(v.map(100.0, 1.5)).isEqualTo(1f)
        assertThat(v.map(2.0, 20.0)).isEqualTo(1f)
        var prev = 0f
        for (z in listOf(2.0, 3.0, 5.0, 8.0, 11.0)) {
            val x = v.map(z, 1.0)
            assertThat(x).isGreaterThan(prev)
            prev = x
        }
        // A large ratio alone (σ inside the dead-band) stays silent.
        assertThat(VariometerMapper().map(1.0, 5.0)).isEqualTo(0f)
    }

    @Test
    fun intensityRisesOverAnomalyInChain() {
        val (p, sim) = withBackground(seed = 40)
        val bg = p.feed(sim, 20.0, 60.0)
        assertThat(bg.count { it.intensity > 0f }.toDouble() / bg.size).isLessThan(0.15)
        val hot = p.feed(sim, 100.0, 5.0)
        assertThat(hot.last().intensity).isGreaterThan(0.5f)
    }

    // ---- Rock -------------------------------------------------------------------------------------

    private fun measureRock(profile: DetectorProfile, bg: Double, rock: Double, seed: Long, maxS: Double = 200.0): Pair<RockResult, List<RockProgress>> {
        val (p, sim) = withBackground(profile, bg, seed)
        assertThat(p.startRockMeasurement()).isTrue()
        val progress = ArrayList<RockProgress>()
        var t = 0.0
        while (t < maxS) {
            val s = p.onSample(sim.next(rock))!!
            progress += s.rock!!
            if (s.rock.phase == RockPhase.SETTLED) break
            t += 0.5
        }
        return progress.last().result!! to progress
    }

    @Test
    fun hotRockSettlesAtMinimumTimeWithCorrectNet() {
        val (r, prog) = measureRock(rc110, 20.0, 400.0, 50)
        assertThat(r.settled).isTrue()
        assertThat(r.durationMs).isWithin(1_000L).of(10_000L)
        assertThat(prog.first().phase).isEqualTo(RockPhase.WARMUP)
        assertThat(prog.map { it.progress }.zipWithNext().all { (a, b) -> b >= a - 1e-6 }).isTrue()
        assertThat(r.netCps).isWithin(4 * r.netCpsSigma).of(380.0)
        assertThat(r.ratio!!).isWithin(2.0).of(20.0)
        assertThat(r.significant).isTrue()
        assertThat(r.netMicroSvH).isWithin(0.5).of(380.0 / 77.0)
        assertThat(r.peakCps).isAtLeast(r.grossCps)
        assertThat(r.grossRelativeUncertainty).isAtMost(0.05)
    }

    @Test
    fun weakRockTakesLongerAndBackgroundRockIsNotSignificant() {
        val (weak, _) = measureRock(rc110, 20.0, 24.0, 51)
        assertThat(weak.settled).isTrue()
        assertThat(weak.durationMs).isGreaterThan(15_000L)
        val (none, _) = measureRock(rc103, 3.0, 3.0, 52)
        assertThat(none.settled).isTrue()
        assertThat(none.significant).isFalse()
        assertThat(none.durationMs).isAtMost(121_000L)
    }

    @Test
    fun sameRockOnDifferentDetectorsComparesEqualAndRanksCorrectly() {
        // A rock giving 2 µSv/h net: RC-110 sees 154 cps net, RC-103 sees 60 cps net.
        val (a, _) = measureRock(rc110, 0.15 * 77, 0.15 * 77 + 2.0 * 77, 60)
        val (b, _) = measureRock(rc103, 0.15 * 30, 0.15 * 30 + 2.0 * 30, 61)
        assertThat(a.netCps).isGreaterThan(2 * b.netCps) // raw cps would mis-rank
        assertThat(RockRanking.compare(a.score, b.score)).isEqualTo(RockComparison.INDISTINGUISHABLE)
        val (c, _) = measureRock(rc103, 0.15 * 30, 0.15 * 30 + 4.0 * 30, 62)
        assertThat(RockRanking.compare(c.score, a.score)).isEqualTo(RockComparison.FIRST_HOTTER)
        assertThat(RockRanking.compare(a.score, c.score)).isEqualTo(RockComparison.SECOND_HOTTER)
        assertThat(RockRanking.rank(listOf(a, c, b)).first()).isEqualTo(c)
    }

    @Test
    fun rockFinishEarlyAndCancel() {
        val (p, sim) = withBackground(seed = 70)
        assertThat(p.finishRockMeasurement()).isNull()
        p.startRockMeasurement()
        p.feed(sim, 50.0, 1.0)
        assertThat(p.finishRockMeasurement()).isNull() // still warming up
        p.startRockMeasurement()
        p.feed(sim, 50.0, 12.0)
        val r = p.finishRockMeasurement()
        assertThat(r).isNotNull()
        assertThat(p.snapshot!!.rock).isNotNull()
        val after = p.feed(sim, 50.0, 1.0).last()
        assertThat(after.rock!!.phase).isEqualTo(RockPhase.SETTLED)
        p.cancelRockMeasurement()
        assertThat(p.feed(sim, 50.0, 1.0).last().rock).isNull()
    }

    @Test
    fun rockWithoutBackgroundReportsGross() {
        val p = SignalProcessor(rc110)
        val sim = DeviceSim(80)
        p.feed(sim, 20.0, 5.0)
        p.startRockMeasurement()
        val snaps = p.feed(sim, 300.0, 15.0)
        val r = snaps.last().rock!!.result!!
        assertThat(r.backgroundKnown).isFalse()
        assertThat(r.ratio).isNull()
        assertThat(r.netCps).isEqualTo(r.grossCps)
    }

    @Test
    fun rockFallsBackToCpsSensitivityWithoutDoseRate() {
        val bg = BackgroundEstimate(BackgroundSource.CAPTURED, 20.0, 0.5, 0.0, 0.0)
        val m = RockMeasurement(rc110, bg, 0, 0)
        var t = 0L
        repeat(40) { t += 500; m.update(Sample(t, 0, 97.0, 2.0, 0.0, 2.0), 30.0) }
        val r = m.progress.result!!
        assertThat(r.netMicroSvH).isWithin(1e-9).of(77.0 / 77.0)
    }

    // ---- Review regressions ------------------------------------------------------------------

    @Test
    fun gapDuringHotspotEmitsExited() {
        val (p, sim) = withBackground(seed = 90)
        val snaps = p.feed(sim, 200.0, 5.0)
        assertThat(snaps.last().hotspot.active).isTrue()
        val last = p.snapshot!!
        val after = p.onSample(Sample(last.elapsedMs + 20_000, 0, 20.0, 5.0, 0.26, 5.0))!!
        assertThat(after.afterGap).isTrue()
        assertThat(after.hotspotEvent!!.type).isEqualTo(HotspotEventType.EXITED)
        assertThat(after.hotspotEvent.elapsedMs).isEqualTo(last.elapsedMs)
        assertThat(after.hotspotEvent.peak.cps).isGreaterThan(100.0)
        assertThat(after.hotspot.active).isFalse()
    }

    @Test
    fun invalidHotspotThresholdFallsBackInsteadOfCrashingOrSpamming() {
        val (p, sim) = withBackground(seed = 91)
        p.updateAlarmConfig(AlarmConfig(hotspotSigma = 0.0))
        p.updateAlarmConfig(AlarmConfig(hotspotSigma = Double.NaN))
        val q = SignalProcessor(rc110, SignalConfig(), AlarmConfig(hotspotSigma = 0.0))
        q.startBackgroundCapture(0)
        q.feed(sim, 20.0, 65.0)
        assertThat(q.feed(sim, 20.0, 120.0).count { it.hotspot.active }).isLessThan(5)
        assertThat(p.feed(sim, 20.0, 120.0).count { it.hotspot.active }).isLessThan(5)
    }

    @Test
    fun restoreRejectsNonFiniteSigma() {
        val p = SignalProcessor(rc110)
        val good = BackgroundState("SN110", "RC-110", 20.0, 0.5, 0.26, 0.01, 60_000, 0)
        assertThat(p.restoreBackground(good.copy(cpsSigma = Double.NaN))).isFalse()
        assertThat(p.restoreBackground(good.copy(cpsSigma = Double.POSITIVE_INFINITY))).isFalse()
        assertThat(p.restoreBackground(good.copy(doseRateMicroSvH = Double.NaN))).isFalse()
        assertThat(p.restoreBackground(good)).isTrue()
    }

    @Test
    fun rockGapIsNotCreditedAsCountingTime() {
        val bg = BackgroundEstimate(BackgroundSource.CAPTURED, 20.0, 0.5, 0.26, 0.01)
        val m = RockMeasurement(rc110, bg, 0, 0)
        m.update(Sample(2_500, 0, 200.0, 7.0, 2.6, 7.0), 1.0)
        val r = m.update(Sample(70_000, 0, 200.0, 7.0, 2.6, 7.0), 1.0).result!!
        assertThat(r.interrupted).isTrue()
        assertThat(r.accumulatedMs).isEqualTo(2_000L)
        assertThat(r.grossCpsSigma).isGreaterThan(5.0)
    }

    @Test
    fun rankingPutsBackgroundlessResultsLast() {
        val (withBg, _) = measureRock(rc110, 20.0, 100.0, 92)
        val q = SignalProcessor(rc110)
        val sim = DeviceSim(93)
        q.feed(sim, 20.0, 2.0)
        q.startRockMeasurement()
        val noBg = q.feed(sim, 400.0, 15.0).last().rock!!.result!!
        assertThat(noBg.significant).isFalse()
        assertThat(noBg.netMicroSvH).isGreaterThan(withBg.netMicroSvH)
        assertThat(RockRanking.rank(listOf(noBg, withBg))).containsExactly(withBg, noBg).inOrder()
    }
}

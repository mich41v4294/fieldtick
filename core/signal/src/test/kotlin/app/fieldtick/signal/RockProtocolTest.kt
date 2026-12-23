package app.fieldtick.signal

import app.fieldtick.model.DetectorProfile
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RockProtocolTest {
    private val rc110 = DetectorProfile("RC-110", "SN110", 77.0)
    private val rc103 = DetectorProfile("RC-103", "SN103", 30.0)

    private fun SignalProcessor.feed(sim: DeviceSim, rate: Double, seconds: Double): List<SignalSnapshot> =
        (0 until (seconds * 2).toInt()).map { onSample(sim.next(rate))!! }

    /** Captures a background, then runs a protocol measurement with the rate given per second of measurement. */
    private fun protocolRun(
        profile: DetectorProfile = rc110,
        bg: Double = 10.0,
        seed: Long = 1,
        maxS: Double = 700.0,
        limits: RockProtocolLimits = RockProtocol.DEFAULT_LIMITS,
        capture: Boolean = true,
        rate: (Double) -> Double,
    ): Pair<RockResult, List<RockProgress>> {
        val sim = DeviceSim(seed, microSvHPerCps = 1.0 / profile.cpsPerMicroSvH)
        val p = SignalProcessor(profile)
        if (capture) p.startBackgroundCapture(0)
        p.feed(sim, bg, 65.0)
        assertThat(p.startRockMeasurement(RockProtocol.config(limits))).isTrue()
        val prog = ArrayList<RockProgress>()
        var t = 0.0
        while (t < maxS) {
            val s = p.onSample(sim.next(rate(t)))!!
            prog += s.rock!!
            if (s.rock.phase == RockPhase.SETTLED) break
            t += 0.5
        }
        return prog.last().result!! to prog
    }

    // ---- counting rule ---------------------------------------------------------------------------

    @Test
    fun hotRockCountsTheFullProtocolTimeNotJustThePrecisionTarget() {
        val (r, prog) = protocolRun { 800.0 }
        assertThat(r.settled).isTrue()
        // 3 % is reached in seconds at 800 cps, but the protocol counts ≥ 180 s *after* warm-up.
        assertThat(r.accumulatedMs).isAtLeast(180_000L)
        assertThat(r.accumulatedMs).isAtMost(183_000L)
        assertThat(r.durationMs).isGreaterThan(r.accumulatedMs)
        assertThat(prog.map { it.progress }.zipWithNext().all { (a, b) -> b >= a - 1e-6 }).isTrue()
        val a = RockProtocol.assess(RockProtocolSetup(), r, backgroundCapturedAtWallMs = r.startedAtWallMs - 1_000, spectrumSaved = true)
        assertThat(a.flags).isEmpty()
        assertThat(a.compliant).isTrue()
    }

    @Test
    fun weakRockOnSmallDetectorCountsPastMinimumUntilPrecisionOrLimit() {
        // RC-103 near background: 4 cps → 3 % needs ~280 s of counting.
        val (r, _) = protocolRun(rc103, bg = 3.0, seed = 5) { 4.0 }
        assertThat(r.settled).isTrue()
        assertThat(r.accumulatedMs).isGreaterThan(200_000L)
        assertThat(r.durationMs).isAtMost(600_000L + 21_000L)
        val a = RockProtocol.assess(RockProtocolSetup(), r, r.startedAtWallMs, spectrumSaved = true)
        assertThat(a.flags).doesNotContain(RockFlag.TOO_SHORT)
        assertThat(a.compliant).isTrue()
    }

    @Test
    fun timeLimitWithoutPrecisionIsFlaggedButStillCompliant() {
        val limits = RockProtocolLimits(maxDurationMs = 200_000, targetRelativeUncertainty = 0.005)
        val (r, _) = protocolRun(bg = 10.0, seed = 6, limits = limits) { 30.0 }
        val a = RockProtocol.assess(RockProtocolSetup(), r, r.startedAtWallMs, true, limits)
        assertThat(a.flags).contains(RockFlag.PRECISION_NOT_REACHED)
        assertThat(a.compliant).isTrue()
    }

    @Test
    fun stoppedEarlyIsTooShortAndNotCompliant() {
        val sim = DeviceSim(7)
        val p = SignalProcessor(rc110)
        p.startBackgroundCapture(0)
        p.feed(sim, 10.0, 65.0)
        p.startRockMeasurement(RockProtocol.config())
        p.feed(sim, 300.0, 60.0)
        val r = p.finishRockMeasurement()!!
        val a = RockProtocol.assess(RockProtocolSetup(), r, r.startedAtWallMs, true)
        assertThat(a.flags).contains(RockFlag.TOO_SHORT)
        assertThat(a.compliant).isFalse()
    }

    // ---- movement --------------------------------------------------------------------------------

    @Test
    fun steadyRockIsStableAndMovedRockIsDetected() {
        val (steady, _) = protocolRun(seed = 11) { 400.0 }
        assertThat(steady.stability).isNotNull()
        assertThat(steady.stability!!.moved()).isFalse()
        // Rock slips off the hot spot after 100 s: rate halves.
        val (moved, _) = protocolRun(seed = 12) { t -> if (t < 100) 400.0 else 200.0 }
        assertThat(moved.stability!!.moved()).isTrue()
        val a = RockProtocol.assess(RockProtocolSetup(), moved, moved.startedAtWallMs, true)
        assertThat(a.flags).contains(RockFlag.MOVED)
        assertThat(a.compliant).isFalse()
    }

    @Test
    fun stabilityHasNoFalseAlarmsAtBackgroundLevelsOrVeryHighRates() {
        for (seed in 20L until 30L) {
            val (low, _) = protocolRun(rc103, bg = 3.0, seed = seed, maxS = 200.0) { 3.5 }
            assertThat(low.stability?.moved() ?: false).isFalse()
        }
        val (high, _) = protocolRun(seed = 31) { 15_000.0 }
        assertThat(high.stability!!.moved()).isFalse()
    }

    @Test
    fun stabilityNeedsTwoBlocks() {
        val e = LongArray(10) { it * 500L }
        val c = DoubleArray(10) { 100.0 }
        val cr = LongArray(10) { if (it == 0) 0 else 500 }
        assertThat(RateStability.of(e, c, cr, 10, 1.0)).isNull()
    }

    // ---- background & setup flags ----------------------------------------------------------------

    @Test
    fun backgroundChecks() {
        val now = 10_000_000L
        assertThat(RockProtocol.checkBackground(BackgroundSource.UNKNOWN, null, now)).isEqualTo(BackgroundCheck.MISSING)
        assertThat(RockProtocol.checkBackground(BackgroundSource.AUTO, null, now)).isEqualTo(BackgroundCheck.AUTO_ONLY)
        assertThat(RockProtocol.checkBackground(BackgroundSource.CAPTURED, now - 29 * 60_000, now)).isEqualTo(BackgroundCheck.OK)
        assertThat(RockProtocol.checkBackground(BackgroundSource.CAPTURED, now - 31 * 60_000, now)).isEqualTo(BackgroundCheck.STALE)
    }

    @Test
    fun automaticBackgroundAndStaleBackgroundAreNotCompliant() {
        val (auto, _) = protocolRun(capture = false, seed = 40, bg = 10.0) { 300.0 }
        val a = RockProtocol.assess(RockProtocolSetup(), auto, null, true)
        assertThat(auto.backgroundSource).isEqualTo(BackgroundSource.AUTO)
        assertThat(a.flags).contains(RockFlag.BACKGROUND_NOT_CAPTURED)
        assertThat(a.compliant).isFalse()

        val (r, _) = protocolRun(seed = 41) { 300.0 }
        val stale = RockProtocol.assess(RockProtocolSetup(), r, r.startedAtWallMs - 45 * 60_000, true)
        assertThat(stale.flags).containsExactly(RockFlag.BACKGROUND_STALE)
    }

    @Test
    fun setupFlags() {
        val (r, _) = protocolRun(seed = 50) { 300.0 }
        val bgAt = r.startedAtWallMs
        val caseOn = RockProtocol.assess(RockProtocolSetup(caseOn = true), r, bgAt, true)
        assertThat(caseOn.flags).containsExactly(RockFlag.CASE_ON)
        assertThat(caseOn.compliant).isFalse()

        val notBagged = RockProtocol.assess(RockProtocolSetup(bagged = false), r, bgAt, true)
        assertThat(notBagged.flags).containsExactly(RockFlag.NOT_BAGGED)
        assertThat(notBagged.compliant).isTrue()

        val noSpectrum = RockProtocol.assess(RockProtocolSetup(), r, bgAt, spectrumSaved = false)
        assertThat(noSpectrum.flags).containsExactly(RockFlag.SPECTRUM_MISSING)
        // A detector without spectra is not penalised for having none.
        assertThat(RockProtocol.assess(RockProtocolSetup(supportsSpectrum = false), r, bgAt, false).flags).isEmpty()

        // Search found 2000 cps, but only ~300 cps were counted: probably not on the hot spot.
        assertThat(RockProtocol.assess(RockProtocolSetup(searchPeakCps = 2000.0), r, bgAt, true).flags).containsExactly(RockFlag.OFF_HOT_SPOT)
        assertThat(RockProtocol.assess(RockProtocolSetup(searchPeakCps = 350.0), r, bgAt, true).flags).isEmpty()
    }

    @Test
    fun backgroundLevelRockIsNotSignificantButCompliant() {
        val (r, _) = protocolRun(seed = 60, bg = 10.0) { 10.0 }
        val a = RockProtocol.assess(RockProtocolSetup(), r, r.startedAtWallMs, true)
        assertThat(a.flags).contains(RockFlag.NOT_SIGNIFICANT)
        assertThat(a.compliant).isTrue()
    }

    @Test
    fun flagMaskRoundTripsAndBitsAreStable() {
        val all = RockFlag.entries.toSet()
        assertThat(RockFlag.fromMask(RockFlag.toMask(all))).isEqualTo(all)
        assertThat(RockFlag.entries.map { it.bit }.toSet()).hasSize(RockFlag.entries.size)
        // Persisted values: never renumber.
        assertThat(RockFlag.CASE_ON.bit).isEqualTo(0)
        assertThat(RockFlag.MOVED.bit).isEqualTo(5)
        assertThat(RockFlag.OFF_HOT_SPOT.bit).isEqualTo(12)
        assertThat(RockFlag.toMask(listOf(RockFlag.CASE_ON, RockFlag.TOO_SHORT))).isEqualTo(0b10001)
    }

    // ---- normalisation across detectors ---------------------------------------------------------

    @Test
    fun sameRockOnRc110AndRc103GivesComparableProtocolScores() {
        // 1.5 µSv/h net at contact; backgrounds 0.12 µSv/h.
        val (a, _) = protocolRun(rc110, bg = 0.12 * 77, seed = 70) { 0.12 * 77 + 1.5 * 77 }
        val (b, _) = protocolRun(rc103, bg = 0.12 * 30, seed = 71) { 0.12 * 30 + 1.5 * 30 }
        assertThat(a.netCps).isGreaterThan(2 * b.netCps)
        assertThat(RockRanking.compare(a.score, b.score)).isEqualTo(RockComparison.INDISTINGUISHABLE)
        assertThat(a.netMicroSvH).isWithin(0.1).of(1.5)
        assertThat(b.netMicroSvH).isWithin(0.1).of(1.5)
    }

    // ---- planning & repeats ----------------------------------------------------------------------

    @Test
    fun countingPlan() {
        // 3 % needs 1111 counts.
        assertThat(CountingPlan.timeForRelativeUncertainty(10.0, 0.03)).isWithin(0.5).of(111.1)
        // Optimal split for a rock at 10× background: t_b ≈ 0.32 t_s → ~57 s for 180 s.
        assertThat(CountingPlan.optimalBackgroundTimeS(180.0, 100.0, 10.0)).isWithin(0.5).of(56.9)
        // 180 s on 20 cps gross over 10 cps background counted 60 s: σ_net/net = √(20/180 + 10/60)/10.
        assertThat(CountingPlan.netRelativeUncertainty(20.0, 180.0, 10.0, 60.0)).isWithin(1e-3).of(0.0527)
        assertThat(CountingPlan.netRelativeUncertainty(10.0, 180.0, 10.0, 60.0)).isEqualTo(Double.POSITIVE_INFINITY)
    }

    @Test
    fun repeatability() {
        val a = ComparableScore(2.0, 0.02, 10.0, 0.2)
        assertThat(RockRepeatability.compare(a, ComparableScore(2.2, 0.02, 11.0, 0.2))!!.reproducible).isTrue()
        val far = RockRepeatability.compare(a, ComparableScore(3.0, 0.02, 15.0, 0.2))!!
        assertThat(far.reproducible).isFalse()
        assertThat(far.relativeDifference).isWithin(1e-9).of(0.4)
        // Noisy weak rocks agree within 2σ even when the relative difference is large.
        assertThat(RockRepeatability.compare(ComparableScore(0.1, 0.05, null, null), ComparableScore(0.16, 0.05, null, null))!!.reproducible).isTrue()
        assertThat(RockRepeatability.compare(ComparableScore(0.0, 0.0, null, null), ComparableScore(0.0, 0.0, null, null))).isNull()
    }
}

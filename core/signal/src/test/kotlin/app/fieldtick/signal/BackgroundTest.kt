package app.fieldtick.signal

import app.fieldtick.model.DetectorProfile
import app.fieldtick.model.Sample
import app.fieldtick.model.chart.Series
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class BackgroundTest {
    private val rc110 = DetectorProfile("RC-110", "SN110", 77.0)
    private val cfg = SignalConfig()

    private fun BackgroundEstimator.feed(sim: DeviceSim, rate: Double, seconds: Int, hotspot: Boolean = false): BackgroundState? {
        var r: BackgroundState? = null
        repeat(seconds * 2) {
            val s = sim.next(rate)
            onSample(s, Stats.effectiveTimeS(s, cfg), hotspot)?.let { r = it }
        }
        return r
    }

    @Test
    fun unknownUntilEnoughHistory() {
        val est = BackgroundEstimator(rc110, cfg)
        val sim = DeviceSim(1)
        est.feed(sim, 20.0, 25)
        assertThat(est.estimate.source).isEqualTo(BackgroundSource.UNKNOWN)
        assertThat(est.estimate.isKnown).isFalse()
        est.feed(sim, 20.0, 30)
        assertThat(est.estimate.source).isEqualTo(BackgroundSource.AUTO)
    }

    @Test
    fun captureIsAccurateWithHonestUncertainty() {
        val pulls = ArrayList<Double>()
        val rel = ArrayList<Double>()
        for (seed in 1L..60L) {
            val est = BackgroundEstimator(rc110, cfg)
            val sim = DeviceSim(seed)
            est.feed(sim, 20.0, 40) // fill the device filter
            est.startCapture(sim.next(20.0).elapsedMs)
            val state = est.feed(sim, 20.0, 61)
            assertThat(state).isNotNull()
            assertThat(est.estimate.source).isEqualTo(BackgroundSource.CAPTURED)
            assertThat(state!!.detectorSerial).isEqualTo("SN110")
            assertThat(state.durationMs).isAtLeast(60_000L)
            assertThat(state.doseRateMicroSvH).isWithin(0.03).of(20.0 / 77.0)
            pulls += (state.cps - 20.0) / state.cpsSigma
            rel += state.cpsSigma / state.cps
        }
        // ~60 s (+ the 20 s device filter) at 20 cps → ≈ 2.7 % relative. Captures that contain a device
        // filter restart scatter more and are (conservatively) inflated.
        assertThat(Series.median(rel.toDoubleArray())).isWithin(0.005).of(0.027)
        assertThat(rel.max()).isLessThan(0.08)
        val meanPull = pulls.average()
        val rmsPull = kotlin.math.sqrt(pulls.sumOf { it * it } / pulls.size)
        assertThat(meanPull).isWithin(0.5).of(0.0)
        // σ must not be over-confident (rms pull ≲ 1.3); being somewhat conservative is fine.
        assertThat(rmsPull).isLessThan(1.3)
    }

    @Test
    fun captureIsRobustToAHotspotInsideTheWindowAndFlagsIt() {
        val values = ArrayList<Double>()
        for (seed in 1L..30L) {
            val est = BackgroundEstimator(rc110, cfg)
            val sim = DeviceSim(seed)
            est.feed(sim, 20.0, 40)
            est.startCapture(sim.next(20.0).elapsedMs)
            // Walked over a 10× spot for 12 s in the middle of the 60 s window (a plain mean gives ≈ 56 cps).
            est.feed(sim, 20.0, 20)
            est.feed(sim, 200.0, 12)
            val state = est.feed(sim, 20.0, 29)
            assertThat(state).isNotNull()
            assertThat(state!!.unsteady).isTrue()
            assertThat(state.chi2PerDof).isGreaterThan(5.0)
            assertThat(state.cps).isWithin(3.0).of(20.0)
            assertThat(state.doseRateMicroSvH).isWithin(0.04).of(20.0 / 77.0)
            values += state.cps
        }
        // Nearly unbiased on average (the clipping doesn't leave a systematic tail of the hotspot).
        assertThat(values.average()).isWithin(1.0).of(20.0)
    }

    @Test
    fun steadyCaptureIsAlmostNeverFlaggedUnsteady() {
        var flagged = 0
        val chi2 = ArrayList<Double>()
        for (seed in 100L..299L) {
            val est = BackgroundEstimator(rc110, cfg)
            val sim = DeviceSim(seed)
            est.feed(sim, 20.0, 40)
            est.startCapture(sim.next(20.0).elapsedMs)
            val state = est.feed(sim, 20.0, 61)!!
            if (state.unsteady) flagged++
            chi2 += state.chi2PerDof
        }
        assertThat(flagged).isAtMost(4) // ≤ 2 % false "unsteady" prompts
        assertThat(Series.median(chi2.toDoubleArray())).isWithin(0.6).of(1.0)
    }

    @Test
    fun captureProgressAndEarlyFinish() {
        val est = BackgroundEstimator(rc110, cfg)
        val sim = DeviceSim(5)
        est.feed(sim, 20.0, 30)
        est.startCapture(sim.next(20.0).elapsedMs)
        est.feed(sim, 20.0, 5)
        assertThat(est.captureProgress!!.progress).isWithin(0.03f).of(5f / 60f)
        // Too short → rejected, capture ends, nothing captured.
        assertThat(est.finishCaptureNow(0)).isNull()
        assertThat(est.captureProgress).isNull()
        assertThat(est.captured).isNull()
        est.startCapture(sim.next(20.0).elapsedMs)
        est.feed(sim, 20.0, 15)
        val st = est.finishCaptureNow(123)
        assertThat(st).isNotNull()
        assertThat(st!!.capturedWallMs).isEqualTo(123)
        assertThat(est.estimate.source).isEqualTo(BackgroundSource.CAPTURED)
        est.clearCaptured()
        assertThat(est.estimate.source).isEqualTo(BackgroundSource.AUTO)
    }

    @Test
    fun cancelCaptureKeepsPrevious() {
        val est = BackgroundEstimator(rc110, cfg)
        val sim = DeviceSim(6)
        est.startCapture(0)
        est.feed(sim, 20.0, 61)
        val before = est.captured
        est.startCapture(sim.next(20.0).elapsedMs)
        est.feed(sim, 60.0, 20)
        est.cancelCapture()
        assertThat(est.captured).isEqualTo(before)
    }

    @Test
    fun restoreOnlyForSameDetector() {
        val est = BackgroundEstimator(rc110, cfg)
        val other = BackgroundState("OTHER", "RC-103", 8.0, 0.3, 0.27, 0.01, 60_000, 0)
        assertThat(est.restore(other)).isFalse()
        assertThat(est.estimate.isKnown).isFalse()
        val mine = other.copy(detectorSerial = "SN110", cps = 20.0)
        assertThat(est.restore(mine)).isTrue()
        assertThat(est.estimate.source).isEqualTo(BackgroundSource.CAPTURED)
        assertThat(est.estimate.cps).isEqualTo(20.0)
        assertThat(est.restore(mine.copy(cps = Double.NaN))).isFalse()
    }

    @Test
    fun autoIsNearlyUnbiased() {
        val ests = (1L..40L).map { seed ->
            val est = BackgroundEstimator(rc110, cfg)
            est.feed(DeviceSim(seed), 20.0, 320)
            est.estimate
        }
        val mean = ests.map { it.cps }.average()
        assertThat(mean).isWithin(0.2).of(20.0) // < 1 % bias
        val pulls = ests.map { (it.cps - 20.0) / it.cpsSigma }
        val rms = kotlin.math.sqrt(pulls.sumOf { it * it } / pulls.size)
        assertThat(rms).isLessThan(1.5)
    }

    @Test
    fun autoIsRobustToShortHotspotAndFreezesDuringOne() {
        val est = BackgroundEstimator(rc110, cfg)
        val sim = DeviceSim(11)
        est.feed(sim, 20.0, 240)
        // 30 s at 10× without the hotspot flag: the median barely moves.
        est.feed(sim, 200.0, 30)
        est.feed(sim, 20.0, 30)
        assertThat(est.estimate.cps).isWithin(1.5).of(20.0)
        // While flagged as hotspot, hot samples are ignored entirely.
        val before = est.estimate.cps
        est.feed(sim, 200.0, 100, hotspot = true)
        assertThat(est.estimate.cps).isWithin(1e-9).of(before)
    }

    @Test
    fun freezeIsBoundedSoNewGroundReBaselines() {
        val est = BackgroundEstimator(rc110, cfg)
        val sim = DeviceSim(12)
        est.feed(sim, 20.0, 120)
        // Walked onto ground at 2× and the hotspot flag stays on: after autoFreezeMaxMs it adapts.
        est.feed(sim, 40.0, 120 + 300, hotspot = true)
        assertThat(est.estimate.cps).isWithin(3.0).of(40.0)
    }

    @Test
    fun resetAutoForgetsHistory() {
        val est = BackgroundEstimator(rc110, cfg)
        est.feed(DeviceSim(13), 20.0, 60)
        assertThat(est.estimate.isKnown).isTrue()
        est.resetAuto()
        assertThat(est.estimate.isKnown).isFalse()
    }

    @Test
    fun captureAcrossOutOfOrderStartIgnoresOlderSamples() {
        val est = BackgroundEstimator(rc110, cfg)
        est.startCapture(10_000)
        val s = Sample(5_000, 0, 20.0, 5.0, 0.26, 5.0)
        est.onSample(s, 20.0, false)
        assertThat(est.captureProgress!!.samples).isEqualTo(0)
    }

    @Test
    fun captureProgressMeanIgnoresInitialBurst() {
        val est = BackgroundEstimator(rc110, cfg)
        est.startCapture(0)
        // Two burst readings followed by steady ~23 cps: the live value must settle near 23, not the mean (~50).
        val rates = listOf(180.0, 200.0, 23.0, 22.0, 24.0, 23.0, 21.0, 25.0, 23.0)
        rates.forEachIndexed { i, r ->
            est.onSample(Sample((i + 1) * 1_000L, 0, r, 5.0, r / 77.0, 5.0), 20.0, false)
        }
        assertThat(est.captureProgress!!.meanCps).isWithin(1.5).of(23.0)
    }

    /**
     * Root cause of the "162-201 cps at the start of a capture" seen with the built-in simulator: its default
     * scenario has a 400 cps hotspot at t = 60-75 s of every 90 s cycle, and its device-style filter
     * (alpha 0.5 per 500 ms frame on large changes) leaves a decaying tail of 200, 160, 100, 60, 40 ... cps after
     * the hotspot. A capture that starts inside that tail is honest data, not an engine artefact; the final
     * background must still be the steady ~22 cps (outliers clipped) and the live estimate must settle.
     */
    @Test
    fun captureStartedInsideHotspotTailYieldsSteadyBackground() {
        val est = BackgroundEstimator(rc110, cfg)
        est.startCapture(0)
        val tail = listOf(201.0, 162.0, 100.0, 61.0, 41.0, 31.0)
        var result: BackgroundState? = null
        val steady = doubleArrayOf(22.0, 23.0, 21.0, 24.0, 22.0)
        for (i in 0 until 130) {
            val r = if (i < tail.size) tail[i] else steady[i % steady.size]
            val s = Sample((i + 1) * 500L, 0, r, 5.0, r / 77.0, 5.0)
            est.onSample(s, 5.0, false)?.let { result = it }
        }
        val bg = result!!
        assertThat(bg.cps).isWithin(1.5).of(22.5)
    }
}

package app.fieldtick.audiopulse

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class BuildingBlocksTest {
    private val fs = 48_000

    @Test
    fun pcm16DecoderKeepsAlignmentAcrossOddChunks() {
        val samples = shortArrayOf(0, 1, -1, 32767, -32768, 1234)
        val bytes = ByteArray(samples.size * 2)
        samples.forEachIndexed { i, v -> bytes[2 * i] = (v.toInt() and 0xFF).toByte(); bytes[2 * i + 1] = (v.toInt() shr 8).toByte() }
        val d = Pcm16Decoder()
        val out = d.decode(bytes.copyOfRange(0, 3)).toList() + d.decode(bytes.copyOfRange(3, 8)).toList() + d.decode(bytes.copyOfRange(8, 12)).toList()
        assertThat(out.map { (it * 32768).toInt() }).containsExactly(0, 1, -1, 32767, -32768, 1234).inOrder()
    }

    @Test
    fun noiseFloorEstimatesSigmaAndIgnoresPulses() {
        val g = Gaussian(java.util.Random(1))
        val floor = NoiseFloor(fs)
        repeat(fs * 2) { floor.add((1e-3 * g.next()).toFloat(), gated = false) }
        assertThat(floor.sigma.toDouble()).isWithin(1e-4).of(1e-3)
        // 0.3 FS pulses at 1000 cps (AC-coupled, so the baseline sinks by ≈ 0.03): the baseline restorer
        // removes the shift and gating + the low percentile the pulses. What remains is the random walk of
        // the pulses' coupling undershoots (≈ 0.004 each), real noise for the detector, still ≪ the pulses.
        val s = SyntheticSignal(fs, 2, Codec(noiseRms = 1e-3))
        s.add(PulseTrain(1_000.0, RectPulse(100e-6), amplitude = 0.3))
        val run = Run(fs, AudioPulseConfig.defaults(InputMode.WIRED_PULSES), s).seconds(3.0)
        assertThat(run.processor.noiseSigma.toDouble()).isLessThan(0.3 / 6 / 5)
    }

    @Test
    fun silenceDetectorFlagsDigitalSilenceAndRecovers() {
        val sd = SilenceDetector(fs)
        val zeros = FloatArray(fs / 10)
        repeat(20) { sd.add(zeros, zeros.size) }
        assertThat(sd.silent).isTrue()
        val noise = SyntheticSignal(fs, 3, Codec(noiseRms = 1e-4)).next(fs)
        sd.add(noise, noise.size)
        assertThat(sd.silent).isFalse()
    }

    @Test
    fun silentInputIsReportedInIntervals() {
        val out = ArrayList<IntervalResult>()
        val p = AudioPulseProcessor(fs, AudioPulseConfig.defaults(InputMode.WIRED_PULSES)) { out += it }
        val zeros = FloatArray(fs / 100)
        repeat(300) { p.process(zeros, zeros.size) }
        assertThat(out.last().silent).isTrue()
        assertThat(out.last().counts).isEqualTo(0)
    }

    @Test
    fun deadTimeCorrection() {
        assertThat(DeadTime.correct(100.0, 1e-3)).isWithin(1e-9).of(100.0 / 0.9)
        assertThat(DeadTime.correct(900.0, 1e-3)).isNull()
        assertThat(DeadTime.relativeError(100, 100.0, 0.0)).isWithin(1e-12).of(0.1)
        assertThat(DeadTime.relativeError(0, 0.0, 0.0)).isEqualTo(1.0)
        assertThat(DeadTime.correct(5.0, 0.012, DeadTimeModel.LIVE_TIME)).isEqualTo(5.0)
    }

    @Test
    fun calibratorFindsTheGapBetweenNoiseAndPulses() {
        val cfg = AudioPulseConfig.defaults(InputMode.WIRED_PULSES)
        val s = SyntheticSignal(fs, 8, Codec(noiseRms = 3e-4))
        s.add(PulseTrain(1.0, RectPulse(100e-6), amplitude = 0.05))
        val cal = ThresholdCalibrator(fs, cfg)
        while (!cal.done) cal.process(s.next(4800))
        val r = cal.result()
        println("calibrator: $r margin=${r.marginDb}")
        assertThat(r.verdict).isEqualTo(ThresholdCalibrator.Verdict.GOOD)
        assertThat(r.threshold).isGreaterThan(6 * 3e-4f)
        assertThat(r.threshold).isLessThan(0.05f)
        assertThat(r.pulses).isAtLeast(15)
    }

    @Test
    fun calibratorRaisesTheThresholdAboveHum() {
        // Hum just below the default threshold leaks false counts; the calibrated threshold doesn't.
        val cfg = AudioPulseConfig.defaults(InputMode.WIRED_PULSES)
        fun humSignal() = SyntheticSignal(fs, 17, Codec(noiseRms = 3e-4)).add(Hum(0.002))
        val default = Run(fs, cfg, humSignal()).seconds(30.0)
        val cal = ThresholdCalibrator(fs, cfg)
        val hs = humSignal()
        while (!cal.done) cal.process(hs.next(4800))
        val r = cal.result()
        val calibrated = Run(fs, cfg.copy(fixedThreshold = r.threshold), humSignal()).seconds(30.0)
        println("hum 0.002: default threshold ${default.processor.threshold} → ${default.counts} false counts; calibrated ${r.threshold} (${r.verdict}) → ${calibrated.counts}")
        assertThat(r.verdict).isEqualTo(ThresholdCalibrator.Verdict.NO_PULSES)
        assertThat(calibrated.counts).isEqualTo(0)
    }

    @Test
    fun calibratorReportsSilenceAndClipping() {
        val cfg = AudioPulseConfig.defaults(InputMode.WIRED_PULSES)
        val silent = ThresholdCalibrator(fs, cfg, durationS = 3.0)
        while (!silent.done) silent.process(FloatArray(4800))
        assertThat(silent.result().verdict).isEqualTo(ThresholdCalibrator.Verdict.SILENT)
        val loud = ThresholdCalibrator(fs, cfg, durationS = 5.0)
        val s = SyntheticSignal(fs, 4, Codec(noiseRms = 3e-4))
        s.add(PulseTrain(20.0, RectPulse(100e-6), amplitude = 1.5))
        while (!loud.done) loud.process(s.next(4800))
        assertThat(loud.result().verdict).isEqualTo(ThresholdCalibrator.Verdict.CLIPPING)
    }

    @Test
    fun scopeCapturesTheLastPulse() {
        val s = SyntheticSignal(fs, 6, Codec(noiseRms = 1e-4))
        s.add(PulseTrain(20.0, RectPulse(100e-6), amplitude = 0.3))
        val run = Run(fs, AudioPulseConfig.defaults(InputMode.WIRED_PULSES), s).seconds(3.0)
        val snap = run.processor.scope()
        assertThat(snap.pulse).isNotEmpty()
        assertThat(snap.pulse.max()).isGreaterThan(snap.threshold)
        assertThat(snap.overviewMax.max()).isGreaterThan(0.2f)
        assertThat(snap.overviewMin.size).isEqualTo(snap.overviewMax.size)
    }

    @Test
    fun tubePresetsAreSane() {
        assertThat(TubePresets.ALL.map { it.id }.toSet()).hasSize(TubePresets.ALL.size)
        assertThat(TubePresets.SBM_20.calibration.cpmPerMicroSvH).isWithin(0.01).of(175.43)
        assertThat(TubePresets.LND_7317.calibration.cpsPerMicroSvH).isWithin(0.01).of(334.0 / 60)
        TubePresets.ALL.forEach { assertThat(it.calibration.source).isNotEmpty() }
    }
}

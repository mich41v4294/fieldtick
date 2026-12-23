package app.fieldtick.audiopulse.ui

import app.fieldtick.audiopulse.AudioPulseConfig
import app.fieldtick.audiopulse.AudioPulseProcessor
import app.fieldtick.audiopulse.CalibrationPeak
import app.fieldtick.audiopulse.Codec
import app.fieldtick.audiopulse.EnergyCalibration
import app.fieldtick.audiopulse.FeedbackAction
import app.fieldtick.audiopulse.GammaSpectrumModel
import app.fieldtick.audiopulse.InputMode
import app.fieldtick.audiopulse.IntervalResult
import app.fieldtick.audiopulse.PeakFinder
import app.fieldtick.audiopulse.Polarity
import app.fieldtick.audiopulse.PulseTrain
import app.fieldtick.audiopulse.RectPulse
import app.fieldtick.audiopulse.RingingClick
import app.fieldtick.audiopulse.ShapedPulse
import app.fieldtick.audiopulse.Speech
import app.fieldtick.audiopulse.SyntheticSignal
import app.fieldtick.audiopulse.ThresholdCalibrator

/** Screen states built from the real DSP running on synthetic signals. */
object Samples {
    private const val FS = 48_000

    private fun run(config: AudioPulseConfig, signal: SyntheticSignal, seconds: Double): Pair<AudioPulseProcessor, IntervalResult> {
        var last: IntervalResult? = null
        val p = AudioPulseProcessor(FS, config) { last = it }
        val buf = FloatArray(FS / 100)
        repeat((seconds * 100).toInt()) { signal.fill(buf); p.process(buf, buf.size) }
        return p to last!!
    }

    private fun live(p: AudioPulseProcessor, r: IntervalResult) = LiveUi(
        scope = p.scope(), peakDbfs = r.level.peakDbfs, rmsDbfs = r.level.rmsDbfs, clipping = r.level.clippedSamples > 0,
        cps = r.correctedCps, cpsErrPct = r.relativeError * 100, polarity = r.polarity, silent = r.silent,
        feedbackDetected = r.feedbackSuspected, sampleRate = FS,
    )

    val inputs = listOf(
        InputOption(1, "USB-C to 3.5mm Headphone Jack Adapter", InputOptionKind.USB_ADAPTER, "48 kHz"),
        InputOption(2, "Built-in microphone", InputOptionKind.BUILT_IN_MIC, null),
        InputOption(3, "Scarlett Solo", InputOptionKind.USB_AUDIO_INTERFACE, "44.1–192 kHz"),
    )

    val wired: AudioPulseSetupUiState by lazy {
        val cfg = AudioPulseConfig.defaults(InputMode.WIRED_PULSES)
        val s = SyntheticSignal(FS, 3, Codec(noiseRms = 4e-4)).also { it.add(PulseTrain(12.0, RectPulse(100e-6), amplitude = 0.25, sourceDeadTimeS = 190e-6)) }
        val (p, r) = run(cfg, s, 4.0)
        AudioPulseSetupUiState(inputs = inputs, selectedInputId = 1, monitoring = true, live = live(p, r))
    }

    val calibrated: AudioPulseSetupUiState by lazy {
        val cfg = AudioPulseConfig.defaults(InputMode.WIRED_PULSES)
        val s = SyntheticSignal(FS, 8, Codec(noiseRms = 3e-4)).also { it.add(PulseTrain(1.0, RectPulse(100e-6), amplitude = 0.05)) }
        val cal = ThresholdCalibrator(FS, cfg)
        while (!cal.done) cal.process(s.next(4800))
        wired.copy(calibration = cal.result())
    }

    val acoustic: AudioPulseSetupUiState by lazy {
        val cfg = AudioPulseConfig.defaults(InputMode.ACOUSTIC)
        val s = SyntheticSignal(FS, 5, Codec(noiseRms = 5e-4, couplingHz = 80.0)).also {
            it.add(PulseTrain(3.0, RingingClick(3_200.0, 0.6e-3), amplitude = 0.3, amplitudeJitter = 0.1)); it.add(Speech(FS, 0.02))
        }
        val (p, r) = run(cfg, s, 4.0)
        AudioPulseSetupUiState(
            inputs = inputs, selectedInputId = 2, mode = InputMode.ACOUSTIC, polarity = Polarity.BOTH, thresholdSigma = 8.0,
            monitoring = true, live = live(p, r), feedbackAction = FeedbackAction.MUTE_TICKS, tubeId = "m4011",
        )
    }

    val spectrum: AudioPulseSetupUiState by lazy {
        val cfg = AudioPulseConfig.defaults(InputMode.PULSE_HEIGHT_SPECTRUM)
        val model = GammaSpectrumModel(listOf(GammaSpectrumModel.CS137, GammaSpectrumModel.K40))
        val s = SyntheticSignal(FS, 11, Codec(noiseRms = 2e-4)).also { it.add(PulseTrain(400.0, ShapedPulse(30e-6), sign = -1, amplitudes = { r -> model.sample(r) / 2_500.0 })) }
        val (p, r) = run(cfg, s, 30.0)
        val sp = p.spectrum()!!
        val p1 = PeakFinder.refine(sp.counts, 661.7 / 2500 * 1024, 60)!!.centroid
        val p2 = PeakFinder.refine(sp.counts, 1460.8 / 2500 * 1024, 45)!!.centroid
        val cal = EnergyCalibration.linear(CalibrationPeak(p1, 661.7), CalibrationPeak(p2, 1460.8))
        AudioPulseSetupUiState(
            inputs = inputs, selectedInputId = 3, mode = InputMode.PULSE_HEIGHT_SPECTRUM, thresholdSigma = 5.0, monitoring = true, live = live(p, r),
            pha = PhaUi(
                counts = sp.counts, seconds = sp.realTimeS, peak1 = PhaPeakUi(p1, 661.7, "Cs-137"), peak2 = PhaPeakUi(p2, 1460.8, "K-40"),
                calibration = cal.coefficients, pileUpPct = sp.pileUps * 100.0 / (sp.pileUps + sp.accepted),
            ),
        )
    }

    val permission = AudioPulseSetupUiState(permission = MicPermission.NOT_ASKED, inputs = inputs, selectedInputId = 1)
    val calibrating get() = wired.copy(calibrationProgress = 0.4, feedbackAction = FeedbackAction.WARN)
    val silent get() = wired.copy(live = wired.live.copy(silent = true, cps = null, rmsDbfs = -150.0, peakDbfs = -150.0))
}

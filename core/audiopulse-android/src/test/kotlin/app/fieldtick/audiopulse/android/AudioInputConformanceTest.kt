package app.fieldtick.audiopulse.android

import app.fieldtick.audiopulse.AudioPulseConfig
import app.fieldtick.audiopulse.Codec
import app.fieldtick.audiopulse.GammaSpectrumModel
import app.fieldtick.audiopulse.InputMode
import app.fieldtick.audiopulse.PcmBlock
import app.fieldtick.audiopulse.PcmSource
import app.fieldtick.audiopulse.PcmSourceEvent
import app.fieldtick.audiopulse.PulseTrain
import app.fieldtick.audiopulse.RectPulse
import app.fieldtick.audiopulse.RingingClick
import app.fieldtick.audiopulse.ShapedPulse
import app.fieldtick.audiopulse.SyntheticSignal
import app.fieldtick.audiopulse.TubePresets
import app.fieldtick.detector.Advertisement
import app.fieldtick.detector.DetectorClock
import app.fieldtick.detector.DetectorDriver
import app.fieldtick.detector.DiscoveredEndpoint
import app.fieldtick.detector.testkit.DetectorConformanceSuite
import app.fieldtick.detector.testkit.SimulatedDetector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Synthetic PCM on virtual time: one block every [blockMs] in the test's scope, rendered by the same
 * generator the DSP tests use. [truncateNext] simulates an overrun (half a block missing).
 */
class FakePcmSource(
    private val scope: CoroutineScope,
    val signal: SyntheticSignal,
    private val blockMs: Long = 100,
) : PcmSource {
    override val sampleRate = signal.sampleRate
    override val inputName = "Synthetic input"
    override val inputKey = "synthetic"
    override val simulated = true
    override val details = mapOf("source" to "synthetic")
    @Volatile var truncateNext = false
    @Volatile var stopped = false
    private var job: Job? = null
    private var frame = 0L
    private var events: (PcmSourceEvent) -> Unit = {}

    override fun start(sink: (PcmBlock) -> Unit, events: (PcmSourceEvent) -> Unit) {
        this.events = events
        val n = (sampleRate * blockMs / 1000).toInt()
        job = scope.launch {
            while (isActive && !stopped) {
                delay(blockMs)
                val buf = signal.next(n)
                if (truncateNext) {
                    truncateNext = false
                    sink(PcmBlock(buf, n / 2, frame))
                    frame += n
                    continue
                }
                val lost = if (frame > 0 && frameGap > 0) frameGap.also { frameGap = 0 } else 0
                sink(PcmBlock(buf, n, frame, lostFrames = lost))
                frame += n + lost
            }
        }
    }

    private var frameGap = 0L

    /** The input disappears (unplugged adapter). */
    fun unplug() { events(PcmSourceEvent.Lost("unplugged")); stop() }

    override fun stop() { stopped = true; job?.cancel() }
}

/** A detector on an audio input for the conformance kit. */
class AudioSimulatedDetector(scope: CoroutineScope, mode: InputMode, cps: Double = 20.0, seed: Long = 1) : SimulatedDetector {
    val signal = SyntheticSignal(48_000, seed, Codec(noiseRms = 3e-4, oversample = 2)).also {
        when (mode) {
            InputMode.WIRED_PULSES -> it.add(PulseTrain(cps, RectPulse(100e-6), amplitude = 0.3, sourceDeadTimeS = 190e-6))
            InputMode.ACOUSTIC -> it.add(PulseTrain(cps, RingingClick(3_200.0, 0.6e-3), amplitude = 0.15, amplitudeJitter = 0.1))
            InputMode.PULSE_HEIGHT_SPECTRUM -> {
                val model = GammaSpectrumModel(listOf(GammaSpectrumModel.CS137, GammaSpectrumModel.K40))
                it.add(PulseTrain(cps, ShapedPulse(30e-6), sign = -1, amplitudes = { r -> model.sample(r) / 2_500.0 }))
            }
        }
    }
    val source = FakePcmSource(scope, signal)
    override val transport = AudioInputTransport(
        source,
        AudioInputSettings(
            AudioPulseConfig.defaults(mode).copy(calibration = TubePresets.SBM_20.calibration), TubePresets.SBM_20,
            // A 1.5" NaI-class sensitivity, for the test only.
            scintillatorSensitivity = if (mode == InputMode.PULSE_HEIGHT_SPECTRUM) 200.0 else null,
        ),
    )
    override val advertisement: Advertisement? = null
    override val endpoint: DiscoveredEndpoint = DiscoveredEndpoint.Audio(source.inputKey, source.inputName, listOf(source.sampleRate))
    override val trueCps = cps
    override fun dropLink() = source.unplug()
    override fun injectGarbage(bytes: ByteArray) = transport.inject(bytes)
    override fun truncateNextFrame(): Boolean { source.truncateNext = true; return true }
}

/**
 * The full conformance kit per mode. Subset: the BLE advertisement test runs in its "never claims a
 * BLE device" form ([discoveredByBleScan] = false), because an audio input has no advertisement.
 * Everything else (handshake, honesty of readings vs capabilities, units, commands, diagnostics,
 * link loss, abort, garbage and truncated input, close) runs unchanged.
 */
class AudioInputWiredConformanceTest : DetectorConformanceSuite() {
    override val driver: DetectorDriver = AudioInputDriver()
    override val discoveredByBleScan = false
    override fun newDetector(clock: DetectorClock, scope: CoroutineScope) = AudioSimulatedDetector(scope, InputMode.WIRED_PULSES)
}

class AudioInputAcousticConformanceTest : DetectorConformanceSuite() {
    override val driver: DetectorDriver = AudioInputDriver()
    override val discoveredByBleScan = false
    override fun newDetector(clock: DetectorClock, scope: CoroutineScope) = AudioSimulatedDetector(scope, InputMode.ACOUSTIC, cps = 3.0, seed = 2)
}

class AudioInputSpectrumConformanceTest : DetectorConformanceSuite() {
    override val driver: DetectorDriver = AudioInputDriver()
    override val discoveredByBleScan = false
    override fun newDetector(clock: DetectorClock, scope: CoroutineScope) = AudioSimulatedDetector(scope, InputMode.PULSE_HEIGHT_SPECTRUM, cps = 50.0, seed = 3)
}

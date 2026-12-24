package app.fieldtick.audiopulse.android

import app.fieldtick.audiopulse.AudioPulseConfig
import app.fieldtick.audiopulse.CountCalibration
import app.fieldtick.audiopulse.InputMode
import app.fieldtick.audiopulse.Pcm16Decoder
import app.fieldtick.audiopulse.PcmBlock
import app.fieldtick.audiopulse.PcmSource
import app.fieldtick.audiopulse.TubePreset
import app.fieldtick.audiopulse.TubePresets
import app.fieldtick.detector.Channel
import app.fieldtick.detector.DetectorLinkLostException
import app.fieldtick.detector.DetectorRejectedException
import app.fieldtick.detector.DetectorTransport
import app.fieldtick.detector.InboundPacket
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.TransportEvent
import java.util.concurrent.CopyOnWriteArrayList

/**
 * What the user set up for one audio-input session (the setup screen's result).
 *
 * @property processing the DSP configuration (mode, polarity, threshold, dead time, calibration …).
 * @property tube the picked tube preset, if any (null = custom factor in [processing]). Counting modes only.
 * @property label user-visible name of the counter ("MightyOhm kit", "GMC-320 speaker"); also part of
 *   the storage key, so backgrounds of two counters on the same adapter don't mix.
 * @property scintillatorSensitivity spectrum mode: the scintillator's Cs-137 sensitivity, cps per
 *   µSv/h, entered by the user (datasheet, or a comparison with a calibrated meter). There is no safe
 *   default: a Geiger factor would turn a scintillator's background into false alarms, a guess the
 *   other way would under-report. Without it a spectrum session refuses to start.
 */
data class AudioInputSettings(
    val processing: AudioPulseConfig = AudioPulseConfig.defaults(InputMode.WIRED_PULSES),
    val tube: TubePreset? = TubePresets.DEFAULT,
    val label: String = "",
    val scintillatorSensitivity: Double? = null,
) {
    init { require(scintillatorSensitivity == null || (scintillatorSensitivity.isFinite() && scintillatorSensitivity > 0)) { "sensitivity must be > 0" } }

    val spectrumMode: Boolean get() = processing.mode == InputMode.PULSE_HEIGHT_SPECTRUM

    /** The conversion actually used: the tube/custom factor, or the scintillator sensitivity in spectrum mode. */
    val effectiveCalibration: CountCalibration?
        get() = if (spectrumMode) scintillatorSensitivity?.let { CountCalibration(it, source = "user: scintillator sensitivity (Cs-137)") }
        else processing.calibration
}

/**
 * Self-sourcing [DetectorTransport] adapter for audio input on WP-0's [LinkProfile.AudioInput].
 *
 * The audio driver pulls PCM from the [source] it finds in this object and never writes or reads
 * bytes over [Channel.Stream]:
 * - [write]/[read] fail with [DetectorRejectedException];
 * - [setLinkListener] carries [TransportEvent.Disconnected] when the input is lost ([drop]).
 *
 * Fault injection for tests mirrors `LoopbackGattTransport`: [inject] delivers raw 16-bit PCM bytes
 * as an extra block.
 */
class AudioInputTransport(
    val source: PcmSource,
    val settings: AudioInputSettings = AudioInputSettings(),
) : DetectorTransport {
    override val link: LinkProfile.AudioInput = LinkProfile.AudioInput("Audio input", sampleRateHz = source.sampleRate)

    private var linkListener: (TransportEvent) -> Unit = {}
    /** Additional observers (the session) without replacing the driver's concrete transport listener. */
    private val additionalLinkListeners = CopyOnWriteArrayList<(TransportEvent) -> Unit>()
    @Volatile var disconnectedReason: String? = null
        private set

    /** Installed by the connection: where injected PCM goes (the same sink as the source's blocks). */
    @Volatile internal var injectSink: ((PcmBlock) -> Unit)? = null
    private val decoder = Pcm16Decoder()

    override fun setInboundHandler(handler: (InboundPacket) -> Unit) {
        // Audio has no inbound packets; the connection reads [source].
    }

    override fun setLinkListener(listener: (TransportEvent) -> Unit) { linkListener = listener }

    /** Adds a session observer while preserving the driver's [setLinkListener] callback. */
    fun addLinkListener(listener: (TransportEvent) -> Unit) {
        additionalLinkListeners += listener
    }

    override suspend fun write(data: ByteArray, channel: Channel) {
        disconnectedReason?.let { throw DetectorLinkLostException(it) }
        throw DetectorRejectedException("the audio input cannot be written to")
    }

    override suspend fun read(channel: Channel): ByteArray {
        disconnectedReason?.let { throw DetectorLinkLostException(it) }
        throw DetectorRejectedException("the audio input has no readable channel")
    }

    /** The input is gone. [event] defaults to a disconnect for conformance/fault-injection callers. */
    fun drop(reason: String = "audio input lost", event: TransportEvent = TransportEvent.Disconnected(reason)) {
        if (disconnectedReason != null) return
        disconnectedReason = reason
        linkListener(event)
        additionalLinkListeners.forEach { it(event) }
    }

    /** Test hook: delivers [bytes] as 16-bit LE PCM through the connection's sink. */
    fun inject(bytes: ByteArray) {
        if (disconnectedReason != null) return
        val samples = decoder.decode(bytes)
        if (samples.isNotEmpty()) injectSink?.invoke(PcmBlock(samples, startFrame = -1))
    }
}

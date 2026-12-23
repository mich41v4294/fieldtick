package app.fieldtick.audiopulse.android

import app.fieldtick.audiopulse.AudioPulseConfig
import app.fieldtick.audiopulse.CountCalibration
import app.fieldtick.audiopulse.InputMode
import app.fieldtick.audiopulse.Pcm16Decoder
import app.fieldtick.audiopulse.PcmBlock
import app.fieldtick.audiopulse.PcmSource
import app.fieldtick.audiopulse.TubePreset
import app.fieldtick.audiopulse.TubePresets
import app.fieldtick.detector.CharacteristicRole
import app.fieldtick.detector.CharacteristicSpec
import app.fieldtick.detector.DetectorLinkLostException
import app.fieldtick.detector.DetectorRejectedException
import app.fieldtick.detector.DetectorTransport
import app.fieldtick.detector.GattProfile
import app.fieldtick.detector.InboundPacket
import app.fieldtick.detector.SubscribeMode
import app.fieldtick.detector.TransportEvent
import app.fieldtick.detector.WriteType
import java.util.UUID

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
 * **Adapter** that lets the audio input pass through today's GATT-shaped [DetectorTransport] API.
 *
 * The audio driver is *self-sourcing*: it pulls PCM from the [source] it finds in this object and
 * never writes or subscribes. Everything GATT about this class is a placeholder:
 * - [profile] is [PLACEHOLDER_PROFILE], a valid but never-connected profile (so registries and the
 *   conformance kit that read `gattProfile` keep working);
 * - [write]/[read] fail with [DetectorRejectedException];
 * - [setLinkListener] carries the one real link event, [TransportEvent.Disconnected], when the input
 *   is lost ([drop]).
 *
 * WP-0 replaces this with a `LinkProfile.AudioIn(settings)` and a transport that hands the driver a
 * [PcmSource] directly; see docs/drivers/AUDIO_INPUT.md, "What WP-0 should generalise".
 *
 * Fault injection for tests mirrors `LoopbackGattTransport`: [inject] delivers raw 16-bit PCM bytes
 * as an extra block.
 */
class AudioInputTransport(
    val source: PcmSource,
    val settings: AudioInputSettings = AudioInputSettings(),
) : DetectorTransport {
    override val profile: GattProfile = PLACEHOLDER_PROFILE
    override val mtu: Int = 23

    private var linkListener: (TransportEvent) -> Unit = {}
    @Volatile var disconnectedReason: String? = null
        private set

    /** Installed by the connection: where injected PCM goes (the same sink as the source's blocks). */
    @Volatile internal var injectSink: ((PcmBlock) -> Unit)? = null
    private val decoder = Pcm16Decoder()

    override fun setInboundHandler(handler: (InboundPacket) -> Unit) {
        // Audio has no inbound packets; the connection reads [source].
    }

    override fun setLinkListener(listener: (TransportEvent) -> Unit) { linkListener = listener }

    override suspend fun write(data: ByteArray, characteristic: UUID) {
        disconnectedReason?.let { throw DetectorLinkLostException(it) }
        throw DetectorRejectedException("the audio input cannot be written to")
    }

    override suspend fun read(characteristic: UUID): ByteArray {
        disconnectedReason?.let { throw DetectorLinkLostException(it) }
        throw DetectorRejectedException("the audio input has no characteristics")
    }

    /** The input is gone: the connection gets [TransportEvent.Disconnected]. */
    fun drop(reason: String = "audio input lost") {
        if (disconnectedReason != null) return
        disconnectedReason = reason
        linkListener(TransportEvent.Disconnected(reason))
    }

    /** Test hook: delivers [bytes] as 16-bit LE PCM through the connection's sink. */
    fun inject(bytes: ByteArray) {
        if (disconnectedReason != null) return
        val samples = decoder.decode(bytes)
        if (samples.isNotEmpty()) injectSink?.invoke(PcmBlock(samples, startFrame = -1))
    }

    companion object {
        /** Never connected: present only because `DetectorDriver.gattProfile` is not optional before WP-0. */
        val PLACEHOLDER_PROFILE = GattProfile(
            name = "Audio input (no GATT)",
            serviceUuid = UUID.fromString("00000000-0000-0000-0000-00000000a0d1"),
            characteristics = listOf(
                CharacteristicSpec(UUID.fromString("00000000-0000-0000-0000-00000000a0d2"), setOf(CharacteristicRole.WRITE), writeType = WriteType.WITHOUT_RESPONSE, label = "unused"),
                CharacteristicSpec(UUID.fromString("00000000-0000-0000-0000-00000000a0d3"), setOf(CharacteristicRole.INBOUND), subscribe = SubscribeMode.NOTIFY, label = "unused"),
            ),
        )
    }
}

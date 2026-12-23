package app.fieldtick.audiopulse

/**
 * A block of mono PCM samples in full-scale floats (−1..1), as captured.
 *
 * @property samples the buffer; only the first [size] samples are valid. Owned by the producer: a
 *   consumer that keeps samples beyond the callback must copy them.
 * @property startFrame index of the first sample in the source's timeline (frames since capture start).
 *   Consecutive blocks are contiguous unless [lostFrames] > 0.
 * @property lostFrames frames the source dropped **before** this block (overrun, glitch). The consumer
 *   treats the gap as dead time and resets its per-pulse state.
 */
class PcmBlock(
    val samples: FloatArray,
    val size: Int = samples.size,
    val startFrame: Long,
    val lostFrames: Long = 0,
) {
    init {
        require(size in 0..samples.size) { "size $size outside buffer" }
        require(lostFrames >= 0) { "lostFrames < 0" }
    }
}

/** Why a [PcmSource] stopped or what it noticed. */
sealed interface PcmSourceEvent {
    /** The input is gone (unplugged USB adapter, revoked permission, dead audio server). Terminal. */
    data class Lost(val reason: String) : PcmSourceEvent

    /** The platform silences this client (mic privacy toggle, another app holds the mic). */
    data class Silenced(val silenced: Boolean) : PcmSourceEvent

    /** The input route changed (e.g. a headset was plugged in and replaced the built-in mic). */
    data class RouteChanged(val inputName: String) : PcmSourceEvent
}

/**
 * Mono PCM producer: Android `AudioRecord` in production, a synthetic generator in tests.
 *
 * Contract:
 * - [start] begins delivery; blocks arrive **in order** on the source's own thread (or coroutine),
 *   one call per block. The sink must not block: it runs the DSP and hands results off.
 * - After [PcmSourceEvent.Lost] no more blocks arrive.
 * - [stop] is idempotent; no callbacks are made after it returns.
 */
interface PcmSource {
    /** Actual capture rate, Hz (may differ from what was requested). */
    val sampleRate: Int

    /** Human-readable input name ("USB-C to 3.5mm adapter", "Built-in microphone"). */
    val inputName: String

    /** Stable, non-personal key of the input kind ("usb-headset", "builtin-mic"), for storage keys. */
    val inputKey: String get() = "input"

    /** True for synthetic sources (demo, tests). */
    val simulated: Boolean get() = false

    /** Facts for diagnostics (audio source, requested vs actual rate, encoding …), key → value. */
    val details: Map<String, String> get() = emptyMap()

    /**
     * The capture frame that was (or will be) at the microphone at [monotonicNanos]
     * (`System.nanoTime` / `SystemClock.elapsedRealtimeNanos` base as documented by the source), or null
     * if unknown. Used to map our own tick times onto the capture timeline.
     */
    fun frameAt(monotonicNanos: Long): Long? = null

    fun start(sink: (PcmBlock) -> Unit, events: (PcmSourceEvent) -> Unit)

    fun stop()
}

/**
 * Decodes 16-bit little-endian PCM bytes into floats, keeping an odd trailing byte for the next call,
 * so arbitrary byte chunking never shifts the sample alignment.
 */
class Pcm16Decoder {
    private var pending: Int = -1

    /** Decodes [bytes] into a new array of samples (−1..1). */
    fun decode(bytes: ByteArray): FloatArray {
        var i = 0
        val total = bytes.size + if (pending >= 0) 1 else 0
        val out = FloatArray(total / 2)
        var o = 0
        if (pending >= 0 && bytes.isNotEmpty()) {
            out[o++] = toFloat(pending, bytes[0].toInt() and 0xFF)
            pending = -1
            i = 1
        }
        while (i + 1 < bytes.size) {
            out[o++] = toFloat(bytes[i].toInt() and 0xFF, bytes[i + 1].toInt() and 0xFF)
            i += 2
        }
        if (i < bytes.size) pending = bytes[i].toInt() and 0xFF
        return if (o == out.size) out else out.copyOf(o)
    }

    private fun toFloat(lo: Int, hi: Int): Float = ((hi shl 8) or lo).toShort() / 32768f
}

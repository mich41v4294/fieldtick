package app.fieldtick.detector.raysid

import app.fieldtick.detector.framing.FramerOutput
import app.fieldtick.detector.framing.StreamFramer
import app.fieldtick.detector.raysid.RaysidProtocol.u8

/**
 * Reassembles Raysid frames from the notification byte stream. There is no sync word, so a frame
 * start is recognised as `[plausible length][known type]` (plus a plausible header for spectra),
 * and frames with a checksum (CPS, spectrum) must pass it. On failure one byte is dropped and the
 * scan restarts, so a false start inside data or garbage costs latency, never a wedge. An
 * incomplete frame is abandoned as soon as a complete checksummed frame is found after it, so a
 * truncated 257-byte spectrum fragment can't hold back the CPS frames behind it. Consecutive
 * dropped bytes are reported as one [FramerOutput.Discarded].
 *
 * Status, meta and the unknown 0x03/0x06 frames carry no documented checksum. They are accepted
 * only when the two bytes after them look like the start of another frame (so they wait for the
 * next notification), which keeps a false start in noise from swallowing the real frames behind
 * it; the parsers range-check them as well.
 */
class RaysidFramer : StreamFramer {
    private class Rule(val lengths: IntRange, val zeroMeans256: Boolean = false, val check: ((ByteArray) -> Boolean)? = null, val header: (ByteArray) -> Boolean = { true })

    private val rules: Map<Int, Rule> = buildMap {
        put(RaysidProtocol.T_CPS, Rule(12..80, check = RaysidProtocol::cpsChecksumOk))
        val spectrum = Rule(10..255, zeroMeans256 = true, check = RaysidProtocol::spectrumChecksumOk,
            header = { b -> b.size < 4 || RaysidProtocol.u16(b, 2) <= RaysidProtocol.MAX_START_CHANNEL })
        RaysidProtocol.SPECTRUM_TYPES.forEach { put(it, spectrum) }
        put(RaysidProtocol.T_STATUS, Rule(5..40))
        put(RaysidProtocol.T_META, Rule(16..64))
        put(RaysidProtocol.T_UNKNOWN_03, Rule(2..64))
        put(RaysidProtocol.T_UNKNOWN_06, Rule(2..64))
    }

    private var buf = ByteArray(0)
    private val dropped = java.io.ByteArrayOutputStream()

    /** Bytes waiting for the rest of a frame. */
    val pending: Int get() = buf.size

    override fun reset() { buf = ByteArray(0); dropped.reset() }

    private fun startsFrame(at: Int): Boolean {
        val l = u8(buf, at)
        val rule = rules[u8(buf, at + 1)] ?: return false
        return l in rule.lengths || (l == 0 && rule.zeroMeans256)
    }

    private fun completeCheckedFrameAt(at: Int): Boolean {
        val l = u8(buf, at)
        val rule = rules[u8(buf, at + 1)] ?: return false
        val check = rule.check ?: return false
        if (!(l in rule.lengths || (l == 0 && rule.zeroMeans256))) return false
        val size = RaysidProtocol.frameSize(l)
        if (buf.size - at < size) return false
        val frame = buf.copyOfRange(at, at + size)
        return rule.header(frame) && runCatching { check(frame) }.getOrDefault(false)
    }

    override fun feed(bytes: ByteArray): List<FramerOutput> {
        buf += bytes
        val out = ArrayList<FramerOutput>()
        var reason = ""
        fun flushDropped() {
            if (dropped.size() > 0) { out += FramerOutput.Discarded(dropped.toByteArray(), reason); dropped.reset() }
        }
        fun drop(why: String) {
            if (dropped.size() == 0) reason = why
            dropped.write(buf[0].toInt())
            buf = buf.copyOfRange(1, buf.size)
        }
        while (buf.size >= 2) {
            val l = u8(buf, 0)
            val rule = rules[u8(buf, 1)]
            val plausible = rule != null && (l in rule.lengths || (l == 0 && rule.zeroMeans256))
            if (!plausible || !rule!!.header(buf)) { drop("no frame start"); continue }
            val size = RaysidProtocol.frameSize(l)
            if (buf.size < size) {
                // A long frame that never completes (truncated fragment, false start in noise) must
                // not hold back the frames queued behind it: if a complete checksummed frame starts
                // later in the buffer, the incomplete one is given up.
                val later = (1..buf.size - 2).firstOrNull(::completeCheckedFrameAt) ?: break
                repeat(later) { drop("incomplete frame superseded") }
                continue
            }
            val frame = buf.copyOf(size)
            if (rule.check != null) {
                if (!runCatching { rule.check.invoke(frame) }.getOrDefault(false)) { drop("checksum"); continue }
            } else {
                if (buf.size < size + 2) break // need the next frame's start as confirmation
                if (!startsFrame(size)) { drop("unconfirmed frame"); continue }
            }
            flushDropped()
            out += FramerOutput.Frame(frame)
            buf = buf.copyOfRange(size, buf.size)
        }
        flushDropped()
        return out
    }
}

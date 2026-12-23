package app.fieldtick.detector.raysid

import app.fieldtick.detector.framing.FramerOutput
import app.fieldtick.detector.framing.StreamFramer
import app.fieldtick.detector.raysid.RaysidProtocol.u8

/**
 * Reassembles Raysid frames from the notification byte stream. There is no sync word, but every
 * frame ends with a 24-bit checksum ([RaysidProtocol.checksumOk]), so a frame is accepted only when
 * `[size][type≠0] … [checksum]` adds up; on failure one byte is dropped and the scan restarts.
 * Frames may span notifications or share them.
 *
 * Some firmware sends one extra byte between frames, and its value differs between firmware and
 * even power cycles (0x10, 0x55, 0x72 and 0x84 have been reported), so instead of learning it the
 * first byte dropped right after a frame is counted as that delimiter ([delimiterBytes],
 * [lastDelimiter]) and not reported as discarded. Everything else dropped is reported as one
 * [FramerOutput.Discarded] per run.
 *
 * An incomplete frame is abandoned as soon as a complete valid frame is found after it, so a false
 * start (a delimiter read as a length, garbage) or a truncated 256-byte spectrum fragment can't
 * hold back the frames queued behind it.
 */
class RaysidFramer : StreamFramer {
    private var buf = ByteArray(0)
    private val dropped = java.io.ByteArrayOutputStream()
    private var afterFrame = false

    /** Bytes waiting for the rest of a frame. */
    val pending: Int get() = buf.size
    /** Inter-frame delimiter bytes skipped so far. */
    var delimiterBytes = 0L
        private set
    /** The last delimiter value seen, for diagnostics. */
    var lastDelimiter: Int? = null
        private set

    override fun reset() { buf = ByteArray(0); dropped.reset(); afterFrame = false }

    /** Declared size of a frame starting at [at], or null if it can't be a frame start. */
    private fun sizeAt(at: Int): Int? {
        val l = u8(buf, at)
        val type = u8(buf, at + 1)
        if (type == 0) return null
        val spectrum = type in RaysidProtocol.SPECTRUM_TYPES
        if (l == 0 && !spectrum) return null
        val size = RaysidProtocol.frameSize(l)
        if (size < RaysidProtocol.MIN_FRAME) return null
        if (spectrum && (size < 7 + RaysidProtocol.CHECKSUM_BYTES || (buf.size - at >= 4 && RaysidProtocol.u16(buf, at + 2) > RaysidProtocol.MAX_START_CHANNEL))) return null
        return size
    }

    private fun completeAt(at: Int): Boolean {
        val size = sizeAt(at) ?: return false
        return buf.size - at >= size && RaysidProtocol.checksumOk(buf, at, size)
    }

    override fun feed(bytes: ByteArray): List<FramerOutput> {
        buf += bytes
        val out = ArrayList<FramerOutput>()
        var reason = ""
        fun flushDropped() {
            if (dropped.size() > 0) { out += FramerOutput.Discarded(dropped.toByteArray(), reason); dropped.reset() }
        }
        fun drop(why: String) {
            val b = u8(buf, 0)
            if (afterFrame) {
                delimiterBytes++
                lastDelimiter = b
            } else {
                if (dropped.size() == 0) reason = why
                dropped.write(b)
            }
            afterFrame = false
            buf = buf.copyOfRange(1, buf.size)
        }
        while (buf.size >= 2) {
            val size = sizeAt(0)
            if (size == null) { drop("no frame start"); continue }
            if (buf.size < size) {
                // A long frame that never completes must not hold back the frames queued behind it.
                val later = (1..buf.size - 2).firstOrNull(::completeAt) ?: break
                repeat(later) { drop("incomplete frame superseded") }
                continue
            }
            if (!RaysidProtocol.checksumOk(buf, 0, size)) { drop("checksum"); continue }
            flushDropped()
            out += FramerOutput.Frame(buf.copyOf(size))
            buf = buf.copyOfRange(size, buf.size)
            afterFrame = true
        }
        flushDropped()
        return out
    }
}

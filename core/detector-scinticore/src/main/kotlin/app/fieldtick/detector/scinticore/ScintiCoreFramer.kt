package app.fieldtick.detector.scinticore

import app.fieldtick.detector.framing.FramerOutput
import app.fieldtick.detector.framing.StreamFramer

/**
 * Reassembles ScintiCore DPU frames (`$CMD…`) from the inbound byte stream.
 *
 * The protocol has no length field: the frame size follows from the 3-letter header —
 * [ScintiCoreProtocol.CMD_RHB] is the only 518-byte bulk frame, everything else is 16 bytes.
 * A frame is accepted when its `'$'` sync, its upper-case ASCII header and its trailing `'\n'`
 * line up; anything else is dropped byte-by-byte and scanning restarts, so a false sync inside
 * histogram payload data (a u32 count can contain `'$'` or `'\n'`) cannot wedge the stream.
 *
 * Checksums are deliberately *not* enforced here: firmware v0.1 computes the checksum of standard
 * frames over two stale bytes (see [ScintiCoreProtocol]), so a mismatch is a warning the connection
 * counts, not a reason to drop a frame. Partial trailing frames are kept until the rest arrives.
 */
class ScintiCoreFrameFramer : StreamFramer {
    private var buf = ByteArray(0)

    override fun reset() {
        buf = ByteArray(0)
    }

    override fun feed(bytes: ByteArray): List<FramerOutput> {
        buf += bytes
        val out = ArrayList<FramerOutput>()
        while (true) {
            // 1. align on '$'
            val at = indexOfSync()
            if (at < 0) {
                // keep a trailing '$' as a possible frame start
                val keep = if (buf.isNotEmpty() && buf.last() == ScintiCoreProtocol.SYNC) 1 else 0
                val drop = buf.size - keep
                if (drop > 0) {
                    out += FramerOutput.Discarded(buf.copyOf(drop), "no sync")
                    buf = buf.copyOfRange(drop, buf.size)
                }
                return out
            }
            if (at > 0) {
                out += FramerOutput.Discarded(buf.copyOf(at), "bytes before sync")
                buf = buf.copyOfRange(at, buf.size)
            }
            // 2. header
            if (buf.size < 4) return out // "$" + up to 3 header letters still arriving
            val cmd = String(buf, 1, 3, Charsets.US_ASCII)
            if (!ScintiCoreProtocol.isValidCommand(cmd)) {
                out += FramerOutput.Discarded(buf.copyOf(1), "bad header")
                buf = buf.copyOfRange(1, buf.size)
                continue
            }
            val total = if (ScintiCoreProtocol.isBulkCommand(cmd)) ScintiCoreProtocol.RHB_FRAME_SIZE else ScintiCoreProtocol.FRAME_SIZE
            if (buf.size < total) return out // partial frame: wait for the rest
            // 3. terminator (a false sync inside payload data fails here and resynchronises)
            if (buf[total - 1] != ScintiCoreProtocol.TERMINATOR) {
                out += FramerOutput.Discarded(buf.copyOf(1), "missing terminator")
                buf = buf.copyOfRange(1, buf.size)
                continue
            }
            out += FramerOutput.Frame(buf.copyOf(total))
            buf = buf.copyOfRange(total, buf.size)
        }
    }

    private fun indexOfSync(): Int {
        for (i in buf.indices) if (buf[i] == ScintiCoreProtocol.SYNC) return i
        return -1
    }
}
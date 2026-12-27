package app.fieldtick.group.transport.lan

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** A frame that violates the wire format (oversized length, truncated body). The link is closed, never repaired. */
class FrameException(message: String) : IOException(message)

/**
 * Wire framing of one LAN link: `u32 big-endian length` followed by `length` bytes.
 *
 * A length of 0 is a keepalive: it carries no payload, is never delivered upward, and exists only so that the
 * receiver's read timeout keeps being fed while the link is idle (half-open links are detected by silence).
 * Authentication and encryption are NOT done here; the layer above (design section 3.4) AES-GCMs every frame.
 */
object LanFraming {
    /** Design 3.1: link frames are at most 32 000 bytes; a little slack for the link-layer header. */
    const val DEFAULT_MAX_FRAME = 34_000
    const val HEADER_BYTES = 4

    fun encode(body: ByteArray, maxFrame: Int = DEFAULT_MAX_FRAME): ByteArray {
        require(body.size <= maxFrame) { "frame of ${body.size} bytes exceeds $maxFrame" }
        val out = ByteArray(HEADER_BYTES + body.size)
        out[0] = (body.size ushr 24).toByte()
        out[1] = (body.size ushr 16).toByte()
        out[2] = (body.size ushr 8).toByte()
        out[3] = body.size.toByte()
        body.copyInto(out, HEADER_BYTES)
        return out
    }

    val KEEPALIVE: ByteArray = encode(ByteArray(0))

    fun write(out: OutputStream, body: ByteArray, maxFrame: Int = DEFAULT_MAX_FRAME) {
        out.write(encode(body, maxFrame))
        out.flush()
    }

    /**
     * Incremental decoder over a byte stream. [read] blocks; it returns the next non-empty frame body, or null on a clean
     * end of stream at a frame boundary. A stream that ends inside a frame, or announces more than [maxFrame] bytes, throws
     * [FrameException] / [EOFException] before any large allocation is made.
     */
    class Reader(private val input: InputStream, private val maxFrame: Int = DEFAULT_MAX_FRAME) {
        private val header = ByteArray(HEADER_BYTES)

        fun read(): ByteArray? {
            while (true) {
                val first = input.read()
                if (first < 0) return null
                header[0] = first.toByte()
                readFully(header, 1, HEADER_BYTES - 1)
                val len = ((header[0].toInt() and 0xFF) shl 24) or ((header[1].toInt() and 0xFF) shl 16) or
                    ((header[2].toInt() and 0xFF) shl 8) or (header[3].toInt() and 0xFF)
                if (len < 0 || len > maxFrame) throw FrameException("frame length $len exceeds $maxFrame")
                if (len == 0) continue // keepalive
                val body = ByteArray(len)
                readFully(body, 0, len)
                return body
            }
        }

        private fun readFully(buf: ByteArray, off: Int, len: Int) {
            var done = 0
            while (done < len) {
                val n = input.read(buf, off + done, len - done)
                if (n < 0) throw EOFException("stream ended inside a frame")
                done += n
            }
        }
    }
}

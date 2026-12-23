package app.fieldtick.protocol

/** A framing/protocol violation. The link should be resynchronised (or reconnected). */
open class ProtocolException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/** The device answered with a non-success return code. */
class DeviceRejectedException(message: String) : ProtocolException(message)

/**
 * Request/response framing.
 *
 * Request:  `u32le L` + `[u16 cmd][u8 0][u8 seq]` + args, where L counts the header + args.
 * Response: `u32le L` + `[u16 cmd][u8 0][u8 seq]` (echo) + payload, spread over notifications.
 */
object Framing {
    const val MAX_BODY = 0xFFFF + 4

    fun seqByte(seq: Int): Int = 0x80 + (seq and 0x1F)

    fun echo(cmd: Int, seq: Int): ByteArray =
        byteArrayOf(cmd.toByte(), (cmd ushr 8).toByte(), 0, seqByte(seq).toByte())

    fun buildRequest(cmd: Int, seq: Int, args: ByteArray = ByteArray(0)): ByteArray {
        val body = ByteWriter(4 + args.size)
            .u16(cmd).u8(0).u8(seqByte(seq))
            .bytes(args)
            .toByteArray()
        return ByteWriter(4 + body.size).i32(body.size).bytes(body).toByteArray()
    }

    fun chunk(packet: ByteArray, size: Int = RadiacodeGatt.WRITE_CHUNK): List<ByteArray> =
        (packet.indices step size).map { packet.copyOfRange(it, minOf(it + size, packet.size)) }

    /** Validates the 4-byte echo header and returns the payload after it. */
    fun parseResponseBody(body: ByteArray, expectedCmd: Int, expectedSeq: Int): ByteArray {
        if (body.size < 4) throw ProtocolException("response body too short: ${body.size}")
        val r = ByteReader(body)
        val cmd = r.u16()
        val zero = r.u8()
        val seq = r.u8()
        if (cmd != expectedCmd || zero != 0 || seq != seqByte(expectedSeq)) {
            throw EchoMismatchException(
                "echo mismatch: cmd=0x%04x/0x%04x seq=0x%02x/0x%02x zero=%d"
                    .format(cmd, expectedCmd, seq, seqByte(expectedSeq), zero),
            )
        }
        return body.copyOfRange(4, body.size)
    }

    /**
     * Parses an RD_VIRT_STRING payload: `[u32 retcode][u32 len][len bytes]`.
     * Tolerates exactly one stray trailing NUL (a known firmware quirk).
     */
    fun parseVirtualString(payload: ByteArray): ByteArray {
        if (payload.size < 8) throw ProtocolException("virtual string payload too short: ${payload.size}")
        val r = ByteReader(payload)
        val ret = r.u32()
        val len = r.u32()
        if (ret != 1L) throw DeviceRejectedException("virtual string read failed: retcode=$ret")
        val data = payload.copyOfRange(8, payload.size)
        if (data.size.toLong() == len) return data
        if (data.size.toLong() == len + 1 && data.last() == 0.toByte()) return data.copyOf(len.toInt())
        throw ProtocolException("virtual string length mismatch: got ${data.size}, declared $len")
    }

    /** Parses a WR_VIRT_SFR / WR_VIRT_STRING / SET_TIME style `[u32 retcode]` payload. */
    fun requireOk(payload: ByteArray, what: String) {
        if (payload.size < 4) throw ProtocolException("$what: payload too short (${payload.size})")
        val ret = ByteReader(payload).u32()
        if (ret != 1L) throw DeviceRejectedException("$what failed: retcode=$ret")
    }
}

class EchoMismatchException(message: String) : ProtocolException(message)

/**
 * Reassembles one response frame from BLE notifications.
 *
 * The first bytes carry `u32le L`; the frame is complete once L more bytes have arrived.
 * Any bytes beyond L are a framing error (the caller should resync).
 */
class ResponseAssembler(
    private val maxBody: Int = Framing.MAX_BODY,
    /** Expected echo `[cmd lo][cmd hi][0][seq]`. When set, a notification that can't be the start of
     *  this reply (e.g. the tail of an earlier, abandoned frame) is discarded instead of parsed. */
    private val expectedEcho: ByteArray? = null,
) {
    sealed interface Result {
        data object NeedMore : Result
        /** The chunk was not the start of the expected reply and was dropped. */
        data object Skipped : Result
        class Complete(val body: ByteArray) : Result
        class Error(val reason: String) : Result
    }

    private val header = ByteArray(4)
    private var headerLen = 0
    private var expected = -1
    private var body: ByteArray = ByteArray(0)
    private var bodyLen = 0

    val started: Boolean get() = headerLen > 0
    val receivedBodyBytes: Int get() = bodyLen
    val expectedBodyBytes: Int get() = expected

    fun reset() {
        headerLen = 0
        expected = -1
        bodyLen = 0
        body = ByteArray(0)
    }

    fun feed(chunk: ByteArray): Result {
        if (headerLen == 0 && expectedEcho != null && chunk.size >= 8) {
            for (k in 0 until 4) if (chunk[4 + k] != expectedEcho[k]) return Result.Skipped
        }
        var i = 0
        while (headerLen < 4 && i < chunk.size) header[headerLen++] = chunk[i++]
        if (headerLen < 4) return Result.NeedMore
        if (expected < 0) {
            val len = ByteReader(header).u32()
            if (len < 4 || len > maxBody) {
                reset()
                return Result.Error("implausible frame length $len")
            }
            expected = len.toInt()
            body = ByteArray(expected)
        }
        val n = chunk.size - i
        if (bodyLen + n > expected) {
            val over = bodyLen + n - expected
            reset()
            return Result.Error("frame overflow by $over bytes")
        }
        chunk.copyInto(body, bodyLen, i, chunk.size)
        bodyLen += n
        if (bodyLen == expected) {
            val done = body
            reset()
            return Result.Complete(done)
        }
        return Result.NeedMore
    }
}

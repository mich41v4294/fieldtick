package app.fieldtick.adb

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32

/**
 * The ADB wire protocol: a 24-byte little-endian header followed by the payload.
 *
 * ```text
 * struct message {
 *     unsigned command;       // command identifier constant (CNXN, ...)
 *     unsigned arg0;          // first argument
 *     unsigned arg1;          // second argument
 *     unsigned data_length;   // length of payload (0 is allowed)
 *     unsigned data_check;    // checksum of the data payload
 *     unsigned magic;         // command ^ 0xffffffff
 * };
 * ```
 *
 * The checksum field is a plain additive sum of the unsigned payload bytes (the name "crc32" in the
 * protocol document is a historical misnomer — every shipping ADB implementation, including adbd,
 * sends the additive sum; [readMessage] additionally accepts a real CRC-32 in case a future
 * implementation starts honouring the document).
 *
 * Stream ids: in OKAY/WRTE/CLSE, `arg0` is the *sender's* stream id and `arg1` the *receiver's*.
 * A client opens a stream with OPEN(localId, destination); the peer answers OKAY(arg0=peerId,
 * arg1=localId) and both sides then use (own id, peer id) in their WRTE/CLSE/OKAY messages.
 */
object AdbProtocol {
    const val HEADER_LENGTH = 24

    /** SYNC — bulk (sideload) protocol; not used here, but recognised so it can be ignored safely. */
    const val CMD_SYNC = 0x434e5953

    /** CNXN — connect; the only message valid before the peer's CNXN (besides AUTH). */
    const val CMD_CNXN = 0x4e584e43

    /** AUTH — RSA key authentication (token / signature / public key). */
    const val CMD_AUTH = 0x48545541

    /** OPEN — open a stream ("shell:...", "sync:", ...). */
    const val CMD_OPEN = 0x4e45504f

    /** OKAY — "ready for one more write packet" (write flow control). */
    const val CMD_OKAY = 0x59414b4f

    /** CLSE — close a stream. */
    const val CMD_CLSE = 0x45534c43

    /** WRTE — stream data. */
    const val CMD_WRTE = 0x45545257

    /** STLS — upgrade the connection to TLS (Android 9+ wireless debugging). */
    const val CMD_STLS = 0x534c5453

    const val CONNECT_VERSION = 0x01000000
    const val CONNECT_MAXDATA = 4096

    /** The CNXN payload of a client: "host::\0" (system type, empty feature list). */
    val CONNECT_PAYLOAD: ByteArray = "host::\u0000".toByteArray(Charsets.US_ASCII)

    const val STLS_VERSION = 0x01000000

    /** AUTH payload types. */
    const val AUTH_TOKEN = 1
    const val AUTH_SIGNATURE = 2
    const val AUTH_RSA_PUBLIC = 3

    /** Refuse absurd payload lengths instead of allocating on a corrupt header. */
    const val MAX_PAYLOAD = 64 * 1024 * 1024

    data class Message(val command: Int, val arg0: Int, val arg1: Int, val payload: ByteArray)

    /** Additive checksum of the payload (unsigned byte sum, truncated to 32 bits). */
    fun checksum(payload: ByteArray): Int {
        var sum = 0L
        for (b in payload) sum += b.toInt() and 0xFF
        return sum.toInt()
    }

    fun crc32(payload: ByteArray): Int = CRC32().apply { update(payload) }.value.toInt()

    fun generate(command: Int, arg0: Int, arg1: Int, payload: ByteArray? = null): ByteArray {
        val length = payload?.size ?: 0
        val buffer = ByteBuffer.allocate(HEADER_LENGTH + length).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putInt(command)
        buffer.putInt(arg0)
        buffer.putInt(arg1)
        buffer.putInt(length)
        buffer.putInt(if (payload == null) 0 else checksum(payload))
        buffer.putInt(command.inv())
        if (payload != null) buffer.put(payload)
        return buffer.array()
    }

    fun cnxn(version: Int = CONNECT_VERSION, maxData: Int = CONNECT_MAXDATA, payload: ByteArray = CONNECT_PAYLOAD): ByteArray =
        generate(CMD_CNXN, version, maxData, payload)

    fun auth(type: Int, data: ByteArray): ByteArray = generate(CMD_AUTH, type, 0, data)

    /** OPEN with a NUL-terminated destination ("shell:...", "sync:", ...). */
    fun open(localId: Int, destination: String): ByteArray =
        generate(CMD_OPEN, localId, 0, (destination + "\u0000").toByteArray(Charsets.UTF_8))

    fun okay(localId: Int, remoteId: Int): ByteArray = generate(CMD_OKAY, localId, remoteId)

    fun clse(localId: Int, remoteId: Int): ByteArray = generate(CMD_CLSE, localId, remoteId)

    fun wrte(localId: Int, remoteId: Int, data: ByteArray): ByteArray = generate(CMD_WRTE, localId, remoteId, data)

    /** The STLS acknowledgement: an empty STLS message (version in arg0, no payload). */
    fun stls(): ByteArray = generate(CMD_STLS, STLS_VERSION, 0)

    /**
     * Reads one message. Throws [IOException] on a closed stream, a bad magic, an out-of-range
     * length or a payload checksum that is neither the additive sum nor a CRC-32.
     */
    @Throws(IOException::class)
    fun readMessage(input: InputStream): Message {
        val header = readFully(input, HEADER_LENGTH)
        val buffer = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        val command = buffer.int
        val arg0 = buffer.int
        val arg1 = buffer.int
        val dataLength = buffer.int
        val dataCheck = buffer.int
        val magic = buffer.int
        if (command != magic.inv()) {
            throw IOException(String.format("ADB message magic mismatch: command=0x%08x magic=0x%08x", command, magic))
        }
        if (dataLength < 0 || dataLength > MAX_PAYLOAD) {
            throw IOException("ADB payload length out of range: $dataLength")
        }
        val payload = if (dataLength > 0) readFully(input, dataLength) else ByteArray(0)
        if (dataLength > 0 && dataCheck != checksum(payload) && dataCheck != crc32(payload)) {
            throw IOException(String.format("ADB payload checksum mismatch: expected 0x%08x got 0x%08x", checksum(payload), dataCheck))
        }
        return Message(command, arg0, arg1, payload)
    }

    /** Reads exactly [count] bytes or throws (a short read means the peer went away). */
    @Throws(IOException::class)
    fun readFully(input: InputStream, count: Int): ByteArray {
        val out = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val read = input.read(out, offset, count - offset)
            if (read < 0) throw IOException("ADB stream closed after $offset/$count bytes")
            offset += read
        }
        return out
    }

    /** Accumulates WRTE payloads into a list of byte arrays (stdout of a shell stream, ...). */
    class PayloadAccumulator {
        private val chunks = mutableListOf<ByteArray>()
        private var size = 0

        fun add(payload: ByteArray) {
            chunks += payload
            size += payload.size
        }

        fun isEmpty(): Boolean = size == 0

        fun toByteArray(): ByteArray {
            val out = ByteArrayOutputStream(size)
            for (c in chunks) out.write(c)
            return out.toByteArray()
        }
    }
}
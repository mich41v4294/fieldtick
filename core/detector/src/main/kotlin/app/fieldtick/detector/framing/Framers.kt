package app.fieldtick.detector.framing

/**
 * Reassembles frames from an inbound notification byte stream. Frames may span several
 * notifications or several frames may share one. Framers never throw on bad input: they report
 * [FramerOutput.Discarded] bytes and resynchronise.
 */
interface StreamFramer {
    fun feed(bytes: ByteArray): List<FramerOutput>
    fun reset()
}

sealed interface FramerOutput {
    class Frame(val bytes: ByteArray) : FramerOutput {
        override fun toString() = "Frame(${bytes.size} B)"
    }
    class Discarded(val bytes: ByteArray, val reason: String) : FramerOutput {
        override fun toString() = "Discarded(${bytes.size} B: $reason)"
    }
}

enum class Endian { LITTLE, BIG }

/**
 * Frames delimited by a terminator byte (text protocols over NUS, e.g. `CPS:12.5\n`).
 * The delimiter is not part of the frame. Lines longer than [maxLength] are discarded.
 */
class DelimiterFramer(private val delimiter: Byte = '\n'.code.toByte(), private val maxLength: Int = 1024, private val stripCr: Boolean = true) : StreamFramer {
    private val buf = java.io.ByteArrayOutputStream()
    private var overflow = false

    override fun feed(bytes: ByteArray): List<FramerOutput> {
        val out = ArrayList<FramerOutput>()
        for (b in bytes) {
            if (b == delimiter) {
                var frame = buf.toByteArray()
                buf.reset()
                if (overflow) { overflow = false; out += FramerOutput.Discarded(frame, "line longer than $maxLength"); continue }
                if (stripCr && frame.isNotEmpty() && frame.last() == '\r'.code.toByte()) frame = frame.copyOf(frame.size - 1)
                if (frame.isNotEmpty()) out += FramerOutput.Frame(frame)
            } else if (buf.size() < maxLength) {
                buf.write(b.toInt())
            } else {
                overflow = true
            }
        }
        return out
    }

    override fun reset() { buf.reset(); overflow = false }
}

/**
 * Binary frames `[sync…][…][length][…payload…][…trailer]` with a length field at a fixed offset,
 * e.g. `A5 5A | type | len(u16 LE) | payload | crc8`.
 *
 * Frame size = [lengthOffset] + [lengthSize] + length × [lengthUnit] + [lengthAdjust]
 * ([lengthAdjust] covers header bytes after the length field and trailers the length doesn't
 * count). [sync] may be empty for length-prefixed streams without a sync word (RadiaCode style),
 * in which case a bad length can't be resynchronised and the framer drops its buffer instead.
 * [validate] (e.g. checksum) rejects a complete frame: its first byte is dropped and scanning
 * restarts, so a false sync inside payload data can't wedge the stream.
 */
class LengthFieldFramer(
    private val sync: ByteArray,
    private val lengthOffset: Int,
    private val lengthSize: Int,
    private val endian: Endian = Endian.LITTLE,
    private val lengthAdjust: Int = 0,
    private val lengthUnit: Int = 1,
    private val maxFrame: Int = 4096,
    private val validate: (ByteArray) -> Boolean = { true },
) : StreamFramer {
    init {
        require(lengthSize in 1..4) { "lengthSize 1..4" }
        require(lengthOffset >= sync.size) { "length field overlaps the sync word" }
    }

    private var buf = ByteArray(0)

    override fun reset() { buf = ByteArray(0) }

    override fun feed(bytes: ByteArray): List<FramerOutput> {
        buf += bytes
        val out = ArrayList<FramerOutput>()
        while (true) {
            // 1. align on the sync word
            if (sync.isNotEmpty()) {
                val at = indexOfSync()
                if (at < 0) {
                    // keep a possible partial sync at the end
                    val keep = minOf(buf.size, sync.size - 1)
                    val drop = buf.size - keep
                    if (drop > 0) { out += FramerOutput.Discarded(buf.copyOf(drop), "no sync"); buf = buf.copyOfRange(drop, buf.size) }
                    return out
                }
                if (at > 0) { out += FramerOutput.Discarded(buf.copyOf(at), "bytes before sync"); buf = buf.copyOfRange(at, buf.size) }
            }
            // 2. length
            if (buf.size < lengthOffset + lengthSize) return out
            var len = 0L
            for (k in 0 until lengthSize) {
                val b = buf[lengthOffset + (if (endian == Endian.LITTLE) k else lengthSize - 1 - k)].toLong() and 0xFF
                len = len or (b shl (8 * k))
            }
            val total = lengthOffset + lengthSize + len * lengthUnit + lengthAdjust
            if (total <= 0 || total > maxFrame || total < lengthOffset + lengthSize) {
                if (!skipOne(out, "implausible length $len")) return out
                continue
            }
            if (buf.size < total) return out
            val frame = buf.copyOf(total.toInt())
            if (!runCatching { validate(frame) }.getOrDefault(false)) {
                if (!skipOne(out, "frame failed validation")) return out
                continue
            }
            out += FramerOutput.Frame(frame)
            buf = buf.copyOfRange(total.toInt(), buf.size)
        }
    }

    /** Drops one byte (or everything when there's no sync word to find again). */
    private fun skipOne(out: MutableList<FramerOutput>, reason: String): Boolean {
        if (sync.isEmpty()) {
            out += FramerOutput.Discarded(buf, reason)
            buf = ByteArray(0)
            return false
        }
        out += FramerOutput.Discarded(buf.copyOf(1), reason)
        buf = buf.copyOfRange(1, buf.size)
        return true
    }

    private fun indexOfSync(): Int {
        outer@ for (i in 0..buf.size - sync.size) {
            for (k in sync.indices) if (buf[i + k] != sync[k]) continue@outer
            return i
        }
        return -1
    }
}

/** Common checksums used by small-vendor BLE protocols. */
object Checksums {
    fun sum8(b: ByteArray, from: Int = 0, to: Int = b.size): Int {
        var s = 0
        for (i in from until to) s += b[i].toInt() and 0xFF
        return s and 0xFF
    }

    fun xor8(b: ByteArray, from: Int = 0, to: Int = b.size): Int {
        var s = 0
        for (i in from until to) s = s xor (b[i].toInt() and 0xFF)
        return s
    }

    /** CRC-8, polynomial 0x07, init 0x00 (CRC-8/SMBUS). */
    fun crc8(b: ByteArray, from: Int = 0, to: Int = b.size, poly: Int = 0x07, init: Int = 0x00): Int {
        var crc = init
        for (i in from until to) {
            crc = crc xor (b[i].toInt() and 0xFF)
            repeat(8) { crc = if (crc and 0x80 != 0) ((crc shl 1) xor poly) and 0xFF else (crc shl 1) and 0xFF }
        }
        return crc
    }

    /** CRC-16/CCITT-FALSE (poly 0x1021, init 0xFFFF). */
    fun crc16Ccitt(b: ByteArray, from: Int = 0, to: Int = b.size, init: Int = 0xFFFF): Int {
        var crc = init
        for (i in from until to) {
            crc = crc xor ((b[i].toInt() and 0xFF) shl 8)
            repeat(8) { crc = if (crc and 0x8000 != 0) ((crc shl 1) xor 0x1021) and 0xFFFF else (crc shl 1) and 0xFFFF }
        }
        return crc
    }

    /** CRC-16/MODBUS (poly 0xA001 reflected, init 0xFFFF). */
    fun crc16Modbus(b: ByteArray, from: Int = 0, to: Int = b.size): Int {
        var crc = 0xFFFF
        for (i in from until to) {
            crc = crc xor (b[i].toInt() and 0xFF)
            repeat(8) { crc = if (crc and 1 != 0) (crc ushr 1) xor 0xA001 else crc ushr 1 }
        }
        return crc
    }
}

package app.fieldtick.protocol

/** Thrown when a buffer ends before a value could be read. */
class TruncatedException(message: String) : ProtocolException(message)

/** Little-endian sequential reader over [data] in the range `[start, end)`. */
class ByteReader(
    private val data: ByteArray,
    start: Int = 0,
    private val end: Int = data.size,
) {
    var position: Int = start
        private set

    val remaining: Int get() = end - position

    private fun need(n: Int) {
        if (n < 0 || remaining < n) throw TruncatedException("need $n bytes, $remaining remaining at $position")
    }

    fun u8(): Int { need(1); return data[position++].toInt() and 0xFF }
    fun i8(): Int { need(1); return data[position++].toInt() }

    fun u16(): Int {
        need(2)
        val v = (data[position].toInt() and 0xFF) or ((data[position + 1].toInt() and 0xFF) shl 8)
        position += 2
        return v
    }

    fun i16(): Int = u16().toShort().toInt()

    fun i32(): Int {
        need(4)
        val v = (data[position].toInt() and 0xFF) or
            ((data[position + 1].toInt() and 0xFF) shl 8) or
            ((data[position + 2].toInt() and 0xFF) shl 16) or
            ((data[position + 3].toInt() and 0xFF) shl 24)
        position += 4
        return v
    }

    fun u32(): Long = i32().toLong() and 0xFFFF_FFFFL

    fun f32(): Float = Float.fromBits(i32())

    fun bytes(n: Int): ByteArray { need(n); return data.copyOfRange(position, position + n).also { position += n } }

    fun skip(n: Int) { need(n); position += n }

    fun rest(): ByteArray = bytes(remaining)
}

/** Little-endian growable writer. */
class ByteWriter(initial: Int = 32) {
    private var buf = ByteArray(initial)
    var size: Int = 0
        private set

    private fun ensure(n: Int) {
        if (size + n > buf.size) buf = buf.copyOf(maxOf(buf.size * 2, size + n))
    }

    fun u8(v: Int) = apply { ensure(1); buf[size++] = v.toByte() }
    fun u16(v: Int) = apply { u8(v); u8(v ushr 8) }
    fun i32(v: Int) = apply { u8(v); u8(v ushr 8); u8(v ushr 16); u8(v ushr 24) }
    fun u32(v: Long) = i32(v.toInt())
    fun f32(v: Float) = i32(v.toRawBits())
    fun bytes(b: ByteArray) = apply { ensure(b.size); b.copyInto(buf, size); size += b.size }

    fun toByteArray(): ByteArray = buf.copyOf(size)
}

fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it.toInt() and 0xFF) }

fun String.hexToBytes(): ByteArray {
    val clean = filterNot { it.isWhitespace() }
    require(clean.length % 2 == 0) { "odd hex length" }
    return ByteArray(clean.length / 2) { clean.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}

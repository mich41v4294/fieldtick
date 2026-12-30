package app.fieldtick.codec

/** Byte order of multi-byte values. Every reader, writer and array helper takes it explicitly or is named after it. */
enum class Endian { LITTLE, BIG }

/** Thrown when a buffer ends before a value could be read, or a varint is malformed. */
open class TruncatedException(message: String) : RuntimeException(message)

/** Random-access reads and writes on a byte array at an offset, for fixed-layout frames. Out-of-range offsets throw [IndexOutOfBoundsException]. */
object Le {
    fun u8(b: ByteArray, i: Int): Int = b[i].toInt() and 0xFF
    fun u16(b: ByteArray, i: Int): Int = u8(b, i) or (u8(b, i + 1) shl 8)
    fun s16(b: ByteArray, i: Int): Int = u16(b, i).toShort().toInt()
    fun u24(b: ByteArray, i: Int): Long = (u8(b, i) or (u8(b, i + 1) shl 8) or (u8(b, i + 2) shl 16)).toLong()
    fun i32(b: ByteArray, i: Int): Int = u16(b, i) or (u16(b, i + 2) shl 16)
    fun u32(b: ByteArray, i: Int): Long = i32(b, i).toLong() and 0xFFFF_FFFFL
    fun f32(b: ByteArray, i: Int): Float = Float.fromBits(i32(b, i))

    fun putU16(b: ByteArray, i: Int, v: Int) { b[i] = v.toByte(); b[i + 1] = (v ushr 8).toByte() }
    fun putU24(b: ByteArray, i: Int, v: Long) { b[i] = v.toByte(); b[i + 1] = (v ushr 8).toByte(); b[i + 2] = (v ushr 16).toByte() }
    fun putU32(b: ByteArray, i: Int, v: Long) { putU24(b, i, v); b[i + 3] = (v ushr 24).toByte() }
}

/** Big-endian counterpart of [Le]. */
object Be {
    fun u16(b: ByteArray, i: Int): Int = (Le.u8(b, i) shl 8) or Le.u8(b, i + 1)
    fun i32(b: ByteArray, i: Int): Int = (u16(b, i) shl 16) or u16(b, i + 2)
    fun u32(b: ByteArray, i: Int): Long = i32(b, i).toLong() and 0xFFFF_FFFFL

    fun putU16(b: ByteArray, i: Int, v: Int) { b[i] = (v ushr 8).toByte(); b[i + 1] = v.toByte() }
    fun putU32(b: ByteArray, i: Int, v: Long) { putU16(b, i, (v ushr 16).toInt()); putU16(b, i + 2, v.toInt()) }
}

/**
 * Sequential reader over [data] in `[start, end)`. Multi-byte values use [endian]. A short buffer or a malformed varint calls
 * [truncated] / [malformed], which subclasses override to throw their own exception type (the default is [TruncatedException]).
 */
open class ByteReader(
    private val data: ByteArray,
    start: Int = 0,
    private val end: Int = data.size,
    val endian: Endian = Endian.LITTLE,
) {
    var position: Int = start
        private set

    val remaining: Int get() = end - position
    val atEnd: Boolean get() = position >= end

    /** The buffer holds fewer than [needed] more bytes. */
    protected open fun truncated(needed: Int): Nothing =
        throw TruncatedException("need $needed bytes, $remaining remaining at $position")

    /** A value that is present but not valid (a varint that does not fit in 64 bits). */
    protected open fun malformed(message: String): Nothing = throw TruncatedException(message)

    private fun need(n: Int) {
        if (n < 0 || remaining < n) truncated(n)
    }

    fun u8(): Int { need(1); return data[position++].toInt() and 0xFF }
    fun i8(): Int { need(1); return data[position++].toInt() }

    fun u16(): Int {
        need(2)
        val v = if (endian == Endian.LITTLE) Le.u16(data, position) else Be.u16(data, position)
        position += 2
        return v
    }

    fun i16(): Int = u16().toShort().toInt()

    fun i32(): Int {
        need(4)
        val v = if (endian == Endian.LITTLE) Le.i32(data, position) else Be.i32(data, position)
        position += 4
        return v
    }

    fun u32(): Long = i32().toLong() and 0xFFFF_FFFFL

    fun i64(): Long {
        val a = i32().toLong() and 0xFFFF_FFFFL
        val b = i32().toLong() and 0xFFFF_FFFFL
        return if (endian == Endian.LITTLE) (b shl 32) or a else (a shl 32) or b
    }

    fun f32(): Float = Float.fromBits(i32())

    /** The next [n] bytes as a copy. */
    fun take(n: Int): ByteArray { need(n); return data.copyOfRange(position, position + n).also { position += n } }

    fun skip(n: Int) { need(n); position += n }

    fun rest(): ByteArray = take(remaining)

    /** Unsigned LEB128, at most 10 bytes. */
    fun varint(): Long {
        var shift = 0
        var v = 0L
        while (true) {
            val x = u8()
            if (shift == 63 && x > 1) malformed("varint overflow")
            v = v or ((x and 0x7F).toLong() shl shift)
            if (x and 0x80 == 0) return v
            shift += 7
            if (shift > 63) malformed("varint too long")
        }
    }

    /** Zig-zag signed varint. */
    fun svarint(): Long { val v = varint(); return (v ushr 1) xor -(v and 1) }
}

/** Growable writer; multi-byte values use [endian]. */
class ByteWriter(initial: Int = 32, val endian: Endian = Endian.LITTLE) {
    private var buf = ByteArray(maxOf(initial, 1))
    var size: Int = 0
        private set

    private fun ensure(n: Int) {
        if (size + n > buf.size) buf = buf.copyOf(maxOf(buf.size * 2, size + n))
    }

    fun u8(v: Int) = apply { ensure(1); buf[size++] = v.toByte() }
    fun u16(v: Int) = apply { if (endian == Endian.LITTLE) { u8(v); u8(v ushr 8) } else { u8(v ushr 8); u8(v) } }
    fun i32(v: Int) = apply {
        if (endian == Endian.LITTLE) { u8(v); u8(v ushr 8); u8(v ushr 16); u8(v ushr 24) }
        else { u8(v ushr 24); u8(v ushr 16); u8(v ushr 8); u8(v) }
    }
    fun u32(v: Long) = i32(v.toInt())
    fun i64(v: Long) = apply {
        if (endian == Endian.LITTLE) { i32(v.toInt()); i32((v ushr 32).toInt()) } else { i32((v ushr 32).toInt()); i32(v.toInt()) }
    }
    fun f32(v: Float) = i32(v.toRawBits())
    fun raw(b: ByteArray) = apply { ensure(b.size); b.copyInto(buf, size); size += b.size }
    fun raw(b: ByteArray, off: Int, len: Int) = apply { ensure(len); b.copyInto(buf, size, off, off + len); size += len }

    /** Unsigned LEB128. */
    fun varint(v: Long) = apply {
        var x = v
        while ((x and 0x7FL.inv()) != 0L) { u8(((x and 0x7F) or 0x80).toInt()); x = x ushr 7 }
        u8(x.toInt())
    }

    /** Zig-zag signed varint. */
    fun svarint(v: Long) = varint((v shl 1) xor (v shr 63))

    fun toByteArray(): ByteArray = buf.copyOf(size)
}

package app.fieldtick.protocol

import app.fieldtick.codec.ByteReader as CodecReader
import app.fieldtick.codec.ByteWriter as CodecWriter

/** Thrown when a buffer ends before a value could be read. */
class TruncatedException(message: String) : ProtocolException(message)

/**
 * Little-endian sequential reader over [data] in the range `[start, end)`. The byte handling is the shared codec reader;
 * this class only makes a short buffer a [ProtocolException] and keeps the `bytes(n)` name of the Radiacode code.
 */
class ByteReader(
    data: ByteArray,
    start: Int = 0,
    end: Int = data.size,
) : CodecReader(data, start, end) {
    override fun truncated(needed: Int): Nothing = throw TruncatedException("need $needed bytes, $remaining remaining at $position")

    override fun malformed(message: String): Nothing = throw TruncatedException(message)

    fun bytes(n: Int): ByteArray = take(n)
}

/** Little-endian growable writer (the shared codec writer behind the Radiacode naming). */
class ByteWriter(initial: Int = 32) {
    private val w = CodecWriter(initial)

    val size: Int get() = w.size

    fun u8(v: Int) = apply { w.u8(v) }
    fun u16(v: Int) = apply { w.u16(v) }
    fun i32(v: Int) = apply { w.i32(v) }
    fun u32(v: Long) = apply { w.u32(v) }
    fun f32(v: Float) = apply { w.f32(v) }
    fun bytes(b: ByteArray) = apply { w.raw(b) }

    fun toByteArray(): ByteArray = w.toByteArray()
}

package app.fieldtick.data.db

import java.io.ByteArrayOutputStream
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater

/**
 * Compact, versioned BLOB encoding for spectrum channel counts.
 *
 * Layout: `[0x53 'S'][version=1][flags]` + body, where body = varint(n) followed by n zig-zag
 * varints of successive channel deltas (first delta is against 0). If [FLAG_DEFLATE] is set the body
 * is raw-DEFLATE compressed (used only when it is smaller). A 1024-channel field spectrum typically
 * shrinks from 8 KiB to 1–2 KiB.
 */
object SpectrumCodec {
    private const val MAGIC: Byte = 0x53
    private const val VERSION: Byte = 1
    private const val FLAG_DEFLATE = 0x01
    private const val MAX_CHANNELS = 1 shl 16

    fun encode(counts: LongArray): ByteArray {
        val body = ByteArrayOutputStream(counts.size * 2 + 8)
        writeVarint(body, counts.size.toLong())
        var prev = 0L
        for (c in counts) {
            val delta = c - prev
            writeVarint(body, (delta shl 1) xor (delta shr 63))
            prev = c
        }
        val raw = body.toByteArray()
        val deflated = deflate(raw)
        val useDeflate = deflated.size < raw.size
        val payload = if (useDeflate) deflated else raw
        return ByteArray(3 + payload.size).also {
            it[0] = MAGIC
            it[1] = VERSION
            it[2] = (if (useDeflate) FLAG_DEFLATE else 0).toByte()
            payload.copyInto(it, 3)
        }
    }

    /** @throws IllegalArgumentException on malformed input. */
    fun decode(blob: ByteArray): LongArray {
        require(blob.size >= 3 && blob[0] == MAGIC) { "Not a spectrum blob" }
        require(blob[1] == VERSION) { "Unsupported spectrum blob version ${blob[1]}" }
        val flags = blob[2].toInt()
        val body = if (flags and FLAG_DEFLATE != 0) inflate(blob, 3) else blob.copyOfRange(3, blob.size)
        val reader = Reader(body)
        val n = reader.varint()
        require(n in 0..MAX_CHANNELS) { "Bad channel count $n" }
        val out = LongArray(n.toInt())
        var prev = 0L
        for (i in out.indices) {
            val z = reader.varint()
            prev += (z ushr 1) xor -(z and 1)
            out[i] = prev
        }
        require(reader.pos == body.size) { "Trailing bytes in spectrum blob" }
        return out
    }

    private fun writeVarint(out: ByteArrayOutputStream, value: Long) {
        var v = value
        while (v and 0x7FL.inv() != 0L) {
            out.write(((v and 0x7F) or 0x80).toInt())
            v = v ushr 7
        }
        out.write(v.toInt())
    }

    private class Reader(val b: ByteArray) {
        var pos = 0
        fun varint(): Long {
            var shift = 0
            var result = 0L
            while (true) {
                require(pos < b.size) { "Truncated spectrum blob" }
                require(shift < 64) { "Varint too long" }
                val byte = b[pos++].toInt()
                result = result or ((byte and 0x7F).toLong() shl shift)
                if (byte and 0x80 == 0) return result
                shift += 7
            }
        }
    }

    private fun deflate(input: ByteArray): ByteArray {
        val d = Deflater(Deflater.BEST_COMPRESSION, true)
        try {
            d.setInput(input)
            d.finish()
            val out = ByteArrayOutputStream(input.size / 2 + 16)
            val buf = ByteArray(4096)
            while (!d.finished()) out.write(buf, 0, d.deflate(buf))
            return out.toByteArray()
        } finally {
            d.end()
        }
    }

    private fun inflate(input: ByteArray, offset: Int): ByteArray {
        val inf = Inflater(true)
        try {
            // Raw ("nowrap") inflate wants one extra dummy byte after the stream (see Inflater docs).
            val padded = ByteArray(input.size - offset + 1).also { input.copyInto(it, 0, offset, input.size) }
            inf.setInput(padded)
            val out = ByteArrayOutputStream(input.size * 4)
            val buf = ByteArray(8192)
            while (!inf.finished()) {
                val n = inf.inflate(buf)
                if (n == 0 && (inf.needsInput() || inf.needsDictionary())) {
                    throw IllegalArgumentException("Truncated or corrupt deflate stream")
                }
                out.write(buf, 0, n)
                require(out.size() <= MAX_CHANNELS * 10 + 16) { "Spectrum blob too large" }
            }
            return out.toByteArray()
        } catch (e: DataFormatException) {
            throw IllegalArgumentException("Corrupt deflate stream", e)
        } finally {
            inf.end()
        }
    }
}

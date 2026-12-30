package app.fieldtick.group

import app.fieldtick.codec.Hex
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayOutputStream
import java.util.Random
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * The wire format is shared with phones running older builds, so the writer must stay byte-identical to the implementation it
 * replaced. The reference below is a copy of that old writer; the cases are fixed edge values plus a seeded sweep.
 */
class WireCompatTest {
    private class OldWriter {
        private val out = ByteArrayOutputStream()
        fun u8(v: Int) = apply { out.write(v and 0xFF) }
        fun u16(v: Int) = apply { u8(v ushr 8); u8(v) }
        fun u32(v: Long) = apply { u8((v ushr 24).toInt()); u8((v ushr 16).toInt()); u8((v ushr 8).toInt()); u8(v.toInt()) }
        fun u64(v: Long) = apply { for (s in 56 downTo 0 step 8) u8((v ushr s).toInt()) }
        fun varint(v: Long) = apply {
            var x = v
            while ((x and 0x7FL.inv()) != 0L) { u8(((x and 0x7F) or 0x80).toInt()); x = x ushr 7 }
            u8(x.toInt())
        }
        fun svarint(v: Long) = varint((v shl 1) xor (v shr 63))
        fun bytes() = out.toByteArray()
    }

    @Test
    fun goldenBytes() {
        val b = ByteWriter().u8(0xAB).u16(0x0102).u32(0xDEADBEEFL).u64(0x0102030405060708L).bool(true).optI(null).optI(-2).str("é").toByteArray()
        assertThat(Hex.encode(b)).isEqualTo("ab" + "0102" + "deadbeef" + "0102030405060708" + "01" + "00" + "0103" + "02c3a9")
        val r = ByteReader(b)
        assertThat(r.u8()).isEqualTo(0xAB)
        assertThat(r.u16()).isEqualTo(0x0102)
        assertThat(r.u32()).isEqualTo(0xDEADBEEFL)
        assertThat(r.u64()).isEqualTo(0x0102030405060708L)
        assertThat(r.bool()).isTrue()
        assertThat(r.optI()).isNull()
        assertThat(r.optI()).isEqualTo(-2L)
        assertThat(r.str()).isEqualTo("é")
        assertThat(r.atEnd).isTrue()
    }

    @Test
    fun matchesTheOldWriterOnEdgesAndRandomValues() {
        val edges = longArrayOf(0, 1, 127, 128, 255, 16383, 16384, Int.MAX_VALUE.toLong(), 0xFFFFFFFFL, Long.MAX_VALUE, Long.MIN_VALUE, -1)
        val rnd = Random(42)
        val values = edges.toList() + List(500) { rnd.nextLong() ushr rnd.nextInt(64) }
        for (v in values) {
            val old = OldWriter().varint(v).svarint(v).u64(v).u32(v and 0xFFFFFFFFL).u16((v and 0xFFFF).toInt()).bytes()
            val new = ByteWriter().varint(v).svarint(v).u64(v).u32(v and 0xFFFFFFFFL).u16((v and 0xFFFF).toInt()).toByteArray()
            assertThat(new).isEqualTo(old)
            val r = ByteReader(new)
            assertThat(r.varint()).isEqualTo(v)
            assertThat(r.svarint()).isEqualTo(v)
            assertThat(r.u64()).isEqualTo(v)
        }
    }

    @Test
    fun malformedInputIsAWireException() {
        assertThrows(WireException::class.java) { ByteReader(byteArrayOf(1)).u16() }
        assertThrows(WireException::class.java) { ByteReader(ByteArray(11) { 0xFF.toByte() }).varint() }
        assertThrows(WireException::class.java) { ByteReader(byteArrayOf(2)).bool() }
        assertThrows(WireException::class.java) { ByteReader(byteArrayOf(5, 1)).bytes() }
        assertThrows(WireException::class.java) { ByteReader(byteArrayOf(2, 0xC3.toByte(), 0x28)).str() }
    }
}

package app.fieldtick.codec

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

class CodecTextTest {
    @Test
    fun csvGuardMatrix() {
        for (lead in "=+-@\t\r") assertThat(Csv.guard("${lead}x")).isEqualTo("'${lead}x")
        for (plain in listOf("x", "'x", " =x", "a=b", "")) assertThat(Csv.guard(plain)).isEqualTo(plain)
    }

    @Test
    fun csvQuotesOnDelimiterQuoteAndLineBreaks() {
        assertThat(Csv.quote("plain")).isEqualTo("plain")
        assertThat(Csv.quote("a,b")).isEqualTo("\"a,b\"")
        assertThat(Csv.quote("a;b", ';')).isEqualTo("\"a;b\"")
        assertThat(Csv.quote("a,b", ';')).isEqualTo("a,b")
        assertThat(Csv.quote("a\"b")).isEqualTo("\"a\"\"b\"")
        assertThat(Csv.quote("a\nb")).isEqualTo("\"a\nb\"")
        assertThat(Csv.quote("a\rb")).isEqualTo("\"a\rb\"")
    }

    @Test
    fun csvFieldGuardsThenQuotes() {
        assertThat(Csv.field("=1+1")).isEqualTo("'=1+1")
        assertThat(Csv.field("=1,2")).isEqualTo("\"'=1,2\"")
        assertThat(Csv.field("\r=x")).isEqualTo("\"'\r=x\"")
        assertThat(Csv.field("=1+1", guard = false)).isEqualTo("=1+1")
    }

    @Test
    fun jsonQuoteGolden() {
        assertThat(JsonText.quote("a\"b\\c")).isEqualTo("\"a\\\"b\\\\c\"")
        assertThat(JsonText.quote("l1\nl2\r\t\b\u000C")).isEqualTo("\"l1\\nl2\\r\\t\\b\\f\"")
        assertThat(JsonText.quote("\u0000\u001F\u2028\u2029é")).isEqualTo("\"\\u0000\\u001f\\u2028\\u2029é\"")
        assertThat(JsonText.quote("")).isEqualTo("\"\"")
    }

    @Test
    fun xmlEscapes() {
        assertThat(XmlText.escapeText("a<b>&\r\u0001z")).isEqualTo("a&lt;b&gt;&amp;&#13;z")
        assertThat(XmlText.escapeAttr("\"'\t\n\r&")).isEqualTo("&quot;&apos;&#9;&#10;&#13;&amp;")
        assertThat(XmlText.stripInvalid("a\uD800b")).isEqualTo("ab")
    }

    @Test
    fun hexEncodeDecode() {
        val b = byteArrayOf(0x00, 0x7F, 0xAB.toByte(), 0xFF.toByte())
        assertThat(Hex.encode(b)).isEqualTo("007fabff")
        assertThat(Hex.encode(b, " ", upper = true)).isEqualTo("00 7F AB FF")
        assertThat(Hex.decode("007FaBff")).isEqualTo(b)
        assertThat("00:7f-ab ff".hexToBytesOrNull()).isEqualTo(b)
        assertThat("0x007f".hexToBytesOrNull()).isEqualTo(byteArrayOf(0, 0x7F))
        assertThat("abc".hexToBytesOrNull()).isNull()
        assertThat("zz".hexToBytesOrNull()).isNull()
        assertThat("\u0663\u0663".hexToBytesOrNull()).isNull() // Arabic-Indic digits are not hex
        assertThrows(IllegalArgumentException::class.java) { Hex.decode("0 0") }
        assertThat(Hex.encode(ByteArray(0))).isEmpty()
    }
}

class CodecBytesTest {
    @Test
    fun littleEndianGolden() {
        val w = ByteWriter().u8(1).u16(0x0203).i32(0x04050607).u32(0xFFFFFFFEL).f32(1.5f).i64(0x0102030405060708L)
        val b = w.toByteArray()
        assertThat(Hex.encode(b)).isEqualTo("01" + "0302" + "07060504" + "feffffff" + "0000c03f" + "0807060504030201")
        val r = ByteReader(b)
        assertThat(r.u8()).isEqualTo(1)
        assertThat(r.u16()).isEqualTo(0x0203)
        assertThat(r.i32()).isEqualTo(0x04050607)
        assertThat(r.u32()).isEqualTo(0xFFFFFFFEL)
        assertThat(r.f32()).isEqualTo(1.5f)
        assertThat(r.i64()).isEqualTo(0x0102030405060708L)
        assertThat(r.atEnd).isTrue()
    }

    @Test
    fun bigEndianGolden() {
        val b = ByteWriter(4, Endian.BIG).u8(1).u16(0x0203).i32(0x04050607).u32(0xFFFFFFFEL).i64(0x0102030405060708L).toByteArray()
        assertThat(Hex.encode(b)).isEqualTo("01" + "0203" + "04050607" + "fffffffe" + "0102030405060708")
        val r = ByteReader(b, endian = Endian.BIG)
        assertThat(r.u8()).isEqualTo(1)
        assertThat(r.u16()).isEqualTo(0x0203)
        assertThat(r.i32()).isEqualTo(0x04050607)
        assertThat(r.u32()).isEqualTo(0xFFFFFFFEL)
        assertThat(r.i64()).isEqualTo(0x0102030405060708L)
    }

    @Test
    fun varintsRoundTripAndRejectOverflow() {
        val w = ByteWriter().varint(0).varint(127).varint(128).varint(300).varint(-1L).svarint(-3).svarint(Long.MIN_VALUE)
        val r = ByteReader(w.toByteArray())
        assertThat(r.varint()).isEqualTo(0)
        assertThat(r.varint()).isEqualTo(127)
        assertThat(r.varint()).isEqualTo(128)
        assertThat(r.varint()).isEqualTo(300)
        assertThat(r.varint()).isEqualTo(-1L)
        assertThat(r.svarint()).isEqualTo(-3)
        assertThat(r.svarint()).isEqualTo(Long.MIN_VALUE)
        assertThrows(TruncatedException::class.java) { ByteReader(ByteArray(11) { 0xFF.toByte() }).varint() }
    }

    @Test
    fun truncatedReadsThrow() {
        assertThrows(TruncatedException::class.java) { ByteReader(byteArrayOf(1)).u16() }
        assertThrows(TruncatedException::class.java) { ByteReader(byteArrayOf(1, 2, 3)).i32() }
        assertThrows(TruncatedException::class.java) { ByteReader(byteArrayOf(1), 0, 1).take(2) }
        assertThrows(TruncatedException::class.java) { ByteReader(byteArrayOf(1)).take(-1) }
    }

    @Test
    fun arrayHelpers() {
        val b = byteArrayOf(0x01, 0x02, 0x03, 0xFF.toByte(), 0xFE.toByte(), 0x80.toByte(), 0x00, 0x40)
        assertThat(Le.u16(b, 0)).isEqualTo(0x0201)
        assertThat(Le.s16(b, 3)).isEqualTo(-257)
        assertThat(Le.u24(b, 0)).isEqualTo(0x030201L)
        assertThat(Le.u32(b, 3)).isEqualTo(0x0080FEFFL)
        assertThat(Le.f32(b, 4)).isEqualTo(Float.fromBits(0x4000_80FE))
        assertThat(Be.u16(b, 0)).isEqualTo(0x0102)
        assertThat(Be.u32(b, 0)).isEqualTo(0x010203FFL)
        val out = ByteArray(7)
        Le.putU16(out, 0, 0xABCD); Le.putU24(out, 2, 0x123456); Le.putU32(out, 3, 0xA1B2C3D4L)
        // putU24 at 2 writes 56 34 12 into 2..4, then putU32 at 3 overwrites 3..6 with d4 c3 b2 a1
        assertThat(Hex.encode(out)).isEqualTo("cdab56d4c3b2a1")
        Be.putU16(out, 0, 0xABCD); Be.putU32(out, 2, 0x01020304L)
        assertThat(Hex.encode(out)).startsWith("abcd01020304")
    }

    @Test
    fun checksums() {
        val v = "123456789".toByteArray()
        assertThat(Checksums.crc8(v)).isEqualTo(0xF4)
        assertThat(Checksums.crc16Ccitt(v)).isEqualTo(0x29B1)
        assertThat(Checksums.crc16Modbus(v)).isEqualTo(0x4B37)
        assertThat(Checksums.sum8(byteArrayOf(0xFF.toByte(), 2))).isEqualTo(1)
        assertThat(Checksums.xor8(byteArrayOf(0x0F, 0xF0.toByte()))).isEqualTo(0xFF)
        assertThat(Checksums.nmeaXor("GPGGA")).isEqualTo('G'.code xor 'P'.code xor 'G'.code xor 'G'.code xor 'A'.code)
    }
}

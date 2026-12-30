package app.fieldtick.model.coverage

import app.fieldtick.codec.ByteReader
import app.fieldtick.codec.ByteWriter
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayOutputStream
import java.util.Random
import org.junit.Test

/** SweepPlanCodec strings are stored and sent to other phones: the shared writer must produce the bytes the private one did. */
class SweepPlanVarintCompatTest {
    private fun oldVarint(out: ByteArrayOutputStream, v0: Long) {
        var v = v0
        while (v >= 0x80) { out.write(((v and 0x7F) or 0x80).toInt()); v = v ushr 7 }
        out.write(v.toInt())
    }

    @Test
    fun nonNegativeVarintsAndZigzagMatchTheOldEncoding() {
        val rnd = Random(7)
        val values = listOf(0L, 1L, 127L, 128L, 300L, 16384L, Int.MAX_VALUE.toLong()) + List(300) { rnd.nextLong() ushr (1 + rnd.nextInt(63)) }
        for (v in values) {
            val old = ByteArrayOutputStream().also { oldVarint(it, v); oldVarint(it, (v shl 1) xor (v shr 63)) }.toByteArray()
            val new = ByteWriter().varint(v).svarint(v).toByteArray()
            if (v >= 0 && v < (1L shl 61)) assertThat(new).isEqualTo(old)
            val r = ByteReader(new)
            assertThat(r.varint()).isEqualTo(v)
            assertThat(r.svarint()).isEqualTo(v)
        }
    }
}

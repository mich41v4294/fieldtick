package app.fieldtick.codec

import com.google.common.truth.Truth.assertThat
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import org.junit.Assert.assertThrows
import org.junit.Test

class ZlibTest {
    private fun deflate(raw: ByteArray, nowrap: Boolean): ByteArray {
        val d = Deflater(9, nowrap)
        d.setInput(raw); d.finish()
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(1024)
        while (!d.finished()) out.write(buf, 0, d.deflate(buf))
        d.end()
        return out.toByteArray()
    }

    private val sample = ByteArray(10_000) { (it % 251).toByte() }

    @Test fun inflateIntoFillsTheBufferForBothFraming() {
        for (nowrap in listOf(false, true)) {
            val out = ByteArray(sample.size)
            assertThat(Zlib.inflateInto(deflate(sample, nowrap), out, nowrap)).isEqualTo(sample.size)
            assertThat(out).isEqualTo(sample)
        }
    }

    @Test fun inflateIntoReportsAShortOrTruncatedStream() {
        val z = deflate(sample, false)
        val out = ByteArray(sample.size)
        assertThat(Zlib.inflateInto(z.copyOf(z.size / 2), out)).isLessThan(sample.size)
        // A buffer smaller than the stream stops at the buffer.
        assertThat(Zlib.inflateInto(z, ByteArray(100))).isEqualTo(100)
    }

    @Test fun inflateReturnsTheWholeStreamUnderTheLimit() {
        assertThat(Zlib.inflate(deflate(sample, true), 20_000, nowrap = true)).isEqualTo(sample)
    }

    @Test fun inflateRefusesOutputBeyondTheLimit() {
        assertThat(Zlib.inflate(deflate(sample, true), 5_000, nowrap = true)).isNull()
        assertThat(Zlib.inflate(deflate(ByteArray(2_000_000), false), 800_000)).isNull()
    }

    @Test fun inflateOfATruncatedStreamIsNullOrPartial() {
        val z = deflate(sample, true)
        val cut = z.copyOf(z.size / 2)
        assertThat(Zlib.inflate(cut, 20_000, nowrap = true)).isNull()
        val partial = Zlib.inflate(cut, 20_000, nowrap = true, allowPartial = true)!!
        assertThat(partial.size).isLessThan(sample.size)
        assertThat(partial).isEqualTo(sample.copyOf(partial.size))
    }

    @Test fun corruptDataThrowsDataFormatException() {
        assertThrows(DataFormatException::class.java) { Zlib.inflate(ByteArray(32) { 0x7F }, 1000) }
    }
}

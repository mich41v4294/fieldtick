package app.fieldtick.codec

import com.google.common.truth.Truth.assertThat
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import org.junit.Assert.assertThrows
import org.junit.Test

class ZlibTest {
    private fun deflate(raw: ByteArray, nowrap: Boolean): ByteArray = Zlib.deflate(raw, Deflater.BEST_COMPRESSION, nowrap)

    private val sample = ByteArray(10_000) { (it % 251).toByte() }

    @Test fun deflateRoundTripsThroughBothFramings() {
        for (nowrap in listOf(false, true)) {
            val z = Zlib.deflate(sample, nowrap = nowrap)
            assertThat(z.size).isLessThan(sample.size)
            assertThat(Zlib.inflate(z, sample.size + 16, nowrap = nowrap)).isEqualTo(sample)
            val out = ByteArray(sample.size)
            assertThat(Zlib.inflateInto(z, out, nowrap)).isEqualTo(sample.size)
            assertThat(out).isEqualTo(sample)
        }
    }

    @Test fun deflateRawIsTheZlibStreamWithoutHeaderAndChecksum() {
        val z = Zlib.deflate(sample)
        val raw = Zlib.deflate(sample, nowrap = true)
        // Same deflate core: the raw stream is the zlib one minus its 2-byte header and 4-byte Adler-32.
        assertThat(raw.size).isEqualTo(z.size - 6)
        assertThat(raw.toList()).isEqualTo(z.drop(2).dropLast(4))
        assertThat(Zlib.inflate(raw, sample.size + 16, nowrap = true)).isEqualTo(sample)
    }

    @Test fun deflateLevelChangesTheSizeOnly() {
        val small = Zlib.deflate(sample, level = Deflater.BEST_SPEED, nowrap = true)
        val best = Zlib.deflate(sample, level = Deflater.BEST_COMPRESSION, nowrap = true)
        assertThat(small.size).isAtLeast(best.size)
        assertThat(Zlib.inflate(small, sample.size + 16, nowrap = true)).isEqualTo(sample)
    }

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

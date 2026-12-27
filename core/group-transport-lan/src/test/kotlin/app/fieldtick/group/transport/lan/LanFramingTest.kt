package app.fieldtick.group.transport.lan

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import kotlin.random.Random

class LanFramingTest {
    private fun frames(bytes: ByteArray, max: Int = LanFraming.DEFAULT_MAX_FRAME): List<ByteArray> {
        val r = LanFraming.Reader(ByteArrayInputStream(bytes), max)
        return generateSequence { r.read() }.toList()
    }

    @Test fun roundTripsManyFramesIncludingEmptyKeepalives() {
        val out = ByteArrayOutputStream()
        val bodies = listOf(byteArrayOf(1), ByteArray(300) { it.toByte() }, ByteArray(LanFraming.DEFAULT_MAX_FRAME) { 7 })
        bodies.forEachIndexed { i, b ->
            LanFraming.write(out, b)
            out.write(LanFraming.KEEPALIVE) // keepalives between frames are invisible to the reader
            if (i == 0) out.write(LanFraming.KEEPALIVE)
        }
        val got = frames(out.toByteArray())
        assertThat(got).hasSize(3)
        bodies.zip(got).forEach { (a, b) -> assertThat(b).isEqualTo(a) }
    }

    @Test fun readsFromOneByteAtATimeStream() {
        val data = LanFraming.encode(ByteArray(1000) { it.toByte() }) + LanFraming.encode(byteArrayOf(9, 9))
        val trickle = object : InputStream() {
            var i = 0
            override fun read(): Int = if (i < data.size) data[i++].toInt() and 0xFF else -1
            override fun read(b: ByteArray, off: Int, len: Int): Int = if (i >= data.size) -1 else { b[off] = data[i++]; 1 }
        }
        val r = LanFraming.Reader(trickle)
        assertThat(r.read()!!.size).isEqualTo(1000)
        assertThat(r.read()).isEqualTo(byteArrayOf(9, 9))
        assertThat(r.read()).isNull()
    }

    @Test fun rejectsOversizeLengthBeforeAllocating() {
        // 0x7FFFFFFF announced, nothing follows: must fail on the header, not try to read or allocate 2 GB
        val evil = byteArrayOf(0x7F, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte())
        assertThrows(FrameException::class.java) { frames(evil) }
        val negative = byteArrayOf(0xFF.toByte(), 0, 0, 0)
        assertThrows(FrameException::class.java) { frames(negative) }
        assertThrows(FrameException::class.java) { frames(LanFraming.encode(ByteArray(11), 100), max = 10) }
    }

    @Test fun truncatedFrameIsAnErrorButCleanEndIsNot() {
        val full = LanFraming.encode(ByteArray(50) { 3 })
        assertThat(frames(full)).hasSize(1)
        assertThrows(EOFException::class.java) { frames(full.copyOf(full.size - 1)) }
        assertThrows(EOFException::class.java) { frames(full.copyOf(2)) }
    }

    @Test fun encodeRefusesOversizeBodies() {
        assertThrows(IllegalArgumentException::class.java) { LanFraming.encode(ByteArray(11), 10) }
    }

    @Test fun fuzzNeverCrashesOrOverAllocates() {
        val random = Random(12345)
        repeat(3_000) {
            val data = ByteArray(random.nextInt(0, 400)).also(random::nextBytes)
            // bias some inputs toward plausible small lengths so the body paths are exercised too
            if (data.size >= 4 && random.nextBoolean()) { data[0] = 0; data[1] = 0; data[2] = 0; data[3] = random.nextInt(0, 40).toByte() }
            try {
                frames(data, max = 64)
            } catch (e: FrameException) {
            } catch (e: EOFException) {
            }
        }
    }

    @Test fun fuzzRoundTripOfRandomFrameSequences() {
        val random = Random(99)
        repeat(300) {
            val sent = List(random.nextInt(0, 12)) { ByteArray(random.nextInt(1, 2_000)).also(random::nextBytes) }
            val out = ByteArrayOutputStream()
            sent.forEach { LanFraming.write(out, it) }
            val got = frames(out.toByteArray())
            assertThat(got).hasSize(sent.size)
            sent.zip(got).forEach { (a, b) -> assertThat(b).isEqualTo(a) }
        }
    }
}

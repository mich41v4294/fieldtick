package app.fieldtick.qr

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.util.Random

class QrCodecTest {
    private val payload = FindLink.forUuid("0b6c2f1e-0c3a-4b8e-9f5d-2a7e1c4d8f10")!!.toUri()

    /** Renders [m] like a camera Y plane: [scale] px per module, quiet zone, optional row padding and inversion. */
    private fun luma(m: QrMatrix, scale: Int, stride: Int? = null, invert: Boolean = false, quiet: Int = 4): Triple<ByteArray, Int, Int> {
        val side = (m.size + 2 * quiet) * scale
        val rowStride = stride ?: side
        val out = ByteArray(rowStride * side) { 0x7F }
        for (y in 0 until side) for (x in 0 until side) {
            val mx = x / scale - quiet
            val my = y / scale - quiet
            val dark = m[mx, my]
            out[y * rowStride + x] = if (dark != invert) 0 else 255.toByte()
        }
        return Triple(out, side, rowStride)
    }

    @Test
    fun encodedLinkIsSmallAndDecodesBack() {
        val m = QrEncoder.encode(payload)
        assertThat(m.size).isAtMost(45)
        val (data, side, stride) = luma(m, 6)
        assertThat(QrDecoder.decode(data, side, side, stride)).isEqualTo(payload)
    }

    @Test
    fun decodesWithPaddedRowsAndShortLastRow() {
        val m = QrEncoder.encode(payload)
        val (data, side, stride) = luma(m, 5, stride = (m.size + 8) * 5 + 24)
        // Camera buffers may end after the last pixel row instead of the last stride.
        val trimmed = data.copyOf(stride * (side - 1) + side)
        assertThat(QrDecoder.decode(trimmed, side, side, stride)).isEqualTo(payload)
    }

    @Test
    fun invertedCodeNeedsTheInvertedPass() {
        val m = QrEncoder.encode(payload)
        val (data, side, stride) = luma(m, 6, invert = true)
        assertThat(QrDecoder.decode(data, side, side, stride, tryInverted = false)).isNull()
        assertThat(QrDecoder.decode(data, side, side, stride, tryInverted = true)).isEqualTo(payload)
    }

    @Test
    fun utf8TextAndAllEccLevelsRoundTrip() {
        for (text in listOf("Žluťoučký kůň ☢ µSv/h", "https://example.com/a?b=c", payload)) {
            for (ecc in QrEcc.entries) {
                val m = QrEncoder.encode(text, ecc)
                val (data, side, stride) = luma(m, 5)
                assertThat(QrDecoder.decode(data, side, side, stride)).isEqualTo(text)
            }
        }
    }

    @Test
    fun longPayloadRoundTrips() {
        val text = "A".repeat(1000)
        val m = QrEncoder.encode(text, QrEcc.L)
        val (data, side, stride) = luma(m, 4)
        assertThat(QrDecoder.decode(data, side, side, stride)).isEqualTo(text)
    }

    @Test
    fun noiseAndBlankFramesDecodeToNull() {
        val rnd = Random(3)
        val noise = ByteArray(320 * 240).also(rnd::nextBytes)
        assertThat(QrDecoder.decode(noise, 320, 240, tryInverted = true)).isNull()
        assertThat(QrDecoder.decode(ByteArray(320 * 240), 320, 240, tryInverted = true)).isNull()
    }

    @Test
    fun emptyAndOversizedContentIsRefused() {
        runCatching { QrEncoder.encode("") }.let { assertThat(it.exceptionOrNull()).isInstanceOf(IllegalArgumentException::class.java) }
        runCatching { QrEncoder.encode("x".repeat(4000)) }.let { assertThat(it.exceptionOrNull()).isInstanceOf(IllegalArgumentException::class.java) }
    }

    @Test
    fun matrixAccessIsBoundsSafeAndEqualityIsStructural() {
        val a = QrEncoder.encode(payload)
        assertThat(a[-1, 0]).isFalse()
        assertThat(a[a.size, 0]).isFalse()
        assertThat(a).isEqualTo(QrEncoder.encode(payload))
        assertThat(a).isNotEqualTo(QrEncoder.encode("other"))
        // Finder pattern corner is always dark.
        assertThat(a[0, 0]).isTrue()
    }
}

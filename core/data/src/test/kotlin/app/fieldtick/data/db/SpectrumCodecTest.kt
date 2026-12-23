package app.fieldtick.data.db

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import kotlin.random.Random

class SpectrumCodecTest {
    private fun roundTrip(a: LongArray) = assertThat(SpectrumCodec.decode(SpectrumCodec.encode(a))).isEqualTo(a)

    @Test fun empty() = roundTrip(LongArray(0))
    @Test fun allZero1024() = roundTrip(LongArray(1024))
    @Test fun monotonic() = roundTrip(LongArray(1024) { it.toLong() * 3 })
    @Test fun nonStandardLength() = roundTrip(LongArray(1023) { (it % 17).toLong() })
    @Test fun extremes() = roundTrip(longArrayOf(Long.MAX_VALUE, 0, Long.MIN_VALUE, -1, 1, Long.MAX_VALUE))

    @Test fun realisticSpectrumIsSmall() {
        val rnd = Random(1)
        val counts = LongArray(1024) { ch ->
            val continuum = 4000.0 * kotlin.math.exp(-ch / 150.0)
            val peak = 20_000.0 * kotlin.math.exp(-((ch - 220) * (ch - 220)) / 50.0)
            (continuum + peak + rnd.nextDouble() * 30).toLong()
        }
        val blob = SpectrumCodec.encode(counts)
        assertThat(blob.size).isLessThan(2_500)
        assertThat(SpectrumCodec.decode(blob)).isEqualTo(counts)
    }

    @Test fun randomFuzz() {
        val rnd = Random(7)
        repeat(200) { roundTrip(LongArray(rnd.nextInt(0, 3000)) { rnd.nextLong(0, 1_000_000) }) }
    }

    @Test fun rejectsGarbage() {
        assertThrows(IllegalArgumentException::class.java) { SpectrumCodec.decode(byteArrayOf()) }
        assertThrows(IllegalArgumentException::class.java) { SpectrumCodec.decode(byteArrayOf(1, 2, 3, 4)) }
        assertThrows(IllegalArgumentException::class.java) { SpectrumCodec.decode(byteArrayOf(0x53, 9, 0)) }
        val ok = SpectrumCodec.encode(LongArray(1024) { it.toLong() })
        assertThrows(IllegalArgumentException::class.java) { SpectrumCodec.decode(ok.copyOf(ok.size - 3)) }
    }

    @Test fun converterIsTolerant() {
        val c = Converters()
        assertThat(c.blobToCounts(byteArrayOf(9, 9))).isEmpty()
        assertThat(c.blobToCounts(c.countsToBlob(longArrayOf(5, 6)))).isEqualTo(longArrayOf(5, 6))
        assertThat(c.stringToAlarmLevel("FUTURE_LEVEL")).isEqualTo(app.fieldtick.model.AlarmLevel.NONE)
        assertThat(c.stringToAlarmLevel("DANGER")).isEqualTo(app.fieldtick.model.AlarmLevel.DANGER)
        assertThat(c.stringToPaths(c.pathsToString(listOf("a.jpg", "b.jpg")))).containsExactly("a.jpg", "b.jpg").inOrder()
        assertThat(c.stringToPaths("")).isEmpty()
        assertThat(c.stringToPaths(null)).isEmpty()
    }
}

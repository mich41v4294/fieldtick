package app.fieldtick.data.db

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * What the spectrum along the walk costs in storage: 20 s slices of a 1024-channel detector, encoded by [SpectrumCodec]
 * (the BLOB of `session_spectra.counts`). The figures quoted in docs/DATABASE.md come from this test's output
 * (`println`); the asserts keep them honest.
 */
class SessionSpectrumSizeTest {
    private fun poisson(mean: Double, rnd: Random): Long {
        if (mean <= 0) return 0
        if (mean > 30) return maxOf(0L, Math.round(mean + sqrt(mean) * gauss(rnd)))
        val l = exp(-mean)
        var k = 0L
        var p = 1.0
        do { k++; p *= rnd.nextDouble() } while (p > l)
        return k - 1
    }

    private fun gauss(rnd: Random): Double = sqrt(-2 * ln(rnd.nextDouble().coerceAtLeast(1e-12))) * Math.cos(2 * Math.PI * rnd.nextDouble())

    /** Mean counts per channel of a ground spectrum: falling continuum + a K-40 and a Tl-208 hump, summing to [cps] × [seconds]. */
    private fun slice(cps: Double, seconds: Int, rnd: Random): LongArray {
        val w = DoubleArray(1024) { exp(-it / 220.0) + (if (it in 480..520) 0.06 else 0.0) + (if (it in 850..900) 0.01 else 0.0) }
        val sum = w.sum()
        return LongArray(1024) { poisson(cps * seconds * w[it] / sum, rnd) }
    }

    private fun bytesPerHour(cps: Double, seconds: Int): Pair<Int, Int> {
        val rnd = Random(11)
        val n = 3600 / seconds
        val blob = (0 until n).sumOf { SpectrumCodec.encode(slice(cps, seconds, rnd)).size }
        return blob to n
    }

    @Test fun storageSizePerHour() {
        val sb = StringBuilder("rate | slice | rows/h | BLOB bytes/h | with ~90 B row overhead\n")
        val figures = HashMap<String, Int>()
        for ((cps, seconds) in listOf(5.0 to 20, 40.0 to 20, 300.0 to 20, 5.0 to 10, 5.0 to 60)) {
            val (blob, n) = bytesPerHour(cps, seconds)
            val withRow = blob + n * 90
            figures["$cps/$seconds"] = withRow
            sb.append("$cps cps | $seconds s | $n | $blob | $withRow\n")
        }
        println(sb)
        // A 4 h walk at the default 20 s stays around a megabyte even on a hot site; the quiet case is far below that.
        assertThat(figures.getValue("5.0/20") * 4).isLessThan(500_000)
        assertThat(figures.getValue("300.0/20") * 4).isLessThan(2_000_000)
        assertThat(figures.getValue("5.0/10")).isGreaterThan(figures.getValue("5.0/60"))
    }

    @Test fun anEmptySliceIsAFewBytes() {
        assertThat(SpectrumCodec.encode(LongArray(1024)).size).isLessThan(40)
    }

    @Test fun counterRoundTripKeepsEveryChannel() {
        val c = slice(40.0, 20, Random(3))
        assertThat(SpectrumCodec.decode(SpectrumCodec.encode(c))).isEqualTo(c)
    }
}

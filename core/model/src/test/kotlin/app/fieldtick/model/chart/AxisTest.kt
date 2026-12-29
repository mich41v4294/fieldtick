package app.fieldtick.model.chart

import com.google.common.truth.Truth.assertThat
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import org.junit.Test

/** Characterization: the verbatim old chart helpers (live, sessions, spectrum, elevation profile) against [Axis]. */
class AxisTest {
    private fun legacyNiceCeil(v: Double): Double {
        if (v <= 0 || !v.isFinite()) return 1.0
        val e = 10.0.pow(floor(log10(v)))
        val f = v / e
        val n = when {
            f <= 1.0 -> 1.0
            f <= 2.0 -> 2.0
            f <= 2.5 -> 2.5
            f <= 5.0 -> 5.0
            else -> 10.0
        }
        return n * e
    }

    private fun legacyNiceStep(rough: Double): Double {
        if (!(rough > 0) || !rough.isFinite()) return 1.0
        val base = 10.0.pow(floor(log10(rough)))
        val f = rough / base
        val nice = when {
            f <= 1.0 + 1e-9 -> 1.0
            f <= 2.0 + 1e-9 -> 2.0
            f <= 2.5 + 1e-9 -> 2.5
            f <= 5.0 + 1e-9 -> 5.0
            else -> 10.0
        }
        return nice * base
    }

    private fun legacyElevationTicks(lo: Double, hi: Double, count: Int): List<Double> {
        if (!lo.isFinite() || !hi.isFinite() || hi <= lo) return listOf(lo)
        val raw = (hi - lo) / count.coerceAtLeast(1)
        val mag = 10.0.pow(floor(log10(raw)))
        val step = listOf(1.0, 2.0, 5.0, 10.0).map { it * mag }.first { it >= raw }
        val out = ArrayList<Double>()
        var v = ceil(lo / step) * step
        while (v <= hi + step * 1e-6) { out += v; v += step }
        return out
    }

    private fun legacyCalibrationTicks(lo: Double, hi: Double): List<Double> {
        val span = hi - lo
        if (span <= 0) return emptyList()
        val raw = span / 7
        val mag = 10.0.pow(floor(log10(raw)))
        val step = listOf(1.0, 2.0, 5.0, 10.0).map { it * mag }.first { it >= raw }
        val out = ArrayList<Double>()
        var t = ceil(lo / step) * step
        while (t <= hi + 1e-9) { out += t; t += step }
        return out
    }

    private fun legacyTimeStepLong(span: Long, count: Int): Long {
        val c = longArrayOf(
            60_000, 2 * 60_000, 5 * 60_000, 10 * 60_000, 15 * 60_000, 30 * 60_000,
            3_600_000, 2 * 3_600_000, 3 * 3_600_000, 6 * 3_600_000, 12 * 3_600_000, 24 * 3_600_000,
        )
        return c.firstOrNull { span / it <= count } ?: c.last()
    }

    private val raws = listOf(-1.0, 0.0, Double.NaN, Double.POSITIVE_INFINITY, 0.0003, 0.27, 1.0, 1.0000000001, 2.2, 2.5, 2.6, 3.0, 5.0, 7.5, 10.0, 99.0, 1234.5)

    @Test fun `nice steps match the old ones`() {
        for (r in raws) {
            assertThat(Axis.niceStep(r)).isEqualTo(legacyNiceStep(r))
            assertThat(Axis.niceCeil(r)).isEqualTo(legacyNiceCeil(r))
        }
        assertThat(Axis.niceCeil(0.27)).isWithin(1e-12).of(0.5)
    }

    @Test fun `nice ticks match the elevation profile's and the calibration chart's old ones`() {
        for ((lo, hi) in listOf(312.0 to 478.0, 0.0 to 1023.0, -5.0 to 3.0, 0.0 to 0.04, 100.0 to 100.0, 9.0 to 1.0)) {
            for (c in listOf(0, 2, 4, 7)) {
                assertThat(Axis.niceTicks(lo, hi, c).ifEmpty { listOf(lo) }).isEqualTo(legacyElevationTicks(lo, hi, c))
            }
            assertThat(Axis.niceTicks(lo, hi, 7)).isEqualTo(legacyCalibrationTicks(lo, hi))
        }
    }

    @Test fun `time steps keep the session chart's whole-step counting`() {
        for (span in listOf(30_000L, 4 * 60_000L, 4 * 60_000L + 59_000L, 5 * 60_000L, 59 * 60_000L, 8 * 3_600_000L, 90 * 3_600_000L)) {
            for (c in listOf(2, 4, 6)) {
                assertThat(Axis.timeStepMs(span.toDouble(), c, wholeSteps = true).toLong()).isEqualTo(legacyTimeStepLong(span, c))
            }
        }
        // The elevation profile counts fractional steps, and starts at ten seconds.
        assertThat(Axis.timeStepMs(25e3, 4, Axis.TIME_STEPS_FINE_MS)).isEqualTo(10e3)
        assertThat(Axis.timeStepMs(5.9 * 60e3, 4)).isEqualTo(2 * 60e3)
    }

    @Test fun `log fraction runs from the low to the high end`() {
        assertThat(Axis.logFraction(0.1, 0.1, 10.0)).isEqualTo(0.0)
        assertThat(Axis.logFraction(10.0, 0.1, 10.0)).isEqualTo(1.0)
        assertThat(Axis.logFraction(1.0, 0.1, 10.0)).isWithin(1e-12).of(0.5)
    }
}

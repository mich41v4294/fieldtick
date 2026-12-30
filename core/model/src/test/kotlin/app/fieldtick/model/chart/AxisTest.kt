package app.fieldtick.model.chart

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AxisTest {
    private fun assertTicks(actual: List<Double>, vararg expected: Double) {
        assertThat(actual).hasSize(expected.size)
        for (i in expected.indices) assertThat(actual[i]).isWithin(1e-9).of(expected[i])
    }

    @Test fun `nice steps are 1, 2, 2_5 or 5 times a power of ten, rounded up`() {
        val cases = mapOf(0.13 to 0.2, 0.21 to 0.25, 0.0003 to 0.0005, 1.0 to 1.0, 1.0000000001 to 1.0, 2.2 to 2.5, 2.6 to 5.0, 3.0 to 5.0, 7.5 to 10.0, 99.0 to 100.0, 1234.5 to 2000.0)
        for ((raw, step) in cases) assertThat(Axis.niceStep(raw)).isWithin(step * 1e-12).of(step)
        for (bad in listOf(-1.0, 0.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertThat(Axis.niceStep(bad)).isEqualTo(1.0)
            assertThat(Axis.niceCeil(bad)).isEqualTo(1.0)
        }
    }

    @Test fun `the ceiling has no tolerance and the step has a tiny one`() {
        assertThat(Axis.niceCeil(0.27)).isWithin(1e-12).of(0.5)
        assertThat(Axis.niceCeil(2.2)).isWithin(1e-12).of(2.5)
        assertThat(Axis.niceCeil(1.0000000001)).isWithin(1e-12).of(2.0)
        assertThat(Axis.niceStep(1.0000000001)).isEqualTo(1.0)
        assertThat(Axis.niceStep(0.7)).isEqualTo(1.0)
        assertThat(Axis.niceStep(380.0)).isEqualTo(500.0)
        assertThat(Axis.niceStep(600.0)).isEqualTo(1000.0)
    }

    @Test fun `nice ticks cover the range with round numbers`() {
        assertTicks(Axis.niceTicks(312.0, 478.0, 4), 350.0, 400.0, 450.0)
        assertTicks(Axis.niceTicks(0.0, 1023.0, 7), 0.0, 200.0, 400.0, 600.0, 800.0, 1000.0)
        assertTicks(Axis.niceTicks(-5.0, 3.0, 4), -4.0, -2.0, 0.0, 2.0)
        assertThat(Axis.niceTicks(100.0, 100.0, 4)).isEmpty()
        assertThat(Axis.niceTicks(9.0, 1.0, 4)).isEmpty()
        assertThat(Axis.niceTicks(0.0, Double.NaN, 4)).isEmpty()
        // A tick a hair above the end still counts, one a whole step above does not.
        assertTicks(Axis.niceTicks(0.0, 999.9999999, 5), 0.0, 200.0, 400.0, 600.0, 800.0, 1000.0)
    }

    @Test fun `linear ticks are the multiples of the step inside the range`() {
        assertTicks(Axis.linearTicks(0.0, 5.0, 2.0), 0.0, 2.0, 4.0)
        assertTicks(Axis.linearTicks(1.0, 5.0, 2.5), 2.5, 5.0)
        assertTicks(Axis.linearTicks(0.0, 0.4, 0.1), 0.0, 0.1, 0.2, 0.3, 0.4)
        assertThat(Axis.linearTicks(0.0, 5.0, 0.0)).isEmpty()
        assertThat(Axis.linearTicks(0.0, 5.0, Double.NaN)).isEmpty()
        assertThat(Axis.linearTicks(5.0, 0.0, 1.0)).isEmpty()
    }

    @Test fun `log ticks are the decades up to the top`() {
        assertTicks(Axis.logTicks(0.1, 10.0), 0.1, 1.0, 10.0)
        assertTicks(Axis.logTicks(0.01, 0.5), 0.01, 0.1)
        assertThat(Axis.logTicks(0.0, 10.0)).isEmpty()
    }

    @Test fun `time steps keep the session chart's whole-step counting`() {
        val whole = mapOf(30_000L to 60e3, 4 * 60_000L to 60e3, 4 * 60_000L + 59_000L to 60e3, 5 * 60_000L to 120e3, 59 * 60_000L to 15 * 60e3, 8 * 3_600_000L to 2 * 3_600e3, 90 * 3_600_000L to 24 * 3_600e3)
        for ((span, step) in whole) assertThat(Axis.timeStepMs(span.toDouble(), 4, wholeSteps = true)).isEqualTo(step)
        // Fractional counting: 4 min 59 s is 4.98 steps of a minute, too many for four.
        assertThat(Axis.timeStepMs(4 * 60e3 + 59e3, 4)).isEqualTo(2 * 60e3)
        // The elevation profile starts at ten seconds.
        assertThat(Axis.timeStepMs(25e3, 4, Axis.TIME_STEPS_FINE_MS)).isEqualTo(10e3)
        assertThat(Axis.timeStepMs(5.9 * 60e3, 4)).isEqualTo(2 * 60e3)
    }

    @Test fun `time ticks sit on round minutes of the local clock`() {
        val hour = 3_600_000.0
        // 10:20 to 14:50 UTC, about four ticks: whole hours every hour (4.5 h / 1 h = 4 whole steps).
        val from = 10 * hour + 20 * 60e3
        val to = 14 * hour + 50 * 60e3
        assertThat(Axis.timeTicks(from, to, 4, wholeSteps = true)).containsExactly(11 * hour, 12 * hour, 13 * hour, 14 * hour).inOrder()
        // In a zone one hour ahead the same instants are local 11:20..15:50, but the ticks are still on local hours.
        for (t in Axis.timeTicks(from, to, 4, zoneOffsetMs = hour, wholeSteps = true)) assertThat((t + hour) % hour).isEqualTo(0.0)
        // The finer list starts at ten seconds and counts fractional steps.
        assertThat(Axis.timeTicks(0.0, 25e3, 4, candidates = Axis.TIME_STEPS_FINE_MS)).containsExactly(0.0, 10e3, 20e3).inOrder()
        assertThat(Axis.timeTicks(5.0, 5.0, 4)).containsExactly(5.0)
    }

    @Test fun `log fraction runs from the low to the high end and its inverse returns`() {
        assertThat(Axis.logFraction(0.1, 0.1, 10.0)).isEqualTo(0.0)
        assertThat(Axis.logFraction(10.0, 0.1, 10.0)).isEqualTo(1.0)
        assertThat(Axis.logFraction(1.0, 0.1, 10.0)).isWithin(1e-12).of(0.5)
        assertThat(Axis.logValue(0.5, 0.1, 10.0)).isWithin(1e-12).of(1.0)
        assertThat(Axis.logValue(2.0, 0.1, 10.0)).isWithin(1e-9).of(10.0)
        assertThat(Axis.logValue(-1.0, 0.1, 10.0)).isWithin(1e-12).of(0.1)
    }
}

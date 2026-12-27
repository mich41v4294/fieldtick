package app.fieldtick.data.doselog

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

@RunWith(RobolectricTestRunner::class)
class DoseMathTest {
    private val prague = ZoneId.of("Europe/Prague")
    private fun ms(z: ZonedDateTime) = z.toInstant().toEpochMilli()
    private fun s(t: Long, rate: Double, e: Long = t) = DoseSample(wallMs = t, elapsedMs = e, rateMicroSvH = rate)

    // ---- integration of dose-rate samples ----------------------------------------------------------------------

    @Test fun constantRateOverAnHour() {
        val samples = (0..3600).map { s(it * 1_000L, 1.0) }
        assertThat(DoseMath.curve(samples).total).isWithin(1e-9).of(1.0)
    }

    @Test fun variableIntervalsAreWeightedByLength() {
        // 0 -> 3.6 µSv/h over 1 s (mean 1.8 µSv/h = 0.0005 µSv), then 3.6 µSv/h for 4 s (0.004 µSv)
        val c = DoseMath.curve(listOf(s(0, 0.0), s(1_000, 3.6), s(5_000, 3.6)))
        assertThat(c.total).isWithin(1e-9).of(0.0005 + 0.004)
    }

    @Test fun gapsLongerThanTheLimitAddNothingAndStayFlat() {
        val c = DoseMath.curve(listOf(s(0, 3.6), s(5_000, 3.6), s(65_000, 3600.0), s(70_000, 3600.0)))
        // 5 s at 3.6 µSv/h = 0.005; the 60 s gap contributes nothing; 5 s at 3600 µSv/h = 5.0
        assertThat(c.total).isWithin(1e-9).of(5.005)
        assertThat(c.valueAt(35_000)).isWithin(1e-9).of(0.005)
    }

    @Test fun limitCanBeWidenedForSparseLogs() {
        val sparse = listOf(s(0, 36.0), s(60_000, 36.0))
        assertThat(DoseMath.curve(sparse).total).isEqualTo(0.0)
        assertThat(DoseMath.curve(sparse, maxGapMs = 120_000).total).isWithin(1e-9).of(0.6)
    }

    @Test fun nonFiniteRatesAndUnorderedInputAreHandled() {
        val c = DoseMath.curve(listOf(s(2_000, 3.6), s(0, 3.6), s(1_000, Double.NaN)))
        assertThat(c.total).isEqualTo(0.0) // both neighbours of the NaN reading are skipped
        assertThat(DoseMath.curve(emptyList()).total).isEqualTo(0.0)
    }

    @Test fun wallClockJumpsDoNotInflateTheDose() {
        // monotonic clock says 1 s, wall clock jumped 1 h: the shorter interval is used
        val c = DoseMath.curve(listOf(DoseSample(0, 0, 3600.0), DoseSample(3_600_000, 1_000, 3600.0)))
        assertThat(c.total).isWithin(1e-9).of(1.0) // 3600 µSv/h for the shorter (monotonic) 1 s
    }

    // ---- reference background -----------------------------------------------------------------------------------

    @Test fun backgroundComparisonUnits() {
        assertThat(DoseComparison.microSvPerDay(0.10)).isWithin(1e-12).of(2.4)
        assertThat(DoseComparison.backgroundDays(24.0, 0.10)).isWithin(1e-9).of(10.0)
        assertThat(DoseComparison.backgroundDays(1_000.0, 0.0)).isNull()
        assertThat(DoseComparison.backgroundDays(1_000.0, Double.NaN)).isNull()
        assertThat(DoseComparison.DEFAULT_BACKGROUND_MICRO_SV_H).isEqualTo(app.fieldtick.model.DoseLogConfig.DEFAULT_BACKGROUND_MICRO_SV_H)
    }

    // ---- detector counter ---------------------------------------------------------------------------------------

    private fun r(t: Long, v: Double) = CounterReading(t, v)

    @Test fun counterSumsIncreases() {
        val c = DoseMath.counter(listOf(r(0, 10.0), r(1_000, 10.5), r(2_000, 12.0)))!!
        assertThat(c.microSv).isWithin(1e-9).of(2.0)
        assertThat(c.resets).isEqualTo(0)
        assertThat(c.curve.valueAt(1_000)).isWithin(1e-9).of(0.5)
    }

    @Test fun counterNeedsTwoReadingsAndIgnoresBadOnes() {
        assertThat(DoseMath.counter(listOf(r(0, 10.0)))).isNull()
        assertThat(DoseMath.counter(listOf(r(0, 10.0), r(1, Double.NaN), r(2, -1.0)))).isNull()
        assertThat(DoseMath.counter(listOf(r(2_000, 12.0), r(0, 10.0)))!!.microSv).isWithin(1e-9).of(2.0)
    }

    @Test fun counterResetAddsTheDoseSinceTheReset() {
        // counter 100 -> reset -> 0.4 -> 1.0: 0.4 counted since reset, then 0.6 more
        val c = DoseMath.counter(listOf(r(0, 100.0), r(1_000, 100.2), r(2_000, 0.4), r(3_000, 1.0)))!!
        assertThat(c.resets).isEqualTo(1)
        assertThat(c.microSv).isWithin(1e-9).of(0.2 + 0.4 + 0.6)
    }

    @Test fun counterWraparoundIsDistinguishedFromAReset() {
        val wrap = 1_000.0
        val c = DoseMath.counter(listOf(r(0, 990.0), r(1_000, 5.0)), wrapAtMicroSv = wrap)!!
        assertThat(c.resets).isEqualTo(1)
        assertThat(c.microSv).isWithin(1e-9).of(15.0) // 5 + 1000 - 990
        // without a known range the same drop is a reset
        assertThat(DoseMath.counter(listOf(r(0, 990.0), r(1_000, 5.0)))!!.microSv).isWithin(1e-9).of(5.0)
        // a drop that is not from near the top to near zero is a reset even with a known range
        assertThat(DoseMath.counter(listOf(r(0, 500.0), r(1_000, 5.0)), wrapAtMicroSv = wrap)!!.microSv).isWithin(1e-9).of(5.0)
    }

    @Test fun counterPayloadRoundTrip() {
        assertThat(DoseMath.parseCounterPayload(DoseMath.counterPayload(12.345))).isWithin(1e-12).of(12.345)
        assertThat(DoseMath.parseCounterPayload("not json")).isNull()
        assertThat(DoseMath.parseCounterPayload("""{"uSv":-1}""")).isNull()
        assertThat(DoseMath.parseCounterPayload("""{"x":1}""")).isNull()
    }

    @Test fun counterCoversSessionRule() {
        val c = DoseMath.counter(listOf(r(0, 0.0), r(3_000_000, 1.0)))!! // 50 min
        assertThat(DoseMath.counterCoversSession(c, 0, 3_000_000)).isTrue()
        assertThat(DoseMath.counterCoversSession(c, 0, 3_300_000)).isTrue() // 90 %
        assertThat(DoseMath.counterCoversSession(c, 0, 6_000_000)).isFalse() // 50 %: counter appeared late
        assertThat(DoseMath.counterCoversSession(c, -100_000, 3_000_000)).isTrue() // all but under two minutes
        assertThat(DoseMath.counterCoversSession(c, 0, 0)).isTrue()
    }

    // ---- day attribution ----------------------------------------------------------------------------------------

    @Test fun sessionInOneDayIsNotSplit() {
        val t = ms(ZonedDateTime.of(2026, 5, 1, 10, 0, 0, 0, prague))
        val m = DoseMath.splitByDay(3.0, t, t + 3_600_000, prague, null)
        assertThat(m).containsExactly(LocalDate.of(2026, 5, 1), 3.0)
    }

    @Test fun acrossMidnightSplitsByTimeWithoutShape() {
        val a = ms(ZonedDateTime.of(2026, 5, 1, 23, 0, 0, 0, prague))
        val b = ms(ZonedDateTime.of(2026, 5, 2, 3, 0, 0, 0, prague))
        val m = DoseMath.splitByDay(4.0, a, b, prague, null)
        assertThat(m[LocalDate.of(2026, 5, 1)]).isWithin(1e-9).of(1.0)
        assertThat(m[LocalDate.of(2026, 5, 2)]).isWithin(1e-9).of(3.0)
    }

    @Test fun acrossMidnightFollowsTheDoseCurveWhenThereIsOne() {
        val a = ms(ZonedDateTime.of(2026, 5, 1, 23, 0, 0, 0, prague))
        val mid = ms(ZonedDateTime.of(2026, 5, 2, 0, 0, 0, 0, prague))
        val b = ms(ZonedDateTime.of(2026, 5, 2, 1, 0, 0, 0, prague))
        // all the dose is collected in the first hour (before midnight)
        val shape = DoseCurve(longArrayOf(a, mid, b), doubleArrayOf(0.0, 2.0, 2.0))
        val m = DoseMath.splitByDay(2.0, a, b, prague, shape)
        assertThat(m[LocalDate.of(2026, 5, 1)]).isWithin(1e-9).of(2.0)
        assertThat(m.containsKey(LocalDate.of(2026, 5, 2))).isFalse()
    }

    @Test fun springForwardDayHasTwentyThreeHours() {
        // 2026-03-29: 02:00 CET jumps to 03:00 CEST. 23:00 on the 28th to 03:00 on the 29th is 3 real hours: 1 h + 2 h.
        val a = ms(ZonedDateTime.of(2026, 3, 28, 23, 0, 0, 0, prague))
        val b = ms(ZonedDateTime.of(2026, 3, 29, 3, 0, 0, 0, prague))
        assertThat(b - a).isEqualTo(3 * 3_600_000L)
        val m = DoseMath.splitByDay(3.0, a, b, prague, null)
        assertThat(m[LocalDate.of(2026, 3, 28)]).isWithin(1e-9).of(1.0)
        assertThat(m[LocalDate.of(2026, 3, 29)]).isWithin(1e-9).of(2.0)
    }

    @Test fun fallBackDayHasTwentyFiveHours() {
        // 2026-10-25: 03:00 CEST falls back to 02:00 CET. 23:00 on the 24th to 04:00 on the 25th is 6 real hours: 1 h + 5 h.
        val a = ms(ZonedDateTime.of(2026, 10, 24, 23, 0, 0, 0, prague))
        val b = ms(ZonedDateTime.of(2026, 10, 25, 4, 0, 0, 0, prague))
        assertThat(b - a).isEqualTo(6 * 3_600_000L)
        val m = DoseMath.splitByDay(6.0, a, b, prague, null)
        assertThat(m[LocalDate.of(2026, 10, 24)]).isWithin(1e-9).of(1.0)
        assertThat(m[LocalDate.of(2026, 10, 25)]).isWithin(1e-9).of(5.0)
    }

    @Test fun theSameInstantsLandOnDifferentDaysInDifferentZones() {
        val a = ZonedDateTime.of(2026, 6, 1, 23, 30, 0, 0, ZoneId.of("UTC")).toInstant().toEpochMilli()
        val b = a + 3_600_000
        val utc = DoseMath.splitByDay(2.0, a, b, ZoneId.of("UTC"), null)
        assertThat(utc.keys).containsExactly(LocalDate.of(2026, 6, 1), LocalDate.of(2026, 6, 2))
        val cz = DoseMath.splitByDay(2.0, a, b, prague, null) // 01:30-02:30 local on the 2nd
        assertThat(cz).containsExactly(LocalDate.of(2026, 6, 2), 2.0)
        val nz = DoseMath.splitByDay(2.0, a, b, ZoneId.of("Pacific/Auckland"), null) // 11:30-12:30 local on the 2nd
        assertThat(nz).containsExactly(LocalDate.of(2026, 6, 2), 2.0)
    }

    @Test fun multiDaySessionSharesAddUp() {
        val a = ms(ZonedDateTime.of(2026, 12, 30, 12, 0, 0, 0, prague))
        val b = ms(ZonedDateTime.of(2027, 1, 2, 12, 0, 0, 0, prague))
        val m = DoseMath.splitByDay(72.0, a, b, prague, null)
        assertThat(m.values.sum()).isWithin(1e-9).of(72.0)
        assertThat(m.keys).containsExactly(LocalDate.of(2026, 12, 30), LocalDate.of(2026, 12, 31), LocalDate.of(2027, 1, 1), LocalDate.of(2027, 1, 2)).inOrder()
        assertThat(m[LocalDate.of(2026, 12, 31)]).isWithin(1e-9).of(24.0)
    }

    @Test fun zeroOrBrokenTotalsGiveNothing() {
        assertThat(DoseMath.splitByDay(0.0, 0, 1000, prague, null)).isEmpty()
        assertThat(DoseMath.splitByDay(Double.NaN, 0, 1000, prague, null)).isEmpty()
    }
}

package app.fieldtick.wear.logic

import app.fieldtick.model.AlarmLevel
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.util.Locale

class SparklineBufferTest {
    @Test fun windowReturnsOldestFirst() {
        val b = SparklineBuffer(10)
        for (i in 0 until 5) b.add(i * 1000L, i.toFloat(), i * 10f)
        val w = b.window(nowMs = 4000, windowMs = 2000)
        assertThat(w.map { it.tMs }).containsExactly(2000L, 3000L, 4000L).inOrder()
        assertThat(w.last().cps).isEqualTo(40f)
    }

    @Test fun ringOverwritesOldest() {
        val b = SparklineBuffer(3)
        for (i in 0 until 7) b.add(i.toLong(), i.toFloat(), 0f)
        assertThat(b.size).isEqualTo(3)
        assertThat(b.window(100, 1000).map { it.doseRate }).containsExactly(4f, 5f, 6f).inOrder()
    }

    @Test fun ignoresOutOfOrderAndClears() {
        val b = SparklineBuffer(5)
        b.add(1000, 1f, 1f)
        b.add(500, 9f, 9f)
        assertThat(b.size).isEqualTo(1)
        b.add(1000, 2f, 2f) // same timestamp allowed
        assertThat(b.size).isEqualTo(2)
        b.clear()
        assertThat(b.window(2000, 10_000)).isEmpty()
    }

    @Test fun windowExcludesFutureSamples() {
        val b = SparklineBuffer(5)
        b.add(1000, 1f, 1f)
        b.add(5000, 2f, 2f)
        assertThat(b.window(nowMs = 3000, windowMs = 5000).map { it.tMs }).containsExactly(1000L)
    }

    @Test fun segmentsBreakOnGaps() {
        val pts = listOf(0L, 1000L, 2000L, 9000L, 10000L, 30000L).map { SparkPoint(it, 1f, 1f) }
        val segs = pts.segments(gapMs = 5000)
        assertThat(segs.map { s -> s.map { it.tMs } })
            .containsExactly(listOf(0L, 1000L, 2000L), listOf(9000L, 10000L), listOf(30000L)).inOrder()
        assertThat(emptyList<SparkPoint>().segments(5000)).isEmpty()
    }
}

class SparkRangeTest {
    @Test fun enforcesMinimumSpanAroundData() {
        val noise = listOf(0.10f, 0.12f, 0.095f, 0.115f, 0.105f)
        val live = SparkRange.of(noise, minAbsSpan = 0.02f, minRelSpan = SparkRange.LIVE_MIN_REL_SPAN)!!
        // Background noise (±15 %) occupies under a third of the live sparkline's height.
        assertThat(noise.maxOf { live.normalise(it) } - noise.minOf { live.normalise(it) }).isLessThan(0.3f)
        val r = SparkRange.of(listOf(0.10f, 0.11f, 0.105f), minAbsSpan = 0.02f, minRelSpan = 0.3f)!!
        assertThat(r.hi - r.lo).isWithin(1e-6f).of(0.0315f) // 30 % of mean 0.105
        assertThat(r.normalise(0.105f)).isWithin(0.01f).of(0.5f)
    }

    @Test fun neverBelowZeroForPositiveData() {
        val r = SparkRange.of(listOf(0.001f, 0.002f), minAbsSpan = 0.02f, minRelSpan = 0.3f)!!
        assertThat(r.lo).isEqualTo(0f)
        assertThat(r.hi).isWithin(1e-6f).of(0.02f)
    }

    @Test fun includesBaselineAndWideRange() {
        val r = SparkRange.of(listOf(1f, 5f), minAbsSpan = 0.02f, minRelSpan = 0.3f, baseline = 0.2f)!!
        assertThat(r.lo).isEqualTo(0.2f)
        assertThat(r.hi).isEqualTo(5f)
        assertThat(r.normalise(100f)).isEqualTo(1f)
        assertThat(r.normalise(-1f)).isEqualTo(0f)
    }

    @Test fun emptyOrNonFinite() {
        assertThat(SparkRange.of(emptyList(), 1f, 0.3f)).isNull()
        assertThat(SparkRange.of(listOf(Float.NaN), 1f, 0.3f)).isNull()
    }

    @Test fun windowCycling() {
        assertThat(SparkWindow.S30.next()).isEqualTo(SparkWindow.S60)
        assertThat(SparkWindow.M5.next()).isEqualTo(SparkWindow.M5)
        assertThat(SparkWindow.S30.previous()).isEqualTo(SparkWindow.S30)
        assertThat(SparkWindow.fromOrdinal(99)).isEqualTo(SparkWindow.DEFAULT)
    }
}

class AlarmHistoryTest {
    @Test fun newestFirstAndBounded() {
        val h = AlarmHistory(capacity = 3, collapseMs = 0)
        for (i in 1..5) h.add(AlarmEvent(AlarmLevel.NOTICE, "n$i", i * 100_000L))
        assertThat(h.events.map { it.text }).containsExactly("n5", "n4", "n3").inOrder()
    }

    @Test fun collapsesIdenticalBursts() {
        val h = AlarmHistory(capacity = 10, collapseMs = 60_000)
        h.add(AlarmEvent(AlarmLevel.CONNECTION_LOST, "No data", 0, local = true))
        h.add(AlarmEvent(AlarmLevel.CONNECTION_LOST, "No data", 30_000, local = true))
        h.add(AlarmEvent(AlarmLevel.CONNECTION_LOST, "No data", 60_000, local = true))
        assertThat(h.events).hasSize(1)
        assertThat(h.events[0].count).isEqualTo(3)
        assertThat(h.events[0].wallMs).isEqualTo(60_000)
        // Later than the collapse window → new entry.
        h.add(AlarmEvent(AlarmLevel.CONNECTION_LOST, "No data", 200_000, local = true))
        assertThat(h.events).hasSize(2)
        // Different level or source → new entry.
        h.add(AlarmEvent(AlarmLevel.DANGER, "No data", 200_001, local = true))
        h.add(AlarmEvent(AlarmLevel.DANGER, "No data", 200_002, local = false))
        assertThat(h.events).hasSize(4)
    }

    @Test fun encodeDecodeRoundTrip() {
        val h = AlarmHistory()
        h.add(AlarmEvent(AlarmLevel.WARNING, "Hot | ×12\nline", 1_700_000_000_000, local = false))
        h.add(AlarmEvent(AlarmLevel.NOTICE, "a\rb", 1_700_000_050_000))
        h.add(AlarmEvent(AlarmLevel.CONNECTION_LOST, "Phone silent", 1_700_000_100_000, local = true))
        val back = AlarmHistory.decode(h.encode())
        assertThat(back.events.map { it.level })
            .containsExactly(AlarmLevel.CONNECTION_LOST, AlarmLevel.NOTICE, AlarmLevel.WARNING).inOrder()
        assertThat(back.events[0].local).isTrue()
        assertThat(back.events[1].text).isEqualTo("a b") // CR flattened
        assertThat(back.events[2].text).isEqualTo("Hot | ×12 line") // newline flattened, pipe kept
        assertThat(back.events[2].wallMs).isEqualTo(1_700_000_000_000)
    }

    @Test fun decodeToleratesGarbage() {
        val back = AlarmHistory.decode("garbage\n9|1|0|1|bad level\n2|x|0|1|bad time\n1|5|0|2|ok")
        assertThat(back.events.map { it.text }).containsExactly("ok")
        assertThat(back.events[0].count).isEqualTo(2)
        assertThat(AlarmHistory.decode(null).events).isEmpty()
        assertThat(AlarmHistory.decode("").events).isEmpty()
    }
}

class FmtTest {
    private val en = Locale.ROOT
    private val cs = Locale.forLanguageTag("cs-CZ")

    @Test fun doseRateDigits() {
        assertThat(Fmt.doseRate(0.1234f, en)).isEqualTo("0.123")
        assertThat(Fmt.doseRate(1.234f, en)).isEqualTo("1.23")
        assertThat(Fmt.doseRate(12.34f, en)).isEqualTo("12.3")
        assertThat(Fmt.doseRate(123.4f, en)).isEqualTo("123")
        assertThat(Fmt.doseRate(Float.NaN, en)).isEqualTo("–")
        assertThat(Fmt.doseRate(0.1234f, cs)).isEqualTo("0,123")
    }

    @Test fun others() {
        assertThat(Fmt.cps(42.26f, en)).isEqualTo("42.3")
        assertThat(Fmt.cps(420.6f, en)).isEqualTo("421")
        assertThat(Fmt.ratio(2.44f, en)).isEqualTo("×2.4")
        assertThat(Fmt.ratio(12.6f, en)).isEqualTo("×13")
        assertThat(Fmt.ratio(Float.NaN, en)).isEqualTo("–")
        assertThat(Fmt.sigma(4.25f, en)).isEqualTo("4.3σ")
        assertThat(Fmt.sigma(-1f, en)).isEqualTo("\u22121.0σ")
        assertThat(Fmt.sigma(Float.NaN, en)).isEqualTo("–")
        assertThat(Fmt.dose(0.4219f, en)).isEqualTo("0.422")
        assertThat(Fmt.errPct(7.6f)).isEqualTo("±8%")
        assertThat(Fmt.errPct(Float.NaN)).isEqualTo("")
    }

    @Test fun ages() {
        assertThat(Fmt.age(500)).isEqualTo("0 s")
        assertThat(Fmt.age(23_400)).isEqualTo("23 s")
        assertThat(Fmt.age(180_000)).isEqualTo("3 min")
        assertThat(Fmt.age(3 * 3_600_000L)).isEqualTo("3 h")
    }

    /** An unknown dose (NaN, from a detector whose dose channel failed) breaks the sparkline. */
    @Test fun unknownValuesBreakTheLine() {
        val pts = listOf(
            SparkPoint(0, 0.2f, 20f), SparkPoint(1_000, Float.NaN, 21f), SparkPoint(2_000, 0.3f, 22f), SparkPoint(3_000, 0.3f, 22f),
        )
        assertThat(pts.finiteRuns { it.doseRate }.map { r -> r.map { it.tMs } }).containsExactly(listOf(0L), listOf(2_000L, 3_000L)).inOrder()
        assertThat(pts.finiteRuns { it.cps }).hasSize(1)
    }
}

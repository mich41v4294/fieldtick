package app.fieldtick.sessions.chart

import app.fieldtick.data.db.ChartPoint
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ChartEnvelopeTest {
    private fun p(t: Long, mn: Double, avg: Double, mx: Double, n: Int = 1) = EnvelopePoint(t, mn, avg, mx, n)

    @Test fun fromChartPointsPicksDoseOrCpsAndDropsBadRows() {
        val pts = listOf(
            ChartPoint(1, 2000, 15.0, 10.0, 20.0, 0.2, 0.1, 0.3, 4),
            ChartPoint(0, 1000, 15.0, 10.0, 20.0, Double.NaN, 0.1, 0.3, 4),
            ChartPoint(2, 3000, 15.0, 10.0, 20.0, 0.2, 0.1, 0.3, 0),
        )
        assertThat(ChartEnvelope.fromChartPoints(pts)).containsExactly(p(2000, 0.1, 0.2, 0.3, 4))
        assertThat(ChartEnvelope.fromChartPoints(pts, cps = true).map { it.avg }).containsExactly(15.0, 15.0).inOrder()
    }

    @Test fun downsampleMergesColumnsWithWeightedAverage() {
        val pts = listOf(p(0, 1.0, 2.0, 3.0, 1), p(10, 0.5, 4.0, 9.0, 3), p(60, 1.0, 1.0, 1.0, 2), p(99, 2.0, 2.0, 2.0, 2))
        val out = ChartEnvelope.downsample(pts, columns = 2, fromMs = 0, toMs = 100)
        assertThat(out).hasSize(2)
        assertThat(out[0].min).isEqualTo(0.5)
        assertThat(out[0].max).isEqualTo(9.0)
        assertThat(out[0].avg).isWithin(1e-9).of((2.0 * 1 + 4.0 * 3) / 4)
        assertThat(out[0].n).isEqualTo(4)
        assertThat(out[0].tMs).isEqualTo(0)
        assertThat(out[1].avg).isWithin(1e-9).of(1.5)
    }

    @Test fun downsampleKeepsSmallInputsAndSkipsEmptyColumns() {
        val pts = listOf(p(0, 1.0, 1.0, 1.0), p(100, 1.0, 1.0, 1.0))
        assertThat(ChartEnvelope.downsample(pts, 10, 0, 100)).isEqualTo(pts)
        val many = (0 until 10).map { p(it.toLong(), 1.0, 1.0, 1.0) } + (0 until 10).map { p(900L + it, 2.0, 2.0, 2.0) }
        val out = ChartEnvelope.downsample(many, 10, 0, 1000)
        assertThat(out).hasSize(2) // only the first and last column have data
        assertThat(ChartEnvelope.downsample(emptyList(), 10, 0, 1)).isEmpty()
    }

    @Test fun segmentsBreakOnOutages() {
        val pts = (0 until 10).map { p(it * 30_000L, 1.0, 1.0, 1.0) } + (0 until 5).map { p(1_200_000L + it * 30_000L, 1.0, 1.0, 1.0) }
        val segs = ChartEnvelope.segments(pts)
        assertThat(segs.map { it.size }).containsExactly(10, 5).inOrder()
        assertThat(ChartEnvelope.segments(emptyList())).isEmpty()
        assertThat(ChartEnvelope.typicalStepMs(pts)).isEqualTo(30_000)
    }

    @Test fun rangesAndTicks() {
        val pts = listOf(p(0, 0.1, 0.14, 0.2), p(1, 0.5, 2.0, 2.48))
        val (lo, hi) = ChartEnvelope.linearRange(pts, 1.0, null)
        assertThat(lo).isEqualTo(0.0)
        assertThat(hi).isEqualTo(5.0)
        assertThat(ChartEnvelope.linearTicks(5.0)).containsExactly(0.0, 2.0, 4.0).inOrder()
        assertThat(ChartEnvelope.niceCeil(0.27)).isWithin(1e-12).of(0.5)
        assertThat(ChartEnvelope.niceCeil(2.2)).isWithin(1e-12).of(2.5)
        val (llo, lhi) = ChartEnvelope.logRange(pts)
        assertThat(llo).isWithin(1e-12).of(0.1)
        assertThat(lhi).isWithin(1e-12).of(10.0)
        assertThat(ChartEnvelope.logTicks(0.1, 10.0)).hasSize(3)
        assertThat(ChartEnvelope.linearRange(emptyList()).second).isGreaterThan(0.0)
    }

    @Test fun timeTicksAlignToRoundTimes() {
        val from = 9 * 3_600_000L + 12 * 60_000L
        val to = 13 * 3_600_000L + 40 * 60_000L
        val ticks = ChartEnvelope.timeTicks(from, to, count = 4)
        assertThat(ticks).isNotEmpty()
        assertThat(ticks.size).isAtMost(5)
        ticks.forEach { assertThat(it % 3_600_000L).isEqualTo(0L) }
        // With a +1 h zone offset ticks still land on local round hours.
        ChartEnvelope.timeTicks(from, to, 4, zoneOffsetMs = 3_600_000L).forEach { assertThat((it + 3_600_000L) % 3_600_000L).isEqualTo(0L) }
    }

    @Test fun nearestAndPeak() {
        val pts = listOf(p(0, 1.0, 1.0, 1.0), p(10, 1.0, 1.0, 5.0), p(20, 1.0, 1.0, 2.0))
        assertThat(ChartEnvelope.nearest(pts, 14)!!.tMs).isEqualTo(10)
        assertThat(ChartEnvelope.nearest(pts, 16)!!.tMs).isEqualTo(20)
        assertThat(ChartEnvelope.nearest(pts, -5)!!.tMs).isEqualTo(0)
        assertThat(ChartEnvelope.nearest(pts, 500)!!.tMs).isEqualTo(20)
        assertThat(ChartEnvelope.nearest(emptyList(), 1)).isNull()
        assertThat(ChartEnvelope.peak(pts)!!.max).isEqualTo(5.0)
    }
}

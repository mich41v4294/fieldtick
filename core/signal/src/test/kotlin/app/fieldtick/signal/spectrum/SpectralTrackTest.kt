package app.fieldtick.signal.spectrum

import app.fieldtick.signal.calibration.ChainSynth
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.random.Random

class SpectralTrackTest {
    private val cal = EnergyCalibration.TYPICAL
    private val rnd = Random(7)

    private fun counts(lines: List<ChainSynth.Line>, total: Double, c: EnergyCalibration = cal): LongArray {
        val exp = ChainSynth.expected(lines, c, total)
        return LongArray(exp.size) { app.fieldtick.signal.calibration.CalSynth.poisson(exp[it], rnd) }
    }

    private fun slice(i: Int, lines: List<ChainSynth.Line>, total: Double, live: Double = 20.0, c: EnergyCalibration = cal) =
        SpectrumSlice(i * 20_000L, i * 20_000L + 20_000, live, c, counts(lines, total, c))

    @Test fun sumAddsLiveTimeAndCountsOfTheSlicesWhoseMidpointIsInRange() {
        val slices = (0 until 6).map { slice(it, ChainSynth.K40, 300.0) }
        val all = SpectralTrack.sum(slices, 0, 200_000)!!
        assertThat(all.liveTimeS).isWithin(1e-9).of(120.0)
        assertThat(all.totalCounts).isEqualTo(slices.sumOf { it.totalCounts }.toDouble())
        // Range through the middle of slices 2..3 only (midpoints 50 s and 70 s).
        val mid = SpectralTrack.sum(slices, 41_000, 79_000)!!
        assertThat(mid.liveTimeS).isWithin(1e-9).of(40.0)
        assertThat(mid.totalCounts).isEqualTo((slices[2].totalCounts + slices[3].totalCounts).toDouble())
        assertThat(SpectralTrack.sum(slices, 500_000, 600_000)).isNull()
    }

    @Test fun sumRebinsAnotherCalibrationAndKeepsTheTotal() {
        val a = slice(0, ChainSynth.K40, 4000.0)
        val shifted = EnergyCalibration(cal.a0, cal.a1 * 1.03, cal.a2) // gain drift of 3 %
        val b = slice(1, ChainSynth.K40, 4000.0, c = shifted)
        val sum = SpectralTrack.sum(listOf(a, b), 0, 100_000)!!
        // Nothing is lost except counts rebinned beyond the last channel.
        assertThat(sum.totalCounts).isWithin(0.01 * (a.totalCounts + b.totalCounts)).of((a.totalCounts + b.totalCounts).toDouble())
        // The K-40 line of both slices lands on the same channel of the first calibration.
        val peak = (0 until sum.channels).maxByOrNull { i -> if (cal.energyKeV(i) in 1300.0..1600.0) sum.counts[i] else 0.0 }!!
        assertThat(cal.energyKeV(peak)).isWithin(30.0).of(1461.0)
        val peakOnB = shifted.channel(1460.8)!!
        val peakOnA = cal.channel(1460.8)!!
        assertThat(peakOnB).isLessThan(peakOnA)
    }

    @Test fun sharesFollowTheDominantSeries() {
        fun shares(lines: List<ChainSynth.Line>, total: Double) =
            SpectralTrack.shares(SpectralTrack.sum((0 until 6).map { slice(it, lines, total) }, 0, 200_000)!!)
        val th = shares(ChainSynth.TH232, 6000.0)!!
        assertThat(th.th).isGreaterThan(th.u)
        assertThat(th.th).isGreaterThan(th.k)
        val u = shares(ChainSynth.U238, 6000.0)!!
        assertThat(u.u).isGreaterThan(u.th)
        assertThat(u.u).isGreaterThan(u.k)
        val k = shares(ChainSynth.K40, 6000.0)!!
        assertThat(k.k).isGreaterThan(0.8)
        assertThat(th.k + th.u + th.th).isWithin(1e-9).of(1.0)
    }

    @Test fun fewCountsAndShortLiveTimeGiveNoShares() {
        val few = SpectralTrack.sum((0 until 6).map { slice(it, ChainSynth.TH232, 3.0) }, 0, 200_000)!!
        assertThat(SpectralTrack.shares(few)).isNull()
        val short = SpectralTrack.sum(listOf(slice(0, ChainSynth.TH232, 60000.0)), 0, 100_000)!!
        assertThat(short.liveTimeS).isLessThan(SpectralTrack.MIN_LIVE_S)
        assertThat(SpectralTrack.shares(short)).isNull()
    }

    @Test fun alongShowsWhereThoriumStopsAndUraniumStarts() {
        val slices = (0 until 30).map { slice(it, if (it < 15) ChainSynth.TH232 else ChainSynth.U238, 3000.0) }
        val points = SpectralTrack.along(slices)
        assertThat(points).hasSize(30)
        val early = points[3].shares!!
        val late = points[26].shares!!
        assertThat(early.thOfChains!!).isGreaterThan(0.6)
        assertThat(late.thOfChains!!).isLessThan(0.4)
        assertThat(SpectralTrack.pointAt(points, 5 * 20_000L + 1)).isSameInstanceAs(points[5])
        assertThat(SpectralTrack.pointAt(points, 10_000_000L)).isNull()
    }

    @Test fun spectrogramGridIsLogScaledAndFindsTheRowOfATime() {
        val slices = (0 until 5).map { slice(it, ChainSynth.CS137, 2000.0) }
        val g = Spectrogram.build(slices, bins = 128)!!
        assertThat(g.rows).hasSize(5)
        assertThat(g.maxKeV).isGreaterThan(2000.0)
        val cs = (0 until g.bins).maxByOrNull { g.cps(2, it) }!!
        assertThat(g.binStartKeV(cs)).isWithin(60.0).of(660.0)
        var max = 0f
        for (r in 0 until 5) for (b in 0 until g.bins) max = maxOf(max, g.value(r, b)).also { assertThat(g.value(r, b)).isIn(com.google.common.collect.Range.closed(0f, 1f)) }
        assertThat(max).isWithin(1e-6f).of(1f)
        assertThat(g.rowAt(2 * 20_000L + 5_000)).isEqualTo(2)
        assertThat(g.rowAt(-1_000_000)).isEqualTo(0)
        assertThat(Spectrogram.build(emptyList())).isNull()
    }
}

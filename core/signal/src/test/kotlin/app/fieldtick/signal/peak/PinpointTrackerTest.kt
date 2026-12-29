package app.fieldtick.signal.peak

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PinpointTrackerTest {
    private fun feed(t: PinpointTracker, from: Long, cps: List<Double>, sigma: Double = 1.0): PinpointState {
        var last: PinpointState? = null
        cps.forEachIndexed { i, v -> last = t.onReading(from + i * 500L, v, sigma) }
        return last!!
    }

    @Test fun percentIsOfTheNetPeak() {
        val s = PinpointTracker(105.0, 5.0).onReading(0, 55.0, 2.0)!!
        assertThat(s.fraction).isWithin(1e-9).of(0.5)
        assertThat(s.percent).isEqualTo(50)
    }

    @Test fun belowBackground_isZero() {
        val t = PinpointTracker(105.0, 5.0)
        assertThat(t.onReading(0, 5.0, 1.0)!!.percent).isEqualTo(0)
        assertThat(t.onReading(500, 2.0, 1.0)!!.percent).isEqualTo(0)
    }

    @Test fun peakHold_keepsTheBest_untilReset() {
        val t = PinpointTracker(105.0, 5.0)
        feed(t, 0, listOf(30.0, 80.0, 60.0, 40.0))
        val s = t.onReading(2_000, 35.0, 1.0)!!
        assertThat(s.holdFraction).isWithin(1e-9).of(0.75)
        assertThat(s.holdCps).isEqualTo(80.0)
        assertThat(s.atPeak).isFalse()
        t.reset()
        val after = t.onReading(3_000, 20.0, 1.0)!!
        assertThat(after.holdCps).isEqualTo(20.0)
        assertThat(after.readings).isEqualTo(1)
    }

    @Test fun hotterThanEpisodePeak_showsAboveHundred() {
        val s = PinpointTracker(105.0, 5.0).onReading(0, 155.0, 3.0)!!
        assertThat(s.percent).isEqualTo(150)
        assertThat(s.barFill).isEqualTo(1f)
        assertThat(s.holdPercent).isEqualTo(150)
        assertThat(s.atPeak).isTrue()
    }

    @Test fun trend_risingFallingFlat() {
        val up = PinpointTracker(105.0, 5.0)
        assertThat(feed(up, 0, listOf(10.0, 12.0, 14.0, 18.0, 30.0, 40.0, 50.0, 60.0, 70.0)).trend).isEqualTo(PinpointTrend.HOTTER)
        val down = PinpointTracker(105.0, 5.0)
        assertThat(feed(down, 0, listOf(90.0, 85.0, 80.0, 70.0, 55.0, 45.0, 35.0, 30.0, 25.0)).trend).isEqualTo(PinpointTrend.COLDER)
        val flat = PinpointTracker(105.0, 5.0)
        assertThat(feed(flat, 0, listOf(50.0, 51.0, 49.0, 50.0, 50.5, 49.5, 50.0, 50.0, 50.0), sigma = 3.0).trend).isEqualTo(PinpointTrend.STEADY)
    }

    @Test fun noiseAlone_rarelyFlips() {
        val t = PinpointTracker(105.0, 5.0)
        val rnd = java.util.Random(5)
        var nonSteady = 0
        repeat(200) { i ->
            if (t.onReading(i * 500L, 40.0 + rnd.nextGaussian() * 3.0, 3.0)!!.trend != PinpointTrend.STEADY) nonSteady++
        }
        assertThat(nonSteady).isAtMost(10)
    }

    @Test fun nonFinite_isIgnored() {
        val t = PinpointTracker(105.0, 5.0)
        assertThat(t.onReading(0, Double.NaN, 1.0)).isNull()
        assertThat(t.onReading(0, 10.0, Double.POSITIVE_INFINITY)).isNull()
    }

    @Test fun audioIntensity_monotonicAndBounded() {
        fun i(f: Double) = PinpointTracker.audioIntensity(PinpointState(f, f, 0.0, PinpointTrend.STEADY, false, 1))
        assertThat(i(0.0)).isEqualTo(0.0)
        assertThat(i(1.0)).isEqualTo(1.0)
        assertThat(i(3.0)).isEqualTo(1.0)
        assertThat(i(0.5)).isWithin(1e-9).of(0.5)
        assertThat(i(0.3)).isLessThan(i(0.6))
    }

    @Test fun degeneratePeakAtBackground_isFinite() {
        assertThat(PinpointTracker(5.0, 5.0).onReading(0, 7.0, 1.0)!!.fraction.isFinite()).isTrue()
    }
}

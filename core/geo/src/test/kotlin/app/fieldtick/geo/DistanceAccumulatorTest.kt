package app.fieldtick.geo

import com.google.common.truth.Truth.assertThat
import java.util.Random
import kotlin.math.cos
import kotlin.math.sqrt
import org.junit.Test

class DistanceAccumulatorTest {
    private val lat0 = 48.5
    private val lon0 = 17.5
    private val mLat = 111_195.0
    private val mLon = mLat * cos(Math.toRadians(lat0))

    private fun DistanceAccumulator.feed(t: Int, eastM: Double, northM: Double, acc: Double?, speed: Double? = null) =
        add(t * 1000L, lat0 + northM / mLat, lon0 + eastM / mLon, acc, speed)

    @Test fun stationaryJitterCloudForAnHourIsNearZero() {
        val rnd = Random(1)
        val a = DistanceAccumulator()
        for (t in 0 until 3600) a.feed(t, rnd.nextGaussian() * 8, rnd.nextGaussian() * 8, 10.0)
        assertThat(a.distanceM).isLessThan(300.0)
    }

    @Test fun stationaryJitterWithoutAccuracyIsSmall() {
        val rnd = Random(2)
        val a = DistanceAccumulator()
        for (t in 0 until 3600) a.feed(t, rnd.nextGaussian() * 2, rnd.nextGaussian() * 2, null)
        assertThat(a.distanceM).isLessThan(100.0)
    }

    @Test fun stationaryWithDopplerSpeedZeroAddsNothingEvenWithBigWander() {
        val rnd = Random(3)
        val a = DistanceAccumulator()
        for (t in 0 until 3600) a.feed(t, rnd.nextGaussian() * 15, rnd.nextGaussian() * 15, 12.0, 0.1)
        assertThat(a.distanceM).isEqualTo(0.0)
    }

    @Test fun slowlyWanderingIndoorsStaysSmall() {
        val rnd = Random(4)
        val a = DistanceAccumulator()
        var e = 0.0
        var n = 0.0
        for (t in 0 until 3600) {
            e = 0.98 * e + rnd.nextGaussian() * 1.5
            n = 0.98 * n + rnd.nextGaussian() * 1.5
            a.feed(t, e, n, 12.0)
        }
        assertThat(a.distanceM).isLessThan(400.0)
    }

    @Test fun straightWalkWithNoiseIsCountedWithinAFewPercent() {
        val rnd = Random(5)
        val a = DistanceAccumulator()
        val total = 1000
        for (t in 0 until (total / 1.2).toInt()) {
            a.feed(t, rnd.nextGaussian() * 3, t * 1.2 + rnd.nextGaussian() * 3, 5.0, 1.2)
        }
        // Chords between noisy anchors are slightly longer than the straight line: a few percent over with 3 m noise.
        assertThat(a.distanceM).isWithin(70.0).of(1000.0)
    }

    @Test fun straightWalkWithoutSpeedOrAccuracyIsCounted() {
        val rnd = Random(6)
        val a = DistanceAccumulator()
        for (t in 0 until 833) a.feed(t, rnd.nextGaussian() * 2, t * 1.2 + rnd.nextGaussian() * 2, null)
        assertThat(a.distanceM).isWithin(30.0).of(1000.0)
    }

    @Test fun slowWalkAtHalfAMetrePerSecondStillAccumulates() {
        val rnd = Random(7)
        val a = DistanceAccumulator()
        for (t in 0 until 2000) a.feed(t, rnd.nextGaussian() * 2, t * 0.5 + rnd.nextGaussian() * 2, 5.0)
        assertThat(a.distanceM).isWithin(50.0).of(1000.0)
    }

    @Test fun squareWalkCountsMostOfThePerimeter() {
        val a = DistanceAccumulator()
        var t = 0
        val side = 200
        for (s in 0 until 4) for (i in 0 until side) {
            val e = when (s) { 0 -> i; 1 -> side; 2 -> side - i; else -> 0 }.toDouble()
            val n = when (s) { 0 -> 0; 1 -> i; 2 -> side; else -> side - i }.toDouble()
            a.feed(t++, e, n, 4.0, 1.0)
        }
        a.feed(t, 0.0, 0.0, 4.0, 1.0)
        assertThat(a.distanceM).isWithin(60.0).of(800.0)
    }

    @Test fun driveAtThirtyMetresPerSecondIsCounted() {
        val rnd = Random(8)
        val a = DistanceAccumulator(DistanceFilterConfig.DRIVE)
        for (t in 0 until 600) a.feed(t, rnd.nextGaussian() * 3, t * 30.0 + rnd.nextGaussian() * 3, 5.0, 30.0)
        assertThat(a.distanceM).isWithin(200.0).of(17_970.0)
    }

    @Test fun aFastDopplerSpeedCountsEveryStepWithoutLag() {
        val a = DistanceAccumulator(DistanceFilterConfig.DRIVE)
        for (t in 0 until 10) a.feed(t, 0.0, t * 12.0, 8.0, 12.0)
        assertThat(a.distanceM).isWithin(0.5).of(108.0)
    }

    @Test fun poorAccuracyFixesAreIgnored() {
        val a = DistanceAccumulator()
        a.feed(0, 0.0, 0.0, 5.0)
        a.feed(1, 0.0, 500.0, 200.0)
        assertThat(a.distanceM).isEqualTo(0.0)
    }

    @Test fun impossibleJumpIsRejectedButARealRelocationReseeds() {
        val a = DistanceAccumulator()
        a.feed(0, 0.0, 0.0, 5.0)
        a.feed(1, 0.0, 50_000.0, 5.0)
        assertThat(a.distanceM).isEqualTo(0.0)
        a.feed(2, 0.0, 50_001.0, 5.0)
        a.feed(3, 0.0, 50_002.0, 5.0)
        a.feed(4, 0.0, 50_010.0, 5.0)
        assertThat(a.distanceM).isEqualTo(0.0)
        a.feed(15, 0.0, 50_100.0, 5.0)
        a.feed(25, 0.0, 50_200.0, 5.0)
        assertThat(a.distanceM).isGreaterThan(100.0)
    }

    @Test fun aLoneSpikeIsDroppedByTheConfirmationFix() {
        val a = DistanceAccumulator()
        a.feed(0, 0.0, 0.0, 5.0)
        a.feed(1, 0.0, 30.0, 5.0)
        a.feed(2, 0.0, 0.0, 5.0)
        a.feed(3, 0.0, 0.5, 5.0)
        assertThat(a.distanceM).isEqualTo(0.0)
    }

    @Test fun restartKeepsTheDistanceAndDropsTheAnchor() {
        val a = DistanceAccumulator()
        a.feed(0, 0.0, 0.0, 5.0, 3.0)
        a.feed(1, 0.0, 100.0, 5.0, 3.0)
        val before = a.distanceM
        a.restart()
        a.feed(2, 0.0, 5000.0, 5.0)
        assertThat(a.distanceM).isEqualTo(before)
    }

    @Test fun distanceOfHelperAndBadInputs() {
        data class P(val t: Long, val la: Double?, val lo: Double?)
        val pts = listOf(P(0, lat0, lon0), P(10_000, null, null), P(20_000, Double.NaN, lon0), P(30_000, lat0 + 100 / mLat, lon0), P(60_000, lat0 + 200 / mLat, lon0))
        val d = DistanceAccumulator.distanceOf(pts, timeMs = { it.t }, lat = { it.la }, lon = { it.lo }, accuracyM = { null })
        assertThat(d).isWithin(sqrt(1.0)).of(200.0)
    }
}

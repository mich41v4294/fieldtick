package app.fieldtick.model.profile

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.util.Random
import kotlin.math.pow
import kotlin.math.sin

class ElevationProfilesTest {
    /** Hill: climbs 0 → [peak] over the first 60 % of the samples, then descends to [end]. Known totals. */
    private fun hill(n: Int, peak: Double, end: Double, base: Double = 300.0): DoubleArray = DoubleArray(n) { i ->
        val up = (n * 0.6).toInt()
        base + if (i <= up) peak * i / up else peak - (peak - end) * (i - up) / (n - 1 - up)
    }

    private fun noisy(truth: DoubleArray, sigma: Double, seed: Long): DoubleArray {
        val r = Random(seed)
        return DoubleArray(truth.size) { truth[it] + r.nextGaussian() * sigma }
    }

    private fun inputs(
        alts: DoubleArray?,
        pressures: DoubleArray? = null,
        n: Int = alts?.size ?: pressures!!.size,
        stepM: Double = 1.5,
        dose: (Int) -> Double = { 0.1 },
    ) = List(n) { i ->
        ProfileInput(
            wallMs = 1_000_000L + i * 1_000L, distanceM = i * stepM, lat = 50.0 + i * 1e-5, lon = 12.0,
            altitudeM = alts?.get(i), pressureHpa = pressures?.get(i), doseRateMicroSvH = dose(i),
        )
    }

    @Test fun `noisy gnss climb has known ascent and descent within tolerance while naive summing is wildly off`() {
        val truth = hill(1000, peak = 300.0, end = 100.0)
        val noisy = noisy(truth, sigma = 3.0, seed = 7)
        // Naive: sum of every positive step of the raw series.
        var naive = 0.0
        for (i in 1 until noisy.size) naive += maxOf(0.0, noisy[i] - noisy[i - 1])
        assertThat(naive).isGreaterThan(1500.0)

        val p = ElevationProfiles.build(inputs(noisy))!!
        assertThat(p.source).isEqualTo(ElevationSource.GNSS)
        assertThat(p.ascentM).isWithin(30.0).of(300.0)
        assertThat(p.descentM).isWithin(30.0).of(200.0)
        assertThat(p.minElevationM).isWithin(6.0).of(300.0)
        assertThat(p.maxElevationM).isWithin(6.0).of(600.0)
        assertThat(p.totalDistanceM).isWithin(0.01).of(999 * 1.5)
    }

    @Test fun `spikes are removed by the median`() {
        val flat = DoubleArray(200) { 400.0 }
        flat[50] = 480.0
        flat[120] = 330.0
        val p = ElevationProfiles.build(inputs(flat))!!
        assertThat(p.ascentM).isEqualTo(0.0)
        assertThat(p.descentM).isEqualTo(0.0)
        assertThat(p.maxElevationM).isWithin(0.01).of(400.0)
    }

    @Test fun `standing still with wandering altitude counts nothing`() {
        val r = Random(3)
        val still = DoubleArray(600) { 250.0 + sin(it / 40.0) * 2.0 + r.nextGaussian() * 1.5 }
        val p = ElevationProfiles.build(inputs(still))!!
        assertThat(p.ascentM).isLessThan(8.0)
        assertThat(p.descentM).isLessThan(8.0)
    }

    @Test fun `hysteresis counts exactly the movements beyond the threshold`() {
        val (up, down) = ElevationProfiles.ascentDescent(doubleArrayOf(0.0, 3.0, 0.0, 10.0, 10.0, 2.0), 4.0)
        // 0 → 3 and back ignored; 0 → 10 counts 10; 10 → 2 counts 8.
        assertThat(up).isEqualTo(10.0)
        assertThat(down).isEqualTo(8.0)
    }

    @Test fun `barometer is preferred, anchored to gnss and keeps fine climbs gnss would swallow`() {
        // 30 m climb: below what GNSS hysteresis (4 m) plus noise resolves reliably; pressure sees it clearly.
        val truth = DoubleArray(300) { 200.0 + 30.0 * it / 299 }
        val gnss = noisy(truth, sigma = 5.0, seed = 11)
        val pressures = DoubleArray(300) { seaLevelPressure(truth[it] - 40.0 /* baro reads against a different datum */) }
        val p = ElevationProfiles.build(inputs(gnss, pressures))!!
        assertThat(p.source).isEqualTo(ElevationSource.BAROMETER)
        assertThat(p.ascentM).isWithin(2.0).of(30.0)
        assertThat(p.descentM).isLessThan(1.0)
        // Anchored to GNSS: absolute level is the GNSS mean (~215), not the barometer's datum.
        assertThat((p.minElevationM + p.maxElevationM) / 2).isWithin(4.0).of(215.0)
        assertThat(p.absolute).isTrue()
    }

    @Test fun `barometer without any gnss altitude is relative to the first sample`() {
        val truth = DoubleArray(100) { 500.0 + it * 0.2 }
        val p = ElevationProfiles.build(inputs(null, DoubleArray(100) { seaLevelPressure(truth[it]) }, n = 100))!!
        assertThat(p.source).isEqualTo(ElevationSource.BAROMETER)
        assertThat(p.absolute).isFalse()
        assertThat(p.minElevationM).isWithin(0.6).of(0.0)
    }

    @Test fun `sparse pressure falls back to gnss`() {
        val truth = hill(200, 100.0, 50.0)
        val pressures = DoubleArray(200) { if (it < 20) seaLevelPressure(truth[it]) else Double.NaN }
            .map { if (it.isNaN()) null else it }
        val ins = inputs(truth).mapIndexed { i, s -> s.copy(pressureHpa = pressures[i]) }
        assertThat(ElevationProfiles.build(ins)!!.source).isEqualTo(ElevationSource.GNSS)
    }

    @Test fun `no altitude, constant zero altitude or too few samples give no profile`() {
        assertThat(ElevationProfiles.build(inputs(null, n = 100))).isNull()
        assertThat(ElevationProfiles.build(inputs(DoubleArray(100) { 0.0 }))).isNull()
        assertThat(ElevationProfiles.build(inputs(DoubleArray(5) { 300.0 + it }))).isNull()
        assertThat(ElevationProfiles.build(emptyList())).isNull()
    }

    @Test fun `a constant barometer reading without GPS altitude gives no profile instead of zeros`() {
        // A stuck or simulated pressure sensor: relative altitude is exactly 0 everywhere.
        assertThat(ElevationProfiles.build(inputs(null, pressures = DoubleArray(100) { 1013.25 }))).isNull()
        // A real constant GPS altitude (flat ground) is information, not a missing sensor.
        assertThat(ElevationProfiles.build(inputs(DoubleArray(100) { 312.0 }))).isNotNull()
    }

    @Test fun `missing altitudes are interpolated when enough samples carry one`() {
        val truth = hill(200, 60.0, 0.0)
        val ins = inputs(truth).mapIndexed { i, s -> if (i % 4 == 1) s.copy(altitudeM = null) else s }
        val p = ElevationProfiles.build(ins)!!
        assertThat(p.ascentM).isWithin(6.0).of(60.0)
        // Mostly missing → not trusted.
        val sparse = inputs(truth).mapIndexed { i, s -> if (i % 5 != 0) s.copy(altitudeM = null) else s }
        assertThat(ElevationProfiles.build(sparse)).isNull()
    }

    @Test fun `points are downsampled averaging the dose per bucket and keeping the peak and the global maximum`() {
        val truth = hill(5000, 100.0, 0.0)
        val ins = inputs(truth, dose = { if (it == 3333) 42.0 else 0.1 })
        val p = ElevationProfiles.build(ins, maxPoints = 400)!!
        assertThat(p.points.size).isAtMost(400)
        assertThat(p.maxDosePoint.doseMaxMicroSvH).isEqualTo(42.0)
        // Its line value is the bucket mean (13 samples per bucket), like the dose-rate chart's average line.
        assertThat(p.maxDosePoint.doseRateMicroSvH).isWithin(1e-9).of((12 * 0.1 + 42.0) / 13)
        assertThat(p.maxDosePoint.wallMs).isEqualTo(1_000_000L + 3333 * 1_000L)
        assertThat(p.points.map { it.wallMs }).isInStrictOrder()
        assertThat(p.points.map { it.distanceM }).isInOrder()
        assertThat(p.totalDistanceM).isWithin(0.01).of(4999 * 1.5)
    }

    @Test fun `long recording gaps are marked`() {
        val truth = hill(100, 30.0, 0.0)
        val ins = inputs(truth).mapIndexed { i, s -> if (i >= 50) s.copy(wallMs = s.wallMs + 600_000L) else s }
        val p = ElevationProfiles.build(ins)!!
        assertThat(p.points.count { it.gapBefore }).isEqualTo(1)
        assertThat(p.points.first { it.gapBefore }.wallMs).isEqualTo(1_000_000L + 50 * 1_000L + 600_000L)
    }

    @Test fun `index lookups are nearest and clamped`() {
        val p = ElevationProfiles.build(inputs(hill(100, 30.0, 0.0)))!!
        assertThat(p.indexAtTime(0)).isEqualTo(0)
        assertThat(p.indexAtTime(Long.MAX_VALUE / 2)).isEqualTo(p.points.lastIndex)
        assertThat(p.indexAtTime(1_000_000L + 40_000L)).isEqualTo(40)
        assertThat(p.indexAtDistance(60.0)).isEqualTo(40)
        assertThat(p.indexAtDistance(-5.0)).isEqualTo(0)
    }

    @Test fun `pressure altitude matches the standard atmosphere`() {
        assertThat(ElevationProfiles.pressureToAltitudeM(1013.25)).isWithin(0.01).of(0.0)
        assertThat(ElevationProfiles.pressureToAltitudeM(899.0)).isWithin(15.0).of(1000.0)
        assertThat(ElevationProfiles.pressureToAltitudeM(795.0)).isWithin(25.0).of(2000.0)
    }

    @Test fun `median and moving average handle edges and tiny inputs`() {
        assertThat(ElevationProfiles.median(doubleArrayOf(), 5)).isEmpty()
        assertThat(ElevationProfiles.median(doubleArrayOf(1.0, 100.0, 2.0), 3).toList()).containsExactly(50.5, 2.0, 51.0).inOrder()
        assertThat(ElevationProfiles.movingAverage(doubleArrayOf(0.0, 3.0, 6.0), 3).toList()).containsExactly(1.5, 3.0, 4.5).inOrder()
    }

    @Test fun `nice ticks cover the range`() {
        val t = ElevationProfiles.niceTicks(312.0, 478.0, 4)
        assertThat(t.first()).isAtLeast(312.0)
        assertThat(t.last()).isAtMost(478.0 + 1e-6)
        assertThat(t.size).isAtLeast(3)
        assertThat(ElevationProfiles.niceTicks(5.0, 5.0)).containsExactly(5.0)
    }

    /** Inverse of the standard-atmosphere altitude formula. */
    private fun seaLevelPressure(altM: Double): Double = 1013.25 * (1.0 - altM / 44_330.0).pow(1.0 / 0.1903)
}

package app.fieldtick.sessions.chart

import app.fieldtick.model.profile.ElevationProfiles
import app.fieldtick.model.profile.ProfileInput
import app.fieldtick.model.profile.TrackProfile
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ProfileChartModelTest {
    /** 1 km out and back, 500 samples at 1 s, a hill of 80 m, one hot spot of 3.0 at the summit. */
    private fun profile(n: Int = 500): TrackProfile {
        val inputs = List(n) { i ->
            val frac = i / (n - 1.0)
            val tri = 1.0 - kotlin.math.abs(2 * frac - 1.0)
            ProfileInput(
                wallMs = 10_000_000L + i * 1_000L, distanceM = frac * 1_000.0, lat = 50.0 + frac * 0.01, lon = 12.0,
                altitudeM = 400.0 + 80.0 * tri, pressureHpa = null, doseRateMicroSvH = if (i == n / 2) 3.0 else 0.1,
            )
        }
        return ElevationProfiles.build(inputs)!!
    }

    @Test fun `x values follow the axis and the full extent is never empty`() {
        val p = profile()
        val d = ProfileChartModel(p, ProfileAxis.DISTANCE)
        assertThat(d.full.from).isEqualTo(0.0)
        assertThat(d.full.to).isWithin(5.0).of(1_000.0)
        val t = ProfileChartModel(p, ProfileAxis.TIME)
        assertThat(t.full.to).isWithin(5_000.0).of(499_000.0)
        // A single stationary spot still has a drawable extent.
        val still = ElevationProfiles.build(List(20) { ProfileInput(1_000L * it, 0.0, 50.0, 12.0, 300.0 + it % 2, null, 0.1) })!!
        assertThat(ProfileChartModel(still, ProfileAxis.DISTANCE).full.span).isAtLeast(1.0)
    }

    @Test fun `nearest index maps touch positions to points`() {
        val m = ProfileChartModel(profile(), ProfileAxis.DISTANCE)
        assertThat(m.nearestIndex(-100.0)).isEqualTo(0)
        assertThat(m.nearestIndex(5_000.0)).isEqualTo(m.xs.lastIndex)
        val i = m.nearestIndex(500.0)
        assertThat(m.x(i)).isWithin(m.full.span / m.xs.size).of(500.0)
    }

    @Test fun `zoom stays within the data and the minimum span and keeps the anchor in place`() {
        val m = ProfileChartModel(profile(), ProfileAxis.DISTANCE)
        val z = m.zoom(m.full, 4.0, 500.0)
        assertThat(z.span).isWithin(1e-6).of(m.full.span / 4)
        assertThat((500.0 - z.from) / z.span).isWithin(1e-6).of((500.0 - m.full.from) / m.full.span)
        // Cannot zoom out past the data, nor in past 5 %.
        assertThat(m.zoom(z, 0.01, 500.0)).isEqualTo(m.full)
        assertThat(m.zoom(m.full, 1_000.0, 100.0).span).isWithin(1e-6).of(m.full.span * ProfileChartModel.MIN_SPAN_FRACTION)
        // Zooming at the very edge stays inside.
        val edge = m.zoom(m.full, 4.0, 0.0)
        assertThat(edge.from).isAtLeast(0.0)
        assertThat(m.pan(edge, -50_000.0).from).isEqualTo(0.0)
        assertThat(m.pan(edge, 1e9).to).isEqualTo(m.full.to)
        assertThat(m.isZoomed(edge)).isTrue()
        assertThat(m.isZoomed(m.full)).isFalse()
    }

    @Test fun `ranges follow the visible window`() {
        val m = ProfileChartModel(profile(), ProfileAxis.DISTANCE)
        val (lo, hi) = m.elevationRange(m.full)
        assertThat(lo).isLessThan(402.0)
        assertThat(hi).isGreaterThan(478.0)
        val (_, doseHi) = m.doseRange(m.full)
        assertThat(doseHi).isAtLeast(3.0)
        // A window away from the hot spot has a lower dose range.
        val (_, calmHi) = m.doseRange(ProfileViewport(0.0, 100.0))
        assertThat(calmHi).isLessThan(0.5)
        // The window ends have lines running off the plot: one neighbour is included.
        val vis = m.visible(ProfileViewport(300.0, 400.0))
        assertThat(m.x(vis.first)).isAtMost(300.0)
        assertThat(m.x(vis.last)).isAtLeast(400.0)
    }

    @Test fun `find markers sit on the nearest point and finds off the track are skipped`() {
        val p = profile()
        val atMiddle = p.startMs + 250_000L
        val m = ProfileChartModel(p, ProfileAxis.TIME, listOf(atMiddle, p.endMs + 3_600_000L, p.startMs - 3_600_000L))
        val markers = m.findMarkers()
        assertThat(markers).hasSize(1)
        assertThat(markers[0].first).isWithin(2_000.0).of(250_000.0)
    }

    @Test fun `segment stepping walks forward and back and clamps at the ends`() {
        val m = ProfileChartModel(profile(), ProfileAxis.DISTANCE)
        val stops = m.segmentStops(m.full)
        assertThat(stops.size).isAtLeast(10)
        assertThat(stops).isInStrictOrder()
        var cur: Int? = null
        val seen = ArrayList<Int>()
        repeat(stops.size + 3) { cur = m.stepSegment(cur, m.full, forward = true); seen += cur!! }
        assertThat(seen.first()).isEqualTo(stops.first())
        assertThat(seen.last()).isEqualTo(stops.last())
        assertThat(m.stepSegment(stops.first(), m.full, forward = false)).isEqualTo(stops.first())
        assertThat(m.stepSegment(null, m.full, forward = false)).isEqualTo(stops.last())
        // Zoomed, the stops lie inside the window.
        val z = m.zoom(m.full, 4.0, 500.0)
        assertThat(m.segmentStops(z).all { m.x(it) in (z.from - m.full.span / 100)..(z.to + m.full.span / 100) }).isTrue()
    }

    @Test fun `ticks are inside the window`() {
        val m = ProfileChartModel(profile(), ProfileAxis.TIME)
        val ticks = m.xTicks(m.full, 4)
        assertThat(ticks).isNotEmpty()
        assertThat(ticks.all { it >= m.full.from && it <= m.full.to + 1e-6 }).isTrue()
        assertThat(ticks.size).isAtMost(8)
    }

    /** 1 600 samples (3 per bucket) with counting noise, one gap, one hot spot; dose varies with the sample index. */
    private fun noisyInputs(): List<ProfileInput> {
        val rnd = java.util.Random(3)
        return List(1_600) { i ->
            val frac = i / 1_599.0
            ProfileInput(
                wallMs = 10_000_000L + i * 1_000L + if (i >= 801) 600_000L else 0L, distanceM = frac * 2_000.0, lat = 50.0 + frac * 0.01, lon = 12.0,
                altitudeM = 400.0 + 50.0 * frac, pressureHpa = null,
                doseRateMicroSvH = if (i == 1_000) 5.0 else 0.2 * (1.0 + 0.4 * rnd.nextGaussian()).coerceAtLeast(0.0),
            )
        }
    }

    @Test fun `the dose line is the per-bucket mean, the same as the dose chart's average, whichever axis draws it`() {
        val ins = noisyInputs()
        val p = ElevationProfiles.build(ins)!!
        val perBucket = 3
        assertThat(p.points).hasSize(534)
        for ((b, pt) in p.points.withIndex()) {
            val bucket = ins.subList(b * perBucket, minOf(ins.size, (b + 1) * perBucket)).map { it.doseRateMicroSvH }
            assertThat(pt.doseRateMicroSvH).isWithin(1e-12).of(bucket.average())
            assertThat(pt.doseMaxMicroSvH).isEqualTo(bucket.max())
        }
        // Smoother than the raw peaks: the line's total variation is well below that of the per-bucket maxima.
        fun variation(v: List<Double>) = v.zipWithNext().sumOf { (a, b) -> kotlin.math.abs(b - a) }
        assertThat(variation(p.points.map { it.doseRateMicroSvH })).isLessThan(variation(p.points.map { it.doseMaxMicroSvH }) * 0.8)
        // Both axes read the same smoothed values, in the same order.
        val d = ProfileChartModel(p, ProfileAxis.DISTANCE)
        val t = ProfileChartModel(p, ProfileAxis.TIME)
        assertThat(d.profile.points.map { it.doseRateMicroSvH }).isEqualTo(t.profile.points.map { it.doseRateMicroSvH })
        assertThat(d.xs.toList()).isInOrder()
        assertThat(t.xs.toList()).isInOrder()
    }

    @Test fun `gaps stay and the peak keeps its real value for the marker and the dose axis`() {
        val p = ElevationProfiles.build(noisyInputs())!!
        assertThat(p.points.count { it.gapBefore }).isEqualTo(1)
        assertThat(p.maxDosePoint.doseMaxMicroSvH).isEqualTo(5.0)
        assertThat(p.maxDosePoint.doseRateMicroSvH).isLessThan(5.0)
        for (axis in ProfileAxis.values()) {
            val m = ProfileChartModel(p, axis)
            // The axis reaches the real peak, not the averaged line.
            assertThat(m.doseRange(m.full).second).isAtLeast(5.0)
        }
    }

    @Test fun `dose columns come from the dose chart's own width merge, identical on both axes, one run per gap`() {
        val p = ElevationProfiles.build(noisyInputs())!!
        val d = ProfileChartModel(p, ProfileAxis.DISTANCE)
        val t = ProfileChartModel(p, ProfileAxis.TIME)
        val runsD = d.doseRuns(200, d.full)
        assertThat(runsD).isEqualTo(t.doseRuns(200, t.full))
        assertThat(runsD).hasSize(2)
        // Exactly what ChartEnvelope.downsample gives the dose-rate chart for the same points and width.
        val env = p.points.filter { it.wallMs < 10_000_000L + 801_000L }
            .map { EnvelopePoint(it.wallMs, it.doseRateMicroSvH, it.doseRateMicroSvH, it.doseMaxMicroSvH, 1) }
        val expected = ChartEnvelope.downsample(env, 100, p.startMs, p.endMs)
        assertThat(expected.size).isLessThan(env.size) // merging really happened
        assertThat(runsD[0].map { it.mean }).isEqualTo(expected.map { it.avg })
        assertThat(runsD[0].map { it.max }).isEqualTo(expected.map { it.max })
        assertThat(runsD.sumOf { it.size }).isAtMost(2 * 100)
        // Zoomed in, the density per pixel holds: more columns for the same width.
        val half = ProfileViewport(d.full.from, d.full.from + d.full.span / 2)
        assertThat(d.doseRuns(200, half).sumOf { it.size }).isAtLeast(runsD.sumOf { it.size })
        // The real peak survives the merge.
        assertThat(runsD.flatten().maxOf { it.max }).isEqualTo(5.0)
    }
}

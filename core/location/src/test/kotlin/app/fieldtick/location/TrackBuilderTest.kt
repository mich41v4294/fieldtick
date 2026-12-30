package app.fieldtick.location

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.random.Random

class TrackBuilderTest {
    @Test fun `first good fix anchors without distance`() {
        val b = TrackBuilder()
        assertThat(b.add(fixAt(0.0))).isEqualTo(TrackStep.Anchored)
        assertThat(b.distanceM).isEqualTo(0.0)
        assertThat(b.goodFixes).isEqualTo(1)
    }

    @Test fun `straight walk accumulates its length`() {
        val b = TrackBuilder()
        // 1.2 m/s for 300 s along north → 360 m (the last partial gate, ~15 m, is not yet counted)
        for (t in 0..300) b.add(fixAt(t.toDouble(), northM = 1.2 * t, acc = 4f))
        assertThat(b.distanceM).isWithin(20.0).of(360.0)
    }

    @Test fun `standing still with GNSS jitter accumulates almost nothing`() {
        val rnd = Random(42)
        val b = TrackBuilder()
        for (t in 0..600) {
            b.add(fixAt(t.toDouble(), northM = rnd.nextDouble(-2.0, 2.0), eastM = rnd.nextDouble(-2.0, 2.0), acc = 5f))
        }
        assertThat(b.distanceM).isLessThan(5.0)
    }

    @Test fun `standing still with large indoor jitter for an hour stays near zero`() {
        val rnd = java.util.Random(7)
        val b = TrackBuilder()
        for (t in 0..3600) {
            b.add(fixAt(t.toDouble(), northM = rnd.nextGaussian() * 8, eastM = rnd.nextGaussian() * 8, acc = 10f))
        }
        assertThat(b.distanceM).isLessThan(300.0)
    }

    @Test fun `duplicates are ignored`() {
        val b = TrackBuilder()
        val f = fixAt(0.0)
        b.add(f)
        assertThat(b.add(f)).isEqualTo(TrackStep.Duplicate)
        assertThat(b.add(fixAt(-1.0))).isEqualTo(TrackStep.Duplicate)
        assertThat(b.goodFixes).isEqualTo(1)
    }

    @Test fun `poor accuracy is rejected`() {
        val b = TrackBuilder(TrackConfig(maxAccuracyM = 25f))
        assertThat(b.add(fixAt(0.0, acc = 60f))).isEqualTo(TrackStep.PoorAccuracy)
        assertThat(b.add(fixAt(1.0, acc = Float.POSITIVE_INFINITY))).isEqualTo(TrackStep.PoorAccuracy)
        assertThat(b.rejectedFixes).isEqualTo(2)
        assertThat(b.lastGoodFix).isNull()
    }

    @Test fun `unknown accuracy is kept and falls back to the minimum step`() {
        val b = TrackBuilder()
        assertThat(b.add(fixAt(0.0, acc = Float.NaN))).isEqualTo(TrackStep.Anchored)
        assertThat(b.add(fixAt(1.0, northM = 3.0, acc = Float.NaN))).isEqualTo(TrackStep.Jitter)
        b.add(fixAt(11.0, northM = 60.0, acc = Float.NaN))
        assertThat(b.distanceM).isWithin(0.5).of(60.0)
        assertThat(b.rejectedFixes).isEqualTo(0)
    }

    @Test fun `single spike is rejected and the walk continues`() {
        val b = TrackBuilder()
        b.add(fixAt(0.0, northM = 0.0))
        b.add(fixAt(10.0, northM = 30.0))
        assertThat(b.add(fixAt(11.0, northM = 2_000.0))).isEqualTo(TrackStep.Outlier)
        b.add(fixAt(20.0, northM = 60.0))
        assertThat(b.distanceM).isWithin(0.5).of(60.0)
    }

    @Test fun `bad anchor is re-seeded after consecutive outliers`() {
        val b = TrackBuilder(TrackConfig(outlierResetCount = 3))
        b.add(fixAt(0.0, northM = 5_000.0)) // wrong first fix (e.g. stale cell position)
        assertThat(b.add(fixAt(1.0))).isEqualTo(TrackStep.Outlier)
        assertThat(b.add(fixAt(2.0))).isEqualTo(TrackStep.Outlier)
        assertThat(b.add(fixAt(3.0))).isEqualTo(TrackStep.Anchored)
        b.add(fixAt(13.0, northM = 100.0))
        assertThat(b.distanceM).isWithin(0.5).of(100.0) // no 5 km jump counted
    }

    @Test fun `driving speed is not an outlier`() {
        val b = TrackBuilder()
        for (t in 0..10) b.add(fixAt(t.toDouble(), eastM = 25.0 * t)) // 90 km/h
        assertThat(b.rejectedFixes).isEqualTo(0)
        assertThat(b.distanceM).isWithin(1.0).of(250.0)
    }

    @Test fun `doppler speed wins over derived speed`() {
        val b = TrackBuilder()
        b.add(fixAt(0.0, speed = 1.5f))
        b.add(fixAt(5.0, northM = 5.0, speed = 1.1f))
        assertThat(b.speedMps).isWithin(1e-6).of(1.1)
    }

    @Test fun `derived speed from displacement window`() {
        val b = TrackBuilder()
        for (t in 0..20) b.add(fixAt(t.toDouble(), northM = 2.0 * t))
        assertThat(b.speedMps!!).isWithin(0.1).of(2.0)
    }

    @Test fun `speed unknown with a single fix`() {
        val b = TrackBuilder()
        b.add(fixAt(0.0))
        assertThat(b.speedMps).isNull()
    }

    @Test fun `snapshot and reset`() {
        val b = TrackBuilder()
        b.add(fixAt(0.0)); b.add(fixAt(5.0, northM = 100.0))
        val s = b.snapshot()
        assertThat(s.distanceM).isWithin(0.1).of(100.0)
        assertThat(s.goodFixes).isEqualTo(2)
        b.reset()
        assertThat(b.snapshot()).isEqualTo(TrackSnapshot(0.0, null, null, 0, 0))
    }

    @Test fun `distanceOf helper`() {
        val fixes = (0..10).map { fixAt(it * 5.0, eastM = it * 10.0) }
        assertThat(TrackBuilder.distanceOf(fixes)).isWithin(15.0).of(100.0)
    }
}

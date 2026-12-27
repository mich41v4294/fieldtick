package app.fieldtick.model.coverage

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** A lane that was walked must read as walked: whatever the pace and wherever it falls relative to the grid. */
class LaneCompletionTest {
    private val lat = 48.45
    private val lon = 18.91

    private fun lane(y: Double, length: Double = 60.0) =
        SweepLine(0, 0, metresToGeo(lat, lon, 0.0, y), metresToGeo(lat, lon, length, y), length)

    private fun walk(speed: Double, y: Double, length: Double = 60.0): Set<Long> {
        val m = CoverageMarker()
        val cells = HashSet<Long>()
        var t = 0L
        var x = 0.0
        while (x <= length) {
            val p = metresToGeo(lat, lon, x, y)
            m.onFix(t, p.lat, p.lon, 4f).forEach(cells::add)
            t += 1000
            x += speed
        }
        return cells
    }

    @Test fun aLaneWalkedAtAFastPaceIsDoneWhereverItFallsOnTheGrid() {
        // 3.3 m/s shrinks the footprint to about 1.4 m, under half a 3.2 m cell: the cell centres of a whole row can be outside it.
        for (y in 0..32) {
            val l = lane(y * 0.1)
            val f = SweepProgress.fraction(l, SetCoverage(walk(3.3, y * 0.1)))
            assertThat(f).isAtLeast(SweepProgress.DONE_FRACTION)
        }
    }

    @Test fun aLaneWalkedAtWalkingPaceIsDone() {
        for (y in listOf(0.0, 0.8, 1.6, 2.4)) {
            assertThat(SweepProgress.fraction(lane(y), SetCoverage(walk(1.4, y)))).isAtLeast(0.95)
        }
    }

    @Test fun aLaneWalkedByCarIsNotDone() {
        assertThat(SweepProgress.fraction(lane(0.0, 200.0), SetCoverage(walk(12.0, 0.0, 200.0)))).isLessThan(0.3)
    }

    @Test fun reachingTheEndOfAMostlyCoveredLaneCountsAsPassed() {
        val l = lane(0.0)
        assertThat(SweepProgress.walkedPastEnd(l, 0.6, metresToGeo(lat, lon, 61.0, 1.0), 4.0)).isTrue()
        // Not at the end, too far sideways, or hardly covered: not passed.
        assertThat(SweepProgress.walkedPastEnd(l, 0.6, metresToGeo(lat, lon, 30.0, 0.0), 4.0)).isFalse()
        assertThat(SweepProgress.walkedPastEnd(l, 0.6, metresToGeo(lat, lon, 61.0, 12.0), 4.0)).isFalse()
        assertThat(SweepProgress.walkedPastEnd(l, 0.1, metresToGeo(lat, lon, 61.0, 0.0), 4.0)).isFalse()
    }

    @Test fun aClosedRingIsNeverPassedByItsEnd() {
        val a = metresToGeo(lat, lon, 0.0, 0.0)
        val ring = SweepLine(0, 0, listOf(a, metresToGeo(lat, lon, 20.0, 0.0), metresToGeo(lat, lon, 20.0, 20.0), a), 60.0, closed = true)
        assertThat(SweepProgress.walkedPastEnd(ring, 0.9, a, 4.0)).isFalse()
    }

    @Test fun passedLanesAdvanceTheCounterAndTheNextLine() {
        val fractions = doubleArrayOf(0.55, 0.9, 0.0)
        val order = listOf(0, 1, 2)
        assertThat(SweepProgress.next(fractions, order)).isEqualTo(0)
        val eff = SweepProgress.withPassed(fractions, setOf(0))
        assertThat(SweepProgress.next(eff, order)).isEqualTo(2)
        assertThat(SweepProgress.doneCount(eff, order)).isEqualTo(2)
        // The raw fractions (the percentage) are not changed.
        assertThat(fractions[0]).isEqualTo(0.55)
    }

    @Test fun cueTrackerMovesOnWhenTheLaneIsPassed() {
        val plan = SweepPlan(90.0, 4.0, listOf(lane(0.0).copy(index = 0), lane(4.0).copy(index = 1)))
        val t = SweepCueTracker(plan, listOf(0, 1))
        val f = doubleArrayOf(0.5, 0.0)
        t.update(0, null, f)
        assertThat(t.currentLine).isEqualTo(0)
        t.update(1000, null, f, setOf(0))
        assertThat(t.currentLine).isEqualTo(1)
    }
}

class PaceTrackerTest {
    private fun feed(speed: Double, seconds: Int = 12): PaceTracker {
        val t = PaceTracker()
        for (s in 0..seconds) {
            val p = metresToGeo(50.0, 14.0, speed * s, 0.0)
            t.add(s * 1000L, p.lat, p.lon)
        }
        return t
    }

    @Test fun walkingIsNormal() = assertThat(feed(1.4).paceAt(12_000)).isEqualTo(Pace.NORMAL)

    @Test fun aJogIsFast() = assertThat(feed(2.8).paceAt(12_000)).isEqualTo(Pace.FAST)

    @Test fun twelveMetresPerSecondIsTooFast() = assertThat(feed(12.0).paceAt(12_000)).isEqualTo(Pace.TOO_FAST)

    @Test fun jitterWhileStandingIsNotTooFast() {
        val t = PaceTracker()
        for (s in 0..20) {
            val p = metresToGeo(50.0, 14.0, if (s % 2 == 0) 0.0 else 3.0, 0.0)
            t.add(s * 1000L, p.lat, p.lon)
        }
        assertThat(t.paceAt(20_000)).isNotEqualTo(Pace.TOO_FAST)
    }

    @Test fun theHintExpiresWhenNoFixArrives() {
        assertThat(feed(12.0).paceAt(12_000 + 30_000)).isEqualTo(Pace.NORMAL)
    }
}

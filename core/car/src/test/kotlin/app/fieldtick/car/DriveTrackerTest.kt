package app.fieldtick.car

import app.fieldtick.car.SyntheticDrive.T0
import app.fieldtick.car.SyntheticDrive.drive
import app.fieldtick.car.SyntheticDrive.leg
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.math.abs

class DriveTrackerTest {
    private fun run(samples: List<DriveSample>, params: CarParams = CarParams()): Pair<DriveTracker, List<DriveEvent>> {
        val t = DriveTracker(params)
        val ev = ArrayList<DriveEvent>()
        samples.forEach { ev += t.onSample(it) }
        ev += t.flush()
        return t to ev
    }

    // ---- distance-based sampling ----

    @Test fun binsCloseByDistanceAtSpeed() {
        val (t, _) = run(leg(0, 120, 14.0)) // 50 km/h
        assertThat(t.bins).isNotEmpty()
        // Every full bin has at least 25 m and less than 25 m + one step.
        t.bins.dropLast(1).forEach {
            assertThat(it.distanceM).isAtLeast(25.0)
            assertThat(it.distanceM).isLessThan(25.0 + 14.0 + 1.0)
        }
        assertThat(t.distanceM).isWithin(1.0).of(14.0 * 119)
    }

    @Test fun slowDrivingIntegratesLongerSoBinsHoldMoreCounts() {
        val fast = run(leg(0, 200, 14.0)).first.bins.dropLast(1)
        val slow = run(leg(0, 200, 5.0)).first.bins.dropLast(1)
        assertThat(slow.map { it.liveS }.average()).isGreaterThan(fast.map { it.liveS }.average() * 2)
        assertThat(slow.map { it.counts }.average()).isGreaterThan(fast.map { it.counts }.average() * 2)
        // Rates stay comparable: integration time changes the noise, not the value.
        assertThat(slow.map { it.cps }.average()).isWithin(1.0).of(fast.map { it.cps }.average())
    }

    @Test fun standingStillClosesBinsByTime() {
        val t = DriveTracker()
        val samples = leg(0, 100, 0.0)
        samples.forEach { t.onSample(it) }
        t.flush()
        assertThat(t.bins.first().durationMs).isAtLeast(29_000)
        assertThat(t.bins.all { it.standing }).isTrue()
        assertThat(t.distanceM).isEqualTo(0.0)
    }

    @Test fun binDistanceIsConfigurable() {
        val (t, _) = run(leg(0, 100, 14.0), CarParams(binDistanceM = 100.0))
        t.bins.dropLast(1).forEach { assertThat(it.distanceM).isAtLeast(100.0) }
    }

    @Test fun binPositionIsMovedBackByTheDetectorLag() {
        val params = CarParams(binDistanceM = 100.0)
        val (t, _) = run(leg(0, 60, 14.0), params)
        val b = t.bins[2]
        val midX = 14.0 * ((b.startWallMs + b.endWallMs) / 2 - T0) / 1000.0
        val x = SyntheticDrive.xOfLon(b.lon)
        assertThat(midX - x).isWithin(1.0).of(14.0 * 2.0) // two seconds of lag at 14 m/s
    }

    // ---- speed segmentation ----

    @Test fun speedSegmentsFollowTheThresholdWithHysteresis() {
        val samples = drive(60 to 10.0, 60 to 20.0, 60 to 10.0)
        val (t, _) = run(samples)
        val seg = DriveAnalyzer.speedSegments(t.bins)
        assertThat(seg.map { it.tooFast }).containsExactly(false, true, false).inOrder()
        assertThat(seg[1].distanceM).isWithin(150.0).of(20.0 * 60)
    }

    @Test fun speedBetweenThresholdAndExitIsStickyNotFlickering() {
        // 14.5 m/s (52 km/h) enters; 13 m/s (46.8 km/h, above 45 = 90 % exit) stays too fast; 11 m/s (39.6) leaves.
        val (t, _) = run(drive(30 to 14.5, 30 to 13.0, 30 to 11.0))
        val seg = DriveAnalyzer.speedSegments(t.bins)
        assertThat(seg.map { it.tooFast }).containsExactly(true, false).inOrder()
        assertThat(seg[0].endWallMs - T0).isAtLeast(55_000)
    }

    @Test fun aShortRunIsMergedIntoItsNeighbourInTheSegmentList() {
        fun bin(startS: Int, endS: Int, fast: Boolean) = DriveBin(
            T0 + startS * 1000L, T0 + endS * 1000L, 50.0, 14.0, 20.0, if (fast) 20.0 else 5.0, 10.0, 1.0, 10.0, 0.1, fast, false, 2,
        )
        val bins = listOf(bin(0, 20, true), bin(20, 21, false), bin(21, 40, true), bin(40, 60, false))
        val seg = DriveAnalyzer.speedSegments(bins)
        assertThat(seg.map { it.tooFast }).containsExactly(true, false).inOrder()
        assertThat(seg[0].endWallMs).isEqualTo(T0 + 40_000)
        assertThat(seg[0].distanceM).isWithin(1e-9).of(60.0)
    }

    @Test fun noBinsNoSegments() {
        assertThat(DriveAnalyzer.speedSegments(emptyList())).isEmpty()
    }

    @Test fun gnssJitterWhileStandingIsNeverTooFast() {
        // Alternate 4 m east/west of the true spot every second: single-step speed is 4 m/s, the window sees ~1 m/s.
        val jitter = (0 until 60).map { i ->
            DriveSample(T0 + i * 1000L, 10.0, 0.1, SyntheticDrive.LAT, SyntheticDrive.lonAt(if (i % 2 == 0) 0.0 else 4.0), 4f, null, null)
        }
        val (t, _) = run(jitter)
        assertThat(t.maxSpeedMps).isLessThan(4.5) // only the first, still unwindowed step sees the full 4 m
        assertThat(t.bins.none { it.tooFast }).isTrue()
    }

    @Test fun tooFastChangeEventsFireOnTransitions() {
        val (_, ev) = run(drive(30 to 10.0, 60 to 25.0, 30 to 10.0))
        val changes = ev.filterIsInstance<DriveEvent.TooFastChanged>().map { it.tooFast }
        assertThat(changes).containsExactly(true, false).inOrder()
    }

    // ---- hotspots ----

    private fun withSpike(at: Int, len: Int, spike: Double = 80.0): (Int) -> Double =
        { i -> if (i in at until at + len) spike else SyntheticDrive.noisyBg(i) }

    @Test fun detectsAHotspotWithPositionTimeAndSpeed() {
        val v = 10.0
        val samples = leg(0, 200, v, cps = withSpike(100, 6))
        val (t, ev) = run(samples)
        val started = ev.filterIsInstance<DriveEvent.HotspotStarted>()
        val ended = ev.filterIsInstance<DriveEvent.HotspotEnded>()
        assertThat(started).hasSize(1)
        assertThat(ended).hasSize(1)
        val h = ended.single().hotspot
        assertThat(h.startWallMs).isAtLeast(T0 + 98_000)
        assertThat(h.startWallMs).isAtMost(T0 + 106_000)
        assertThat(h.speedKmh).isWithin(1.0).of(36.0)
        assertThat(h.peakCps).isGreaterThan(40.0)
        assertThat(h.ratio).isGreaterThan(3.0)
        assertThat(h.tooFast).isFalse()
        // Position is on the road around the spike (x = 1000..1060 m), moved back by the lag.
        val x = SyntheticDrive.xOfLon(h.lon)
        assertThat(x).isAtLeast(v * 100 - 2 * v - 25)
        assertThat(x).isAtMost(v * 106)
        assertThat(t.hotspots).hasSize(1)
    }

    @Test fun noHotspotInPlainBackgroundOrBeforeABackgroundExists() {
        assertThat(run(leg(0, 300, 14.0)).first.hotspots).isEmpty()
        // A spike in the first bins has no background to compare with.
        assertThat(run(leg(0, 60, 14.0, cps = withSpike(0, 4))).first.hotspots).isEmpty()
    }

    @Test fun smallRelativeBumpsBelowTheMinimumDeltaAreIgnored() {
        // bg 0.5 cps (0.005 uSv/h): triple is only +0.01 uSv/h, under the 0.03 floor.
        val s = leg(0, 200, 10.0, cps = { i -> if (i in 100..106) 1.5 else 0.5 })
        assertThat(run(s).first.hotspots).isEmpty()
    }

    @Test fun twoSeparatedHotspotsGetSequenceNumbers() {
        val spikes: (Int) -> Double = { i -> if (i in 100..105 || i in 250..255) 90.0 else SyntheticDrive.noisyBg(i) }
        val h = run(leg(0, 400, 10.0, cps = spikes)).first.hotspots
        assertThat(h.map { it.seq }).containsExactly(1, 2).inOrder()
    }

    @Test fun aHotspotPassedTooFastIsFlaggedButStillReported() {
        val h = run(leg(0, 200, 25.0, cps = withSpike(100, 4, 400.0))).first.hotspots
        assertThat(h).hasSize(1)
        assertThat(h.single().tooFast).isTrue()
    }

    @Test fun startedEventComesBeforeTheEndAndActiveHotspotIsExposed() {
        val t = DriveTracker()
        var sawActive = false
        var started = false
        for (s in leg(0, 200, 10.0, cps = withSpike(100, 12))) {
            val ev = t.onSample(s)
            if (ev.any { it is DriveEvent.HotspotStarted }) started = true
            if (t.activeHotspot != null) sawActive = true
        }
        assertThat(started).isTrue()
        assertThat(sawActive).isTrue()
        assertThat(t.activeHotspot).isNull() // ended by the bins after the spike
    }

    // ---- replay ----

    @Test fun replayFromStoredSamplesEqualsTheLiveRun() {
        val samples = drive(100 to 12.0, 100 to 22.0) { i -> if (i in 50..54) 80.0 else if (i in 150..152) 300.0 else SyntheticDrive.noisyBg(i) }
        val (live, _) = run(samples)
        val replay = DriveAnalyzer.analyze(samples)
        assertThat(replay.bins).isEqualTo(live.bins)
        assertThat(replay.hotspots).isEqualTo(live.hotspots)
        assertThat(replay.summary).isEqualTo(live.summary())
        assertThat(replay.hotspots).isNotEmpty()
    }

    // ---- gaps and glitches ----

    @Test fun aGapAddsNoDistanceAndStartsANewRun() {
        val a = leg(0, 30, 10.0)
        val b = leg(60, 30, 10.0, startX = 5_000.0) // 30 s later, 4 km further
        val (t, ev) = run(a + b)
        assertThat(ev.any { it is DriveEvent.Gap }).isTrue()
        assertThat(t.distanceM).isWithin(1.0).of(2 * 10.0 * 29)
    }

    @Test fun aSinglePositionGlitchIsTreatedAsAGap() {
        val a = leg(0, 20, 10.0)
        val glitch = a.last().copy(wallMs = T0 + 20_000, lon = SyntheticDrive.lonAt(50_000.0))
        val b = leg(21, 20, 10.0, startX = 210.0)
        val (t, _) = run(a + glitch + b)
        assertThat(t.distanceM).isLessThan(500.0)
    }

    @Test fun samplesWithoutAFixAreCountedAndSkipped() {
        val s = leg(0, 20, 10.0).mapIndexed { i, x -> if (i in 5..8) x.copy(lat = null, lon = null) else x }
        val (t, _) = run(s)
        assertThat(t.droppedNoFix).isEqualTo(4)
        assertThat(t.sampleCount).isEqualTo(20)
    }

    @Test fun duplicateAndOutOfOrderSamplesAreIgnored() {
        val s = leg(0, 10, 10.0)
        val t = DriveTracker()
        s.forEach { t.onSample(it) }
        t.onSample(s[3])
        assertThat(t.sampleCount).isEqualTo(10)
    }

    // ---- pins ----

    @Test fun spotIsLagCorrectedAndCarriesThePeakOfTheLastTenSeconds() {
        val v = 20.0
        val t = DriveTracker()
        val samples = leg(0, 60, v, cps = { i -> if (i == 55) 120.0 else SyntheticDrive.noisyBg(i) })
        samples.forEach { t.onSample(it) }
        val now = T0 + 59_000
        val pin = t.spot(now)!!
        // Current position x = 20 * 59; the pin is two seconds (40 m) behind.
        assertThat(SyntheticDrive.xOfLon(pin.lon)).isWithin(1.0).of(v * 59 - v * 2)
        assertThat(pin.peakCps).isEqualTo(120.0)
        assertThat(pin.speedKmh).isWithin(1.0).of(72.0)
        assertThat(pin.tooFast).isTrue()
    }

    @Test fun spotNeedsAFreshFix() {
        val t = DriveTracker()
        leg(0, 20, 10.0).forEach { t.onSample(it) }
        assertThat(t.spot(T0 + 19_000 + 6_000)).isNull()
        assertThat(DriveTracker().spot(T0)).isNull()
    }

    // ---- summary ----

    @Test fun summaryTotals() {
        val samples = drive(100 to 10.0, 100 to 20.0, cps = withSpike(150, 6))
        val s = run(samples).first.summary(revisitCount = 2)!!
        assertThat(s.revisitCount).isEqualTo(2)
        assertThat(s.distanceM).isWithin(5.0).of(10.0 * 99 + 20.0 * 100)
        assertThat(s.maxSpeedKmh).isWithin(2.0).of(72.0)
        assertThat(s.tooFastDistanceM).isGreaterThan(1000.0)
        assertThat(s.tooFastFraction).isWithin(0.15).of(0.66)
        assertThat(s.maxDoseRateMicroSvH).isWithin(1e-9).of(0.8)
        assertThat(abs(SyntheticDrive.xOfLon(s.maxDoseLon!!) - (1000 + 20.0 * 50))).isLessThan(30.0)
        assertThat(s.medianDoseRateMicroSvH).isWithin(0.02).of(0.10)
        assertThat(s.hotspots).hasSize(1)
        assertThat(s.durationMs).isEqualTo(199_000)
    }

    @Test fun emptyDriveHasNoSummary() {
        assertThat(DriveTracker().summary()).isNull()
        assertThat(DriveAnalyzer.analyze(emptyList()).summary).isNull()
    }
}

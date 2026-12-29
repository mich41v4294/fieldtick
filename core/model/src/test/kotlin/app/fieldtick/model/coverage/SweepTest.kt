package app.fieldtick.model.coverage

import app.fieldtick.geo.Geo
import com.google.common.truth.Truth.assertThat
import org.junit.Test

private fun poly(lat: Double, lon: Double, vararg xy: Double): GeoPolygon =
    GeoPolygon((xy.indices step 2).map { metresToGeo(lat, lon, xy[it], xy[it + 1]) })

private fun plan(r: SweepResult): SweepPlan = (r as SweepResult.Ok).plan

class SweepPlannerTest {
    private val lat = 50.0
    private val lon = 14.0

    @Test fun rectangleGivesOneLinePerSpacingAlongTheLongAxis() {
        val p = plan(SweepPlanner.plan(rect(lat, lon, 100.0, 40.0), 4.0))
        assertThat(p.bearingDeg).isWithin(0.01).of(90.0) // the long side runs east-west
        assertThat(p.lines).hasSize(10)
        for (l in p.lines) assertThat(l.lengthM).isWithin(0.6).of(100.0)
        assertThat(p.totalLengthM).isWithin(6.0).of(1000.0)
        // Neighbouring tracks are one spacing apart.
        val d = Geo.distanceM(p.lines[0].end, p.lines[1].start)
        assertThat(d).isWithin(0.5).of(4.0)
    }

    @Test fun boustrophedonAlternatesDirectionAndNeighboursConnectEndToEnd() {
        val p = plan(SweepPlanner.plan(rect(lat, lon, 100.0, 40.0), 4.0))
        for (i in 0 until p.lines.size - 1) {
            val turn = Geo.distanceM(p.lines[i].end, p.lines[i + 1].start)
            assertThat(turn).isWithin(0.5).of(4.0) // the turn is one spacing long, never a crossing
        }
        val b0 = Geo.bearingDeg(p.lines[0].start, p.lines[0].end)
        val b1 = Geo.bearingDeg(p.lines[1].start, p.lines[1].end)
        assertThat(Math.abs(Geo.relativeDeg(b0, b1))).isWithin(1.0).of(180.0)
    }

    @Test fun manualBearingIsRespected() {
        val p = plan(SweepPlanner.plan(rect(lat, lon, 100.0, 40.0), 5.0, bearingDeg = 0.0))
        assertThat(p.bearingDeg).isEqualTo(0.0)
        assertThat(p.lines).hasSize(20) // 100 m across at 5 m
        for (l in p.lines) assertThat(l.lengthM).isWithin(0.6).of(40.0)
        val b = Geo.bearingDeg(p.lines[0].start, p.lines[0].end)
        assertThat(b == 0.0 || Math.abs(b - 180.0) < 1.0 || b > 359.0 || b < 1.0).isTrue()
    }

    @Test fun rotatedRectangleStillGetsItsLongAxis() {
        val c = Math.cos(Math.toRadians(33.0))
        val s = Math.sin(Math.toRadians(33.0))
        fun at(x: Double, y: Double) = doubleArrayOf(x * c - y * s, x * s + y * c)
        val corners = listOf(at(-60.0, -10.0), at(60.0, -10.0), at(60.0, 10.0), at(-60.0, 10.0))
        val polygon = poly(lat, lon, *corners.flatMap { it.toList() }.toDoubleArray())
        val p = plan(SweepPlanner.plan(polygon, 4.0))
        // The long axis is 33 degrees from the x axis, i.e. bearing 90 - 33 = 57.
        assertThat(p.bearingDeg).isWithin(0.5).of(57.0)
        assertThat(p.lines).hasSize(5)
    }

    @Test fun convexTriangleLinesAreInsideAndShrinkTowardsTheApex() {
        val tri = poly(lat, lon, 0.0, 0.0, 60.0, 0.0, 30.0, 50.0)
        val p = plan(SweepPlanner.plan(tri, 5.0, bearingDeg = 90.0))
        val lengths = p.lines.sortedBy { it.track }.map { it.lengthM }
        assertThat(lengths.max()).isGreaterThan(lengths.min() * 3)
        for (l in p.lines) {
            assertThat(Geo.contains(tri, SweepProgress.lerp(l.start, l.end, 0.5))).isTrue()
        }
    }

    @Test fun concaveUShapeSplitsTracksAroundTheNotch() {
        // A U opening north: a 60 x 10 base with two 20 m wide, 30 m tall arms.
        val u = poly(lat, lon, 0.0, 0.0, 60.0, 0.0, 60.0, 40.0, 40.0, 40.0, 40.0, 10.0, 20.0, 10.0, 20.0, 40.0, 0.0, 40.0)
        val p = plan(SweepPlanner.plan(u, 5.0, bearingDeg = 90.0))
        // 8 tracks: the 2 across the base are whole, the 6 across the arms are in two pieces.
        assertThat(p.lines).hasSize(14)
        for (l in p.lines) {
            for (t in listOf(0.1, 0.5, 0.9)) {
                assertThat(Geo.contains(u, SweepProgress.lerp(l.start, l.end, t))).isTrue()
            }
        }
        val perTrack = p.lines.groupBy { it.track }.mapValues { it.value.size }
        assertThat(perTrack.values.count { it == 2 }).isEqualTo(6)
        assertThat(perTrack.values.count { it == 1 }).isEqualTo(2)
        // Lines keep their order index and none is shorter than a metre.
        assertThat(p.lines.map { it.index }).isEqualTo(p.lines.indices.toList())
        assertThat(p.lines.all { it.lengthM >= SweepPlanner.MIN_LINE_M }).isTrue()
    }

    @Test fun holeCutsTheLinesThatCrossIt() {
        val outer = rect(lat, lon, 50.0, 50.0).outer
        val hole = rect(lat, lon, 20.0, 20.0).outer
        val shape = GeoPolygon(outer, listOf(hole))
        val p = plan(SweepPlanner.plan(shape, 5.0, bearingDeg = 90.0))
        assertThat(p.lines).hasSize(14) // 10 tracks, 4 of them through the hole
        for (l in p.lines) {
            for (t in listOf(0.2, 0.5, 0.8)) {
                assertThat(Geo.contains(shape, SweepProgress.lerp(l.start, l.end, t))).isTrue()
            }
        }
        // Area walked is the polygon area (2 500 - 400) with a 5 m strip per line.
        assertThat(p.totalLengthM * 5.0).isWithin(2100.0 * 0.12).of(2100.0)
    }

    @Test fun polygonAcrossTheAntimeridianGivesContiguousLines() {
        val shape = rect(10.0, 180.0, 100.0, 40.0)
        val p = plan(SweepPlanner.plan(shape, 4.0))
        assertThat(p.lines).hasSize(10)
        for (l in p.lines) {
            assertThat(l.lengthM).isWithin(0.6).of(100.0)
            // The great-circle distance between the end points agrees with the length: no 360 degree smear.
            assertThat(Geo.distanceM(l.start, l.end)).isWithin(0.6).of(100.0)
            assertThat(Math.abs(l.start.lon)).isGreaterThan(179.9)
        }
        assertThat(p.lines.any { it.start.lon > 0 } && p.lines.any { it.start.lon < 0 || it.end.lon < 0 }).isTrue()
    }

    @Test fun startNearPicksTheMirrorOrderThatStartsClosest() {
        val shape = rect(lat, lon, 100.0, 40.0)
        val corners = listOf(
            metresToGeo(lat, lon, -50.0, -20.0), metresToGeo(lat, lon, 50.0, -20.0),
            metresToGeo(lat, lon, 50.0, 20.0), metresToGeo(lat, lon, -50.0, 20.0),
        )
        for (c in corners) {
            val p = plan(SweepPlanner.plan(shape, 4.0, startNear = c))
            assertThat(Geo.distanceM(c, p.lines.first().start)).isLessThan(5.0)
        }
        // Without it the order is the deterministic default.
        assertThat(plan(SweepPlanner.plan(shape, 4.0))).isEqualTo(plan(SweepPlanner.plan(shape, 4.0)))
    }

    @Test fun badInputIsReportedNotThrown() {
        assertThat(SweepPlanner.plan(GeoPolygon(emptyList()), 4.0)).isEqualTo(SweepResult.Failure.BAD_POLYGON)
        assertThat(SweepPlanner.plan(GeoPolygon(listOf(GeoPoint(1.0, 1.0), GeoPoint(1.0, 2.0))), 4.0)).isEqualTo(SweepResult.Failure.BAD_POLYGON)
        assertThat(SweepPlanner.plan(rect(lat, lon, 10.0, 10.0), 0.0)).isEqualTo(SweepResult.Failure.BAD_SPACING)
        assertThat(SweepPlanner.plan(rect(lat, lon, 10.0, 10.0), Double.NaN)).isEqualTo(SweepResult.Failure.BAD_SPACING)
        assertThat(SweepPlanner.plan(rect(lat, lon, 20_000.0, 20_000.0), 1.0)).isEqualTo(SweepResult.Failure.TOO_MANY_LINES)
    }

    @Test fun closedRingWithRepeatedFirstPointIsAccepted() {
        val r = rect(lat, lon, 60.0, 30.0)
        val closed = GeoPolygon(r.outer + r.outer.first())
        assertThat(plan(SweepPlanner.plan(closed, 5.0)).lines).hasSize(6)
    }

    @Test fun autoBearingIsDeterministic() {
        val shape = rect(lat, lon, 30.0, 90.0)
        assertThat(SweepPlanner.autoBearing(shape)).isWithin(0.01).of(0.0) // long axis north-south
        assertThat(SweepPlanner.autoBearing(shape)).isEqualTo(SweepPlanner.autoBearing(shape))
    }
}

class SweepProgressTest {
    private val lat = 50.0
    private val lon = 14.0
    private val area = rect(lat, lon, 100.0, 40.0)
    private val sweep = plan(SweepPlanner.plan(area, 4.0))

    private fun coverLines(lines: List<SweepLine>, radius: Double = 3.0): Set<Long> {
        val cells = HashSet<Long>()
        for (l in lines) CoverageGrid.stampCapsule(l.start, l.end, radius, cells)
        return cells
    }

    @Test fun linesAreDoneWhenTheirCellsAreCovered() {
        val cells = coverLines(sweep.lines.take(3))
        val f = SweepProgress.fractions(sweep, SetCoverage(cells))
        assertThat(f[0]).isEqualTo(1.0)
        assertThat(f[2]).isEqualTo(1.0)
        assertThat(f[5]).isLessThan(0.1)
        assertThat(SweepProgress.next(f, sweep.lines.indices.toList())).isEqualTo(3)
        assertThat(SweepProgress.doneCount(f, sweep.lines.indices.toList())).isEqualTo(3)
    }

    @Test fun halfWalkedLineIsNotDone() {
        val l = sweep.lines[0]
        val half = SweepLine(0, 0, l.start, SweepProgress.lerp(l.start, l.end, 0.5), l.lengthM / 2)
        val f = SweepProgress.fraction(l, SetCoverage(coverLines(listOf(half))))
        assertThat(f).isWithin(0.1).of(0.5)
        assertThat(f).isLessThan(SweepProgress.DONE_FRACTION)
    }

    @Test fun nextFollowsOnlyTheWalkersOwnLines() {
        val f = SweepProgress.fractions(sweep, SetCoverage(coverLines(sweep.lines.take(2))))
        val mine = listOf(5, 6, 7)
        assertThat(SweepProgress.next(f, mine)).isEqualTo(5)
        val allDone = DoubleArray(sweep.lines.size) { 1.0 }
        assertThat(SweepProgress.next(allDone, mine)).isNull()
    }

    @Test fun otherMembersCoverageCountsViaTheUnion() {
        val mine = SetCoverage(coverLines(sweep.lines.take(2)))
        val theirs = SetCoverage(coverLines(sweep.lines.subList(2, 6)))
        val f = SweepProgress.fractions(sweep, UnionCoverage(listOf(mine, theirs)))
        assertThat(SweepProgress.next(f, sweep.lines.indices.toList())).isEqualTo(6)
    }

    @Test fun cuesAnnounceNextLineDriftBackOnAndFinish() {
        val order = sweep.lines.indices.toList()
        val tracker = SweepCueTracker(sweep, order)
        val none = DoubleArray(sweep.lines.size)
        val line = sweep.lines[0]
        val onLine = SweepProgress.lerp(line.start, line.end, 0.4)
        val first = tracker.update(0, onLine, none)
        assertThat(first).containsExactly(SweepCue.NextLine(0, 1, order.size))
        // Same line, still on it: silence.
        assertThat(tracker.update(1_000, onLine, none)).isEmpty()
        // 6 m off the line, to the right of the travel direction (the line is on the left of us).
        val off = Geo.destination(onLine, Geo.bearingDeg(line.start, line.end) + 90.0, 6.0)
        assertThat(tracker.update(2_000, off, none)).isEmpty() // not yet: the hold time
        val cue = tracker.update(7_000, off, none).single() as SweepCue.OffLine
        assertThat(cue.offsetM).isWithin(0.5).of(6.0)
        assertThat(cue.lineIsOnRight).isFalse()
        assertThat(tracker.update(8_000, off, none)).isEmpty() // rate limited
        assertThat(tracker.update(9_000, onLine, none)).containsExactly(SweepCue.BackOnLine)
        // Line 0 done: the next one is announced; everything done: a single AllDone.
        val d0 = none.copyOf().also { it[0] = 1.0 }
        assertThat(tracker.update(10_000, onLine, d0)).containsExactly(SweepCue.NextLine(1, 2, order.size))
        val all = DoubleArray(sweep.lines.size) { 1.0 }
        assertThat(tracker.update(11_000, onLine, all)).containsExactly(SweepCue.AllDone)
        assertThat(tracker.update(12_000, onLine, all)).isEmpty()
    }

    @Test fun approachingTheLineFromBeyondItsEndIsNotDrift() {
        val tracker = SweepCueTracker(sweep, sweep.lines.indices.toList())
        val line = sweep.lines[0]
        val before = Geo.destination(line.start, Geo.bearingDeg(line.end, line.start), 30.0)
        tracker.update(0, before, DoubleArray(sweep.lines.size))
        assertThat(tracker.update(10_000, before, DoubleArray(sweep.lines.size))).isEmpty()
    }
}

class GeoMathTest {
    @Test fun distanceAndBearingAreRight() {
        val a = GeoPoint(50.0, 14.0)
        val north = Geo.destination(a, 0.0, 1000.0)
        assertThat(Geo.distanceM(a, north)).isWithin(0.5).of(1000.0)
        assertThat(Geo.bearingDeg(a, north)).isWithin(0.01).of(0.0)
        val ne = Geo.destination(a, 45.0, 500.0)
        assertThat(Geo.bearingDeg(a, ne)).isWithin(0.1).of(45.0)
        assertThat(Geo.distanceM(a, ne)).isWithin(0.5).of(500.0)
    }

    @Test fun antimeridianDistanceIsShort() {
        val d = Geo.distanceM(GeoPoint(0.0, 179.9995), GeoPoint(0.0, -179.9995))
        assertThat(d).isWithin(1.0).of(111.2)
        assertThat(Geo.bearingDeg(GeoPoint(0.0, 179.9995), GeoPoint(0.0, -179.9995))).isWithin(0.01).of(90.0)
    }

    @Test fun relativeBearingIsTheShortWayRound() {
        assertThat(Geo.relativeDeg(10.0, 350.0)).isWithin(1e-9).of(20.0)
        assertThat(Geo.relativeDeg(350.0, 10.0)).isWithin(1e-9).of(-20.0)
        assertThat(Geo.relativeDeg(180.0, 0.0)).isWithin(1e-9).of(180.0)
    }

    @Test fun pointInPolygonWithHoleAndAreaMath() {
        val outer = rect(50.0, 14.0, 100.0, 100.0).outer
        val hole = rect(50.0, 14.0, 40.0, 40.0).outer
        val shape = GeoPolygon(outer, listOf(hole))
        assertThat(Geo.contains(shape, GeoPoint(50.0, 14.0))).isFalse()
        assertThat(Geo.contains(shape, metresToGeo(50.0, 14.0, 35.0, 0.0))).isTrue()
        assertThat(Geo.contains(shape, metresToGeo(50.0, 14.0, 80.0, 0.0))).isFalse()
        assertThat(Geo.areaM2(shape)).isWithin(50.0).of(10_000.0 - 1_600.0)
    }

    @Test fun segmentOffsetIsSignedAgainstTheDirectionOfTravel() {
        val a = GeoPoint(50.0, 14.0)
        val b = Geo.destination(a, 90.0, 100.0) // heading east
        val south = Geo.destination(Geo.destination(a, 90.0, 50.0), 180.0, 4.0) // right of an eastbound walker
        val f = Geo.distanceToSegment(south, a, b)
        assertThat(f.distanceM).isWithin(0.2).of(4.0)
        assertThat(f.signedOffsetM).isWithin(0.2).of(4.0)
        assertThat(f.along).isWithin(0.01).of(0.5)
    }
}

class PolygonCodecTest {
    @Test fun roundTripsRingsAndHolesToOneCentimetre() {
        val shape = GeoPolygon(rect(50.0, 14.0, 60.0, 40.0).outer, listOf(rect(50.0, 14.0, 10.0, 10.0).outer))
        val back = PolygonCodec.decode(PolygonCodec.encode(shape))!!
        assertThat(back.holes).hasSize(1)
        for ((a, b) in shape.outer.zip(back.outer)) assertThat(Geo.distanceM(a, b)).isLessThan(0.02)
    }

    @Test fun badTextIsRejectedNotThrown() {
        assertThat(PolygonCodec.decode("")).isNull()
        assertThat(PolygonCodec.decode("x,y;1,2")).isNull()
        assertThat(PolygonCodec.decode("91.0,0.0;1.0,1.0;2.0,2.0")).isNull() // an invalid latitude leaves two points
        assertThat(PolygonCodec.decode("1.0,1.0;1.0,2.0;2.0,2.0|1.0,1.0")!!.holes).isEmpty()
    }
}

class NavAudioGuideTest {
    @Test fun speaksAtTheStartThenOnlyWhenSomethingChanged() {
        val g = NavAudioGuide()
        val first = g.update(0, 480.0, 10.0, false) as NavSpeech.Distance
        assertThat(first.distanceM).isEqualTo(500)
        assertThat(first.turn).isEqualTo(NavTurn.STRAIGHT)
        // Walking straight towards it: nothing for a while.
        assertThat(g.update(10_000, 440.0, 8.0, false)).isNull()
        assertThat(g.update(30_000, 400.0, 5.0, false)).isNull()
        // Distance dropped to 60 %.
        assertThat(g.update(60_000, 280.0, 5.0, false)).isInstanceOf(NavSpeech.Distance::class.java)
    }

    @Test fun aTurnIsAnnouncedButNotMoreOftenThanTheMinimumGap() {
        val g = NavAudioGuide()
        g.update(0, 300.0, 0.0, false)
        assertThat(g.update(3_000, 297.0, 80.0, false)).isNull() // too soon
        val t = g.update(9_000, 295.0, 80.0, false) as NavSpeech.Distance
        assertThat(t.turn).isEqualTo(NavTurn.RIGHT)
        val back = g.update(20_000, 295.0, -170.0, false) as NavSpeech.Distance
        assertThat(back.turn).isEqualTo(NavTurn.BEHIND)
    }

    @Test fun arrivalIsAnnouncedOnceAndRearmsAfterLeaving() {
        val g = NavAudioGuide()
        g.update(0, 40.0, null, false)
        assertThat(g.update(20_000, 3.0, null, true)).isEqualTo(NavSpeech.Arrived)
        assertThat(g.update(21_000, 2.0, null, true)).isNull()
        assertThat(g.update(60_000, 30.0, null, false)).isInstanceOf(NavSpeech.Distance::class.java)
        assertThat(g.update(61_000, 3.0, null, true)).isEqualTo(NavSpeech.Arrived)
    }

    @Test fun withoutAHeadingThereIsNoTurnAndAReminderComesWhenMoving() {
        val g = NavAudioGuide()
        assertThat((g.update(0, 100.0, null, false) as NavSpeech.Distance).turn).isNull()
        assertThat(g.update(30_000, 99.0, null, false)).isNull()
        assertThat(g.update(46_000, 90.0, null, false)).isNotNull()
    }

    @Test fun distancesAreRoundedToSpeakableNumbers() {
        assertThat(NavAudioGuide.speakable(3.0)).isEqualTo(5)
        assertThat(NavAudioGuide.speakable(47.0)).isEqualTo(45)
        assertThat(NavAudioGuide.speakable(123.0)).isEqualTo(120)
        assertThat(NavAudioGuide.speakable(777.0)).isEqualTo(800)
        assertThat(NavAudioGuide.speakable(1_234.0)).isEqualTo(1_200)
    }
}

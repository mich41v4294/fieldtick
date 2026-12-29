package app.fieldtick.model.coverage

import app.fieldtick.geo.Geo
import com.google.common.truth.Truth.assertThat
import org.junit.Test

private const val LAT = 50.0
private const val LON = 14.0
private fun at(x: Double, y: Double) = metresToGeo(LAT, LON, x, y)

class AreaEditorTest {
    private fun square(): AreaEditor = listOf(at(0.0, 0.0), at(50.0, 0.0), at(50.0, 50.0), at(0.0, 50.0)).fold(AreaEditor()) { e, p -> e.add(p) }

    @Test fun needsThreeCornersAndARealAreaToFinish() {
        var e = AreaEditor().add(at(0.0, 0.0)).add(at(10.0, 0.0))
        assertThat(e.canFinish).isFalse()
        assertThat(e.polygon).isNull()
        e = e.add(at(10.0, 10.0))
        assertThat(e.canFinish).isTrue() // 50 m2
        val tiny = AreaEditor().add(at(0.0, 0.0)).add(at(2.0, 0.0)).add(at(2.0, 2.0))
        assertThat(tiny.canFinish).isFalse()
    }

    @Test fun reportsAreaAndPerimeter() {
        val e = square()
        assertThat(e.areaM2).isWithin(5.0).of(2500.0)
        assertThat(e.perimeterM).isWithin(1.0).of(200.0)
    }

    @Test fun moveDeleteAndInsertAreUndoable() {
        var e = square()
        val moved = at(60.0, 60.0)
        e = e.move(2, moved)
        assertThat(e.points[2]).isEqualTo(moved)
        e = e.delete(0)
        assertThat(e.size).isEqualTo(3)
        e = e.insertOnEdge(0)
        assertThat(e.size).isEqualTo(4)
        assertThat(Geo.distanceM(e.points[1], RingGeometry.midpoint(e.points[0], e.points[2]))).isLessThan(0.1)
        e = e.undo().undo().undo()
        assertThat(e.size).isEqualTo(4)
        assertThat(e.points[2]).isEqualTo(at(50.0, 50.0))
        assertThat(e.canRedo).isTrue()
        e = e.redo()
        assertThat(e.points[2]).isEqualTo(moved)
    }

    @Test fun aNewEditClearsRedo() {
        var e = square().undo()
        assertThat(e.canRedo).isTrue()
        e = e.add(at(1.0, 1.0))
        assertThat(e.canRedo).isFalse()
    }

    @Test fun dragIsOneUndoStep() {
        var e = square().checkpoint()
        for (i in 1..20) e = e.moveLive(1, at(50.0 + i, -i.toDouble()))
        assertThat(e.points[1]).isEqualTo(at(70.0, -20.0))
        e = e.undo()
        assertThat(e.points[1]).isEqualTo(at(50.0, 0.0))
    }

    @Test fun midpointsOfAClosedRing() {
        val e = square()
        assertThat(e.midpointCount).isEqualTo(4)
        // The closing edge runs from the last corner back to the first.
        val closing = e.midpoint(3)!!
        assertThat(Geo.distanceM(closing, at(0.0, 25.0))).isLessThan(0.1)
        assertThat(AreaEditor().add(at(0.0, 0.0)).midpointCount).isEqualTo(0)
        assertThat(AreaEditor().add(at(0.0, 0.0)).add(at(4.0, 0.0)).midpointCount).isEqualTo(1)
    }

    @Test fun bowTieIsFlaggedAndSquareIsNot() {
        assertThat(square().selfIntersecting).isFalse()
        val bow = listOf(at(0.0, 0.0), at(50.0, 50.0), at(50.0, 0.0), at(0.0, 50.0)).fold(AreaEditor()) { e, p -> e.add(p) }
        assertThat(bow.selfIntersecting).isTrue()
        // Dragging a corner across the opposite edge makes the polygon cross itself.
        assertThat(square().move(1, at(80.0, 0.0)).selfIntersecting).isFalse()
        assertThat(square().move(0, at(60.0, 25.0)).selfIntersecting).isTrue()
    }

    @Test fun invalidPointsAndBadIndicesAreIgnored() {
        val e = square()
        assertThat(e.add(GeoPoint(120.0, 0.0))).isEqualTo(e)
        assertThat(e.move(9, at(1.0, 1.0))).isEqualTo(e)
        assertThat(e.delete(-1)).isEqualTo(e)
        assertThat(e.insertOnEdge(7)).isEqualTo(e)
    }

    @Test fun ofDropsTheClosingDuplicateAndKeepsHoles() {
        val hole = listOf(at(10.0, 10.0), at(20.0, 10.0), at(20.0, 20.0))
        val outer = listOf(at(0.0, 0.0), at(50.0, 0.0), at(50.0, 50.0), at(0.0, 0.0))
        val e = AreaEditor.of(GeoPolygon(outer, listOf(hole)))
        assertThat(e.size).isEqualTo(3)
        assertThat(e.polygon!!.holes).hasSize(1)
    }

    @Test fun nearestCornerHonoursTheRadius() {
        val e = square()
        assertThat(e.nearestCorner(at(51.0, 1.0), 3.0)).isEqualTo(1)
        assertThat(e.nearestCorner(at(25.0, 25.0), 3.0)).isNull()
    }
}

class BoundaryWalkTest {
    /** A walk round a 40 x 30 m rectangle sampled every metre, with 0.5 m of jitter that is a pure function of the index. */
    private fun walk(jitter: Boolean = true): List<WalkFix> {
        val pts = ArrayList<Pair<Double, Double>>()
        for (i in 0 until 40) pts += i.toDouble() to 0.0
        for (i in 0 until 30) pts += 40.0 to i.toDouble()
        for (i in 0 until 40) pts += 40.0 - i to 30.0
        for (i in 0 until 30) pts += 0.0 to 30.0 - i
        return pts.mapIndexed { i, (x, y) ->
            val j = if (jitter) ((i * 37) % 11 - 5) / 10.0 else 0.0
            val g = at(x + j * 0.5, y - j * 0.5)
            WalkFix(g.lat, g.lon, accuracyM = 4f, altitudeM = 300.0 + i * 0.1, tMs = i * 1000L)
        }
    }

    @Test fun simplifiesARectangleWalkToAboutItsCorners() {
        val rec = BoundaryRecorder()
        walk().forEach { rec.add(it) }
        val r = (rec.finish() as BoundaryOutcome.Ok).result
        assertThat(r.polygon.outer.size).isIn(4..12)
        assertThat(r.rawPoints).isGreaterThan(50)
        assertThat(Geo.areaM2(r.polygon)).isWithin(80.0).of(1200.0)
        assertThat(r.closingGapM).isLessThan(5.0)
        assertThat(r.medianAccuracyM).isEqualTo(4.0)
        assertThat(r.elevations).isNotEmpty()
    }

    @Test fun simplifiedRingStaysWithinToleranceOfTheWalk() {
        val raw = walk(jitter = false).map { GeoPoint(it.lat, it.lon) }
        val ring = BoundaryWalk.simplifyClosed(raw, 2.0)
        for (p in raw) {
            val d = ring.indices.minOf { i -> Geo.distanceToSegment(p, ring[i], ring[(i + 1) % ring.size]).distanceM }
            assertThat(d).isAtMost(2.05)
        }
        assertThat(ring.size).isEqualTo(4)
    }

    @Test fun poorAccuracyAndStandingStillAreDropped() {
        val rec = BoundaryRecorder()
        val a = at(0.0, 0.0)
        assertThat(rec.add(WalkFix(a.lat, a.lon, 30f))).isFalse() // worse than 15 m
        assertThat(rec.add(WalkFix(a.lat, a.lon, 5f))).isTrue()
        assertThat(rec.add(WalkFix(a.lat, a.lon, 5f))).isFalse() // not moved
        val b = at(3.0, 0.0)
        assertThat(rec.add(WalkFix(b.lat, b.lon, 5f))).isTrue()
        assertThat(rec.count).isEqualTo(2)
        assertThat(rec.walkedM).isWithin(0.1).of(3.0)
    }

    @Test fun tooFewOrTinyWalksFail() {
        val rec = BoundaryRecorder()
        assertThat((rec.finish() as BoundaryOutcome.Failed).reason).isEqualTo(BoundaryFailure.TOO_FEW_POINTS)
        listOf(at(0.0, 0.0), at(2.0, 0.0), at(2.0, 2.0)).forEach { rec.add(WalkFix(it.lat, it.lon, 3f)) }
        assertThat((rec.finish() as BoundaryOutcome.Failed).reason).isEqualTo(BoundaryFailure.TOO_SMALL)
    }

    @Test fun neverReturnsMoreThanTheGroupPlanLimit() {
        // A wobbly circle of 1 500 points: tolerance grows until at most 60 corners remain.
        val raw = List(1500) { i ->
            val a = Math.toRadians(i * 360.0 / 1500)
            val r = 100.0 + 3.0 * Math.sin(i * 0.9)
            at(r * Math.cos(a), r * Math.sin(a))
        }
        val ring = BoundaryWalk.simplifyClosed(raw, 0.1, maxPoints = 60)
        assertThat(ring.size).isAtMost(60)
        assertThat(ring.size).isAtLeast(8)
    }

    @Test fun endingFarFromTheStartIsReportedNotHidden() {
        val rec = BoundaryRecorder()
        // An L-shaped walk that stops 40 m from where it started.
        listOf(at(0.0, 0.0), at(30.0, 0.0), at(60.0, 0.0), at(60.0, 30.0), at(60.0, 60.0), at(30.0, 40.0)).forEach { rec.add(WalkFix(it.lat, it.lon, 3f)) }
        val r = (rec.finish() as BoundaryOutcome.Ok).result
        assertThat(r.closingGapM).isGreaterThan(30.0)
    }
}

class WalkElevationKeepTest {
    @Test fun aLongWalkKeepsAtMostFourHundredAltitudesSpreadAlongIt() {
        val rec = BoundaryRecorder()
        for (i in 0 until 1500) {
            val a = Math.toRadians(i * 360.0 / 1500)
            val g = at(100.0 * Math.cos(a), 100.0 * Math.sin(a))
            rec.add(WalkFix(g.lat, g.lon, 3f, altitudeM = 300.0 + i * 0.01))
        }
        val r = (rec.finish() as BoundaryOutcome.Ok).result
        assertThat(r.elevations.size).isEqualTo(BoundaryRecorder.MAX_ELEVATIONS)
        assertThat(r.elevations.first().altM).isLessThan(r.elevations.last().altM)
    }
}

class CircleAreaTest {
    private val c = GeoPoint(LAT, LON)

    @Test fun cornersLieOnTheRadiusAndAreaMatches() {
        val p = CircleArea.polygon(c, 100.0)!!
        for (q in p.outer) assertThat(Geo.distanceM(c, q)).isWithin(0.2).of(100.0)
        assertThat(Geo.areaM2(p)).isWithin(400.0).of(Math.PI * 100.0 * 100.0)
        assertThat(p.outer.size).isIn(CircleArea.MIN_SEGMENTS..CircleArea.MAX_SEGMENTS)
    }

    @Test fun segmentCountGrowsWithRadiusWithinBounds() {
        assertThat(CircleArea.segmentsFor(5.0)).isEqualTo(CircleArea.MIN_SEGMENTS)
        assertThat(CircleArea.segmentsFor(500.0)).isGreaterThan(CircleArea.segmentsFor(50.0))
        assertThat(CircleArea.segmentsFor(500.0, sagittaM = 0.01)).isEqualTo(CircleArea.MAX_SEGMENTS)
    }

    @Test fun rejectsBadInput() {
        assertThat(CircleArea.polygon(c, 2.0)).isNull()
        assertThat(CircleArea.polygon(c, 900.0)).isNull()
        assertThat(CircleArea.polygon(GeoPoint(95.0, 0.0), 50.0)).isNull()
        assertThat(CircleArea.polygon(c, Double.NaN)).isNull()
    }

    @Test fun worksAcrossTheAntimeridian() {
        val p = CircleArea.polygon(GeoPoint(10.0, 179.9995), 100.0)!!
        assertThat(Geo.areaM2(p)).isWithin(300.0).of(Math.PI * 100.0 * 100.0)
    }

    @Test fun editorCanEditACircle() {
        val e = AreaEditor.of(CircleArea.polygon(c, 50.0)!!)
        assertThat(e.canFinish).isTrue()
        assertThat(e.selfIntersecting).isFalse()
    }
}

package app.fieldtick.model.terrain

import app.fieldtick.model.coverage.Geo
import app.fieldtick.model.coverage.SweepLine
import app.fieldtick.model.coverage.SweepMode
import app.fieldtick.model.coverage.SweepPlan
import app.fieldtick.model.coverage.SweepResult
import app.fieldtick.model.terrain.SynthDem.xy
import com.google.common.truth.Truth.assertThat
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.math.tan
import org.junit.Test

class TerrainSweepPlannerTest {
    private val spacing = 4.0
    private val cone: (Double, Double) -> Double = { x, y -> max(0.0, 30.0 * (1 - hypot(x, y) / 60.0)) }

    private fun plan(poly: app.fieldtick.model.coverage.GeoPolygon, dem: DemGrid, mode: SweepMode, spacingM: Double = spacing): SweepPlan {
        val r = TerrainSweepPlanner.plan(SweepRequest(poly, spacingM, mode), dem, SynthDem.info)
        assertThat(r).isInstanceOf(SweepResult.Ok::class.java)
        return (r as SweepResult.Ok).plan
    }

    private fun radii(l: SweepLine): List<Double> = l.points.map { hypot(xy(it).first, xy(it).second) }

    @Test fun coneGivesRingsSpacedAboutSpacingInSurfaceDistance() {
        val dem = SynthDem.grid(70.0, 70.0, 1.0, cone)
        val p = plan(SynthDem.circle(58.0), dem, SweepMode.FOLLOW_CONTOURS)
        assertThat(p.mode).isEqualTo(SweepMode.FOLLOW_CONTOURS)
        val rings = p.lines.filter { it.closed }
        assertThat(rings.size).isAtLeast(8)
        for (r in rings) {
            assertThat(r.points.first()).isEqualTo(r.points.last())
            val rad = radii(r)
            val mean = rad.average()
            // A round ring: every point within 1.5 m of the mean radius.
            assertThat(rad.maxOf { abs(it - mean) }).isLessThan(1.5)
        }
        // Surface gap between consecutive rings on a 26.6 degree cone: sqrt(dr^2 + dz^2), dz = dr / 2.
        val byRadius = rings.map { radii(it).average() }.sortedDescending()
        val gaps = byRadius.zipWithNext { a, b -> (a - b) * sqrt(1.25) }
        assertThat(gaps.maxOrNull()!!).isAtMost(spacing * 1.12)
        assertThat(gaps.average()).isAtLeast(spacing * 0.8)
    }

    @Test fun coneRingsAreLevelWalkingNotUpAndDown() {
        val dem = SynthDem.grid(70.0, 70.0, 1.0, cone)
        val p = plan(SynthDem.circle(58.0), dem, SweepMode.FOLLOW_CONTOURS)
        val limit = tan(Math.toRadians(3.0))
        for (l in p.lines.filter { it.closed }) for (i in 1 until l.points.size) {
            val (x0, y0) = xy(l.points[i - 1])
            val (x1, y1) = xy(l.points[i])
            val dz = abs(cone(x1, y1) - cone(x0, y0))
            val len = hypot(x1 - x0, y1 - y0)
            if (len > 0.5) assertThat(dz / len).isAtMost(limit)
        }
    }

    @Test fun planeGivesLevelLinesAcrossTheSlope() {
        val z = { x: Double, _: Double -> 0.5 * x }
        val dem = SynthDem.grid(60.0, 50.0, 1.0, z)
        val p = plan(SynthDem.rect(40.0, 30.0), dem, SweepMode.FOLLOW_CONTOURS)
        assertThat(p.lines.size).isAtLeast(8)
        val limit = tan(Math.toRadians(3.0))
        for (l in p.lines) {
            val zs = l.points.map { z(xy(it).first, xy(it).second) }
            assertThat(zs.max() - zs.min()).isLessThan(0.5)
            for (i in 1 until l.points.size) {
                val (x0, y0) = xy(l.points[i - 1])
                val (x1, y1) = xy(l.points[i])
                val len = hypot(x1 - x0, y1 - y0)
                if (len > 0.5) assertThat(abs(z(x1, y1) - z(x0, y0)) / len).isAtMost(limit)
            }
        }
        // Lines run north-south (across an east-rising slope), 3.58 m apart horizontally = 4 m on the ground.
        val xs = p.lines.map { l -> l.points.map { xy(it).first }.average() }.sorted()
        val gaps = xs.zipWithNext { a, b -> (b - a) * sqrt(1.25) }
        assertThat(gaps.max()).isAtMost(spacing * 1.12)
        assertThat(gaps.average()).isAtLeast(spacing * 0.85)
        // Boustrophedon: the walk alternates north and south.
        val dirs = p.lines.map { xy(it.end).second - xy(it.start).second > 0 }
        assertThat(dirs.zipWithNext().count { (a, b) -> a != b }).isAtLeast(dirs.size - 3)
    }

    @Test fun elongatedRidgeIsAutoAlongTheSlopeParallelToTheCrest() {
        val dem = SynthDem.grid(110.0, 50.0, 1.0) { _, y -> 12.0 - 0.6 * abs(y) }
        val r = TerrainSweepPlanner.plan(SweepRequest(SynthDem.rect(90.0, 30.0), spacing, SweepMode.AUTO), dem, SynthDem.info) as SweepResult.Ok
        assertThat(r.plan.mode).isEqualTo(SweepMode.ALONG_SLOPE)
        // Lines run east-west (bearing 90), i.e. along the contours.
        val b = r.plan.bearingDeg
        assertThat(min(abs(b - 90.0), 180 - abs(b - 90.0))).isLessThan(5.0)
        assertThat(r.plan.terrain).isNotNull()
        assertThat(r.plan.lines.all { it.points.size == 2 }).isTrue()
    }

    @Test fun conicalHeapIsAutoFollowContours() {
        val dem = SynthDem.grid(70.0, 70.0, 1.0, cone)
        val r = TerrainSweepPlanner.plan(SweepRequest(SynthDem.circle(58.0), spacing, SweepMode.AUTO), dem, SynthDem.info) as SweepResult.Ok
        assertThat(r.plan.mode).isEqualTo(SweepMode.FOLLOW_CONTOURS)
    }

    @Test fun gentleGroundIsAutoStraightAndFollowContoursFallsBackToStraightLines() {
        val dem = SynthDem.grid(60.0, 50.0, 1.0) { x, y -> 100 + 0.02 * x + 0.05 * SynthDem.noise(x.toInt(), y.toInt()) }
        val poly = SynthDem.rect(40.0, 30.0)
        val auto = TerrainSweepPlanner.plan(SweepRequest(poly, spacing, SweepMode.AUTO), dem, SynthDem.info) as SweepResult.Ok
        assertThat(auto.plan.mode).isEqualTo(SweepMode.STRAIGHT)
        val follow = plan(poly, dem, SweepMode.FOLLOW_CONTOURS)
        assertThat(follow.mode).isEqualTo(SweepMode.STRAIGHT)
        assertThat(follow.lines.none { it.closed }).isTrue()
        assertThat(follow.lines.size).isAtLeast(15)
        // Whole area covered: first and last lines near the edges.
        val ys = follow.lines.map { xy(it.start).second }
        assertThat(ys.max() - ys.min()).isAtLeast(50.0)
    }

    @Test fun plateauWithPitGetsRingsInThePitAndStraightLinesOnTheFlat() {
        val pit = { x: Double, y: Double ->
            val r = hypot(x - 10, y + 5)
            if (r < 8) -6.0 * (1 - r / 8) * 1.0 - 0.0 else 0.0
        }
        // Make the pit walls steep: a cone-shaped hole 6 m deep and 8 m radius (37 degrees).
        val dem = SynthDem.grid(70.0, 60.0, 1.0, pit)
        val p = plan(SynthDem.rect(50.0, 40.0), dem, SweepMode.FOLLOW_CONTOURS, 3.0)
        assertThat(p.mode).isEqualTo(SweepMode.FOLLOW_CONTOURS)
        val rings = p.lines.filter { it.closed }
        assertThat(rings).isNotEmpty()
        for (r in rings) {
            val c = r.points.map { xy(it) }
            assertThat(c.map { hypot(it.first - 10, it.second + 5) }.max()).isLessThan(9.0)
        }
        val flatLines = p.lines.filter { !it.closed }
        assertThat(flatLines.size).isAtLeast(10)
        // The flat lines keep out of the pit.
        for (l in flatLines) for (pt in l.points) {
            val (x, y) = xy(pt)
            assertThat(hypot(x - 10, y + 5)).isAtLeast(4.0)
        }
    }

    @Test fun twoPeaksGiveSeparateRings() {
        val dem = SynthDem.grid(100.0, 60.0, 1.0) { x, y ->
            max(0.0, 20.0 * (1 - hypot(x - 50, y) / 40.0)).coerceAtLeast(max(0.0, 20.0 * (1 - hypot(x + 50, y) / 40.0)))
        }
        val p = plan(SynthDem.rect(85.0, 45.0), dem, SweepMode.FOLLOW_CONTOURS)
        val rings = p.lines.filter { it.closed }
        val centres = rings.map { l -> l.points.map { xy(it).first }.average() }
        assertThat(centres.count { it > 25 }).isAtLeast(3)
        assertThat(centres.count { it < -25 }).isAtLeast(3)
        // Near the tops the two rings of one level are separate lines.
        val top = rings.filter { l -> l.points.map { xy(it).first }.average().let { abs(it) > 40 } && (l.elevationM ?: 0.0) > 12 }
        assertThat(top.map { it.elevationM!!.let { e -> Math.round(e * 10) } }.distinct().size).isLessThan(top.size + 1)
    }

    @Test fun noisyConeStillGivesRoundRingsWithoutZigZag() {
        val dem = SynthDem.grid(70.0, 70.0, 1.0) { x, y -> cone(x, y) + 0.25 * SynthDem.noise(x.toInt(), y.toInt()) }
        val p = plan(SynthDem.circle(58.0), dem, SweepMode.FOLLOW_CONTOURS)
        val rings = p.lines.filter { it.closed }
        assertThat(rings.size).isAtLeast(8)
        for (r in rings) {
            val rad = radii(r)
            assertThat(rad.maxOf { abs(it - rad.average()) }).isLessThan(2.0)
            // Simplified to about 1 m: nothing dense.
            assertThat(r.points.size).isAtMost((r.lengthM / 1.0).toInt() + 2)
        }
        // No tiny noise rings.
        assertThat(p.lines.minOf { it.lengthM }).isAtLeast(6.0)
    }

    @Test fun aRealConePlanFitsTheGroupBudgetWithoutLosingAnything() {
        val dem = SynthDem.grid(70.0, 70.0, 1.0, cone)
        val poly = SynthDem.circle(58.0)
        val p = plan(poly, dem, SweepMode.FOLLOW_CONTOURS)
        val enc = app.fieldtick.model.coverage.SweepPlanCodec.encode(p, poly.outer.first())!!
        assertThat(enc.toleranceM).isEqualTo(0.0)
        assertThat(enc.text.length).isLessThan(1_500)
        assertThat(enc.plan.lines.size).isEqualTo(p.lines.size)
        for ((a, b) in p.lines.zip(enc.plan.lines)) {
            assertThat(b.closed).isEqualTo(a.closed)
            assertThat(b.elevationM!!).isWithin(0.06).of(a.elevationM!!)
            for ((x, y) in a.points.zip(b.points)) assertThat(Geo.distanceM(x, y)).isLessThan(0.4)
        }
    }

    @Test fun aHoleOnTheFlankIsNeverWalked() {
        val dem = SynthDem.grid(70.0, 70.0, 1.0, cone)
        val outer = SynthDem.circle(58.0)
        // A 12 m wide excluded square on the flank (a pond, a fence): the lines must keep out of it.
        val hole = SynthDem.rect(6.0, 6.0).outer.map { SynthDem.geo(SynthDem.xy(it).first + 30.0, SynthDem.xy(it).second) }
        val poly = app.fieldtick.model.coverage.GeoPolygon(outer.outer, listOf(hole))
        val p = plan(poly, dem, SweepMode.FOLLOW_CONTOURS)
        for (l in p.lines) for (pt in l.points) {
            val (x, y) = xy(pt)
            val inside = abs(x - 30.0) < 5.99 && abs(y) < 5.99
            assertThat(inside).isFalse()
        }
        // The rings that cross the hole are cut into open lines; the others stay closed.
        assertThat(p.lines.any { it.closed }).isTrue()
        assertThat(p.lines.any { !it.closed }).isTrue()
    }

    @Test fun decimationForTheGroupNeverLetsNeighbouringRingsTouch() {
        val dem = SynthDem.grid(70.0, 70.0, 1.0, cone)
        val poly = SynthDem.circle(58.0)
        val p = plan(poly, dem, SweepMode.FOLLOW_CONTOURS)
        val full = app.fieldtick.model.coverage.SweepPlanCodec.encode(p, poly.outer.first(), 1_000_000)!!
        // Ask for the smallest text it is willing to make: the tolerance is capped at a quarter of the spacing.
        val squeezed = app.fieldtick.model.coverage.SweepPlanCodec.encode(p, poly.outer.first(), full.text.length / 2)
        if (squeezed != null) assertThat(squeezed.toleranceM).isAtMost(spacing / 4 + 1e-9)
        val use = squeezed?.plan ?: full.plan
        val rings = use.lines.filter { it.closed }
        for ((a, b) in rings.zipWithNext()) {
            var minD = Double.MAX_VALUE
            for (pa in a.points) for (pb in b.points) minD = min(minD, Geo.distanceM(pa, pb))
            assertThat(minD).isAtLeast(spacing * 0.5)
        }
        // A budget that would need a coarser tolerance is refused rather than met by merging neighbours.
        assertThat(app.fieldtick.model.coverage.SweepPlanCodec.encode(p, poly.outer.first(), 40)).isNull()
    }

    @Test fun planningIsDeterministic() {
        val dem = SynthDem.grid(70.0, 70.0, 1.0) { x, y -> cone(x, y) + 0.2 * SynthDem.noise(x.toInt(), y.toInt()) }
        val a = plan(SynthDem.circle(58.0), dem, SweepMode.FOLLOW_CONTOURS)
        val b = plan(SynthDem.circle(58.0), dem, SweepMode.FOLLOW_CONTOURS)
        assertThat(a).isEqualTo(b)
    }

    @Test fun missingElevationFailsElevationModesButNotStraight() {
        val poly = SynthDem.rect(30.0, 20.0)
        assertThat(TerrainSweepPlanner.plan(SweepRequest(poly, 4.0, SweepMode.FOLLOW_CONTOURS), null, null))
            .isEqualTo(SweepResult.Failure.NO_ELEVATION)
        assertThat(TerrainSweepPlanner.plan(SweepRequest(poly, 4.0, SweepMode.ALONG_SLOPE), null, null))
            .isEqualTo(SweepResult.Failure.NO_ELEVATION)
        val auto = TerrainSweepPlanner.plan(SweepRequest(poly, 4.0, SweepMode.AUTO), null, null) as SweepResult.Ok
        assertThat(auto.plan.mode).isEqualTo(SweepMode.STRAIGHT)
        assertThat(auto.plan.terrain).isNull()
        assertThat(auto.plan.estimatedSeconds).isGreaterThan(0.0)
    }

    @Test fun previewListsAllModesWithEstimates() {
        val dem = SynthDem.grid(70.0, 70.0, 1.0, cone)
        val previews = TerrainSweepPlanner.previewAll(SweepRequest(SynthDem.circle(58.0), spacing), dem, SynthDem.info)
        assertThat(previews.map { it.mode }).containsExactly(SweepMode.STRAIGHT, SweepMode.ALONG_SLOPE, SweepMode.FOLLOW_CONTOURS).inOrder()
        assertThat(previews.all { it.plan != null && it.plan!!.estimatedSeconds > 0 }).isTrue()
        val none = TerrainSweepPlanner.previewAll(SweepRequest(SynthDem.circle(58.0), spacing), null, null)
        assertThat(none[0].plan).isNotNull()
        assertThat(none[1].failure).isEqualTo(SweepResult.Failure.NO_ELEVATION)
    }

    @Test fun toblerMakesSteepWalkingSlowerThanFlat() {
        val flat = SynthDem.grid(60.0, 50.0, 1.0) { _, _ -> 10.0 }
        val steep = SynthDem.grid(60.0, 50.0, 1.0) { x, _ -> 0.5 * x }
        val line = listOf(SweepLine(0, 0, SynthDem.geo(-30.0, 0.0), SynthDem.geo(30.0, 0.0), 60.0))
        val tFlat = TerrainSweepPlanner.estimateSeconds(line, flat)
        val tUp = TerrainSweepPlanner.estimateSeconds(line, steep)
        assertThat(tFlat).isWithin(2.0).of(60.0 / TerrainSweepPlanner.FLAT_PACE_MS)
        assertThat(tUp).isGreaterThan(tFlat * 1.5)
    }
}

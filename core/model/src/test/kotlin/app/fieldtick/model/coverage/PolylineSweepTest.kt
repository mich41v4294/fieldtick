package app.fieldtick.model.coverage

import app.fieldtick.geo.Geo
import app.fieldtick.model.terrain.SynthDem
import app.fieldtick.model.terrain.TerrainInfo
import app.fieldtick.model.terrain.TerrainKind
import com.google.common.truth.Truth.assertThat
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Test

/** Progress, cues, map data inputs and the group string for lines that are polylines (rings and bent contours). */
class PolylineSweepTest {
    private fun ring(r: Double, n: Int = 40, cx: Double = 0.0, cy: Double = 0.0): List<GeoPoint> {
        val pts = (0 until n).map { SynthDem.geo(cx + r * cos(2 * Math.PI * it / n), cy + r * sin(2 * Math.PI * it / n)) }
        return pts + pts.first()
    }

    private fun ringLine(i: Int, r: Double, elev: Double?) = ring(r).let { SweepLine(i, i, it, Polyline.lengthM(it), true, elev) }

    private fun lookup(vararg pts: GeoPoint): CoverageLookup {
        val cells = HashSet<Long>()
        for (p in pts) cells += CoverageGrid.cellOf(p)
        return CoverageLookup { it in cells }
    }

    @Test fun lengthAndSamplingFollowTheCorners() {
        val l = listOf(SynthDem.geo(0.0, 0.0), SynthDem.geo(30.0, 0.0), SynthDem.geo(30.0, 40.0))
        assertThat(Polyline.lengthM(l)).isWithin(0.1).of(70.0)
        val s = Polyline.sample(l, 7)
        assertThat(s).hasSize(8)
        assertThat(s[3].lat).isWithin(1e-9).of(l[0].lat) // 30 m along: the corner
        assertThat(Geo.distanceM(s[3], l[1])).isLessThan(0.2)
        assertThat(s.last()).isEqualTo(l.last())
    }

    @Test fun progressWalksTheWholeRingNotTheChord() {
        val line = ringLine(0, 20.0, 5.0)
        // Cover only the half of the ring that lies on the east side (x > 0): about half of the samples.
        val east = Polyline.sample(line.points, 100).filter { SynthDem.xy(it).first > 0 }
        val f = SweepProgress.fraction(line, lookup(*east.toTypedArray()))
        assertThat(f).isWithin(0.1).of(0.5)
        // A chord from start to end of a closed ring would be one point: it must not read as a done line.
        assertThat(f).isLessThan(SweepProgress.DONE_FRACTION)
        // Everything covered counts as done.
        val all = Polyline.sample(line.points, 400)
        assertThat(SweepProgress.fraction(line, lookup(*all.toTypedArray()))).isAtLeast(SweepProgress.DONE_FRACTION)
    }

    @Test fun nearestPointOnPolylineGivesDistanceAndSide() {
        val l = listOf(SynthDem.geo(0.0, 0.0), SynthDem.geo(0.0, 50.0), SynthDem.geo(50.0, 50.0)) // north, then east
        val f = Polyline.nearest(SynthDem.geo(3.0, 20.0), l)
        assertThat(f.distanceM).isWithin(0.1).of(3.0)
        assertThat(f.along).isWithin(0.01).of(20.0 / 100.0)
        assertThat(f.signedOffsetM).isGreaterThan(0.0) // east of a northbound line = right
        val g = Polyline.nearest(SynthDem.geo(30.0, 53.0), l)
        assertThat(g.distanceM).isWithin(0.1).of(3.0)
        assertThat(g.along).isWithin(0.01).of(80.0 / 100.0)
    }

    @Test fun ringCueSaysRingAndHowMuchHigherAndOffLineUsesTheWholeRing() {
        val lines = listOf(ringLine(0, 10.0, 5.0), ringLine(1, 14.0, 7.4), ringLine(2, 18.0, 9.0))
        val plan = SweepPlan(90.0, 4.0, lines, SweepMode.FOLLOW_CONTOURS)
        val tracker = SweepCueTracker(plan, listOf(0, 1, 2))
        val none = DoubleArray(3)
        val first = tracker.update(0, null, none)
        assertThat(first).containsExactly(SweepCue.NextLine(0, 1, 3, ring = true, deltaM = 0))
        val second = tracker.update(1000, null, doubleArrayOf(1.0, 0.0, 0.0))
        assertThat(second).containsExactly(SweepCue.NextLine(1, 2, 3, ring = true, deltaM = 2)) // 7.4 - 5.0 = 2.4 -> 2
        // On ring 1 (radius 14): standing at radius 14 on the far side is on the line, however far from the "start".
        val onRing = SynthDem.geo(-14.0, 0.0)
        assertThat(tracker.update(2000, onRing, doubleArrayOf(1.0, 0.0, 0.0))).isEmpty()
        // 8 m outside the ring for more than 4 s: off-line, even beyond where a chord would end.
        val off = SynthDem.geo(-22.0, 0.0)
        tracker.update(3000, off, doubleArrayOf(1.0, 0.0, 0.0))
        val cues = tracker.update(8000, off, doubleArrayOf(1.0, 0.0, 0.0))
        assertThat(cues.single()).isInstanceOf(SweepCue.OffLine::class.java)
        assertThat((cues.single() as SweepCue.OffLine).offsetM).isWithin(0.5).of(8.0)
    }

    @Test fun planCodecRoundTripsPolylinesRingsAndTerrain() {
        val ref = SynthDem.geo(-30.0, -30.0)
        val open = SweepLine(1, 0, listOf(SynthDem.geo(0.0, 0.0), SynthDem.geo(10.0, 4.0), SynthDem.geo(20.0, 4.0)), 20.0, false, 12.3)
        val lines = listOf(ringLine(0, 15.0, 5.0), open.copy(index = 1), SweepLine(2, 2, SynthDem.geo(0.0, 9.0), SynthDem.geo(30.0, 9.0), 30.0))
        val info = TerrainInfo("cz-dmr5g", "ČÚZK DMR 5G", 2.0, TerrainKind.NATIONAL, "CC BY 4.0")
        val plan = SweepPlan(33.3, 4.0, lines, SweepMode.FOLLOW_CONTOURS, info, 1234.0)
        val enc = SweepPlanCodec.encode(plan, ref)!!
        assertThat(enc.toleranceM).isEqualTo(0.0)
        val back = SweepPlanCodec.decode(enc.text, ref)!!
        assertThat(back).isEqualTo(enc.plan)
        assertThat(back.mode).isEqualTo(SweepMode.FOLLOW_CONTOURS)
        assertThat(back.terrain!!.sourceId).isEqualTo("cz-dmr5g")
        assertThat(back.terrain!!.resolutionM).isEqualTo(2.0)
        assertThat(back.estimatedSeconds).isEqualTo(1234.0)
        assertThat(back.lines).hasSize(3)
        assertThat(back.lines[0].closed).isTrue()
        assertThat(back.lines[0].points.first()).isEqualTo(back.lines[0].points.last())
        assertThat(back.lines[1].elevationM).isEqualTo(12.3)
        assertThat(back.lines[2].elevationM).isNull()
        for (i in lines.indices) for ((a, b) in lines[i].points.zip(back.lines[i].points)) assertThat(Geo.distanceM(a, b)).isLessThan(0.4)
        // Same text, same plan: a second phone decoding it gets identical lines.
        assertThat(SweepPlanCodec.decode(enc.text, ref)).isEqualTo(back)
        assertThat(SweepPlanCodec.decode("not base64 !!", ref)).isNull()
        assertThat(SweepPlanCodec.decode(enc.text.take(20), ref)).isNull()
    }

    @Test fun codecDecimatesToFitAndRefusesWhatCannotFit() {
        val ref = SynthDem.geo(-100.0, -100.0)
        // 30 wiggly rings of 120 points: too big at full resolution for 1000 characters.
        val lines = (0 until 30).map { i ->
            val pts = (0 until 120).map { k -> SynthDem.geo((10 + i) * cos(2 * Math.PI * k / 120) + 0.3 * sin(k * 7.0), (10 + i) * sin(2 * Math.PI * k / 120)) }
            val closed = pts + pts.first()
            SweepLine(i, i, closed, Polyline.lengthM(closed), true, i.toDouble())
        }
        val plan = SweepPlan(0.0, 4.0, lines, SweepMode.FOLLOW_CONTOURS)
        val full = SweepPlanCodec.encode(plan, ref, 100_000)!!
        val small = SweepPlanCodec.encode(plan, ref, full.text.length / 2)
        assertThat(small).isNotNull()
        assertThat(small!!.toleranceM).isGreaterThan(0.0)
        assertThat(small.text.length).isAtMost(full.text.length / 2)
        assertThat(small.plan.lines.all { it.closed && it.points.size < 120 }).isTrue()
        // Rings stay rings and keep their size within the tolerance.
        for ((a, b) in plan.lines.zip(small.plan.lines)) assertThat(Math.abs(a.lengthM - b.lengthM) / a.lengthM).isLessThan(0.1)
        assertThat(SweepPlanCodec.encode(plan, ref, 50)).isNull()
    }

    @Test fun planThatFitsTheGroupParamsBudgetForATypicalDump() {
        val ref = SynthDem.geo(-70.0, -70.0)
        val lines = (0 until 16).map { i -> ringLine(i, 6.0 + 3.6 * i, 27.0 - 1.8 * i).let { l -> l.copy(points = ring(6.0 + 3.6 * i, 17)) } }
        val plan = SweepPlan(0.0, 4.0, lines, SweepMode.FOLLOW_CONTOURS, TerrainInfo("cz-dmr5g", "ČÚZK DMR 5G", 2.0, TerrainKind.NATIONAL, ""), 2400.0)
        val enc = SweepPlanCodec.encode(plan, ref)!!
        assertThat(enc.text.length).isLessThan(SweepPlanCodec.DEFAULT_MAX_CHARS)
        assertThat(enc.toleranceM).isEqualTo(0.0)
    }
}

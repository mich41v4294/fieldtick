package app.fieldtick.ui.map

import app.fieldtick.map.SweepLineState
import app.fieldtick.model.coverage.GeoPoint
import app.fieldtick.model.coverage.GeoPolygon
import app.fieldtick.model.coverage.LocalProjection
import app.fieldtick.model.coverage.SweepPlan
import app.fieldtick.model.coverage.SweepPlanner
import app.fieldtick.model.coverage.SweepResult
import app.fieldtick.group.MemberId
import app.fieldtick.group.SweepSplit
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SweepModelTest {
    private val proj = LocalProjection(50.0, 14.0)
    private val plan: SweepPlan = (SweepPlanner.plan(
        GeoPolygon(listOf(
            proj.toGeo(LocalProjection.Pt(-50.0, -20.0)), proj.toGeo(LocalProjection.Pt(50.0, -20.0)),
            proj.toGeo(LocalProjection.Pt(50.0, 20.0)), proj.toGeo(LocalProjection.Pt(-50.0, 20.0)),
        )),
        4.0,
    ) as SweepResult.Ok).plan

    private fun id(c: Char) = MemberId(c.toString().repeat(32))
    private val a = id('a')
    private val b = id('b')

    private fun view(fractions: DoubleArray, members: List<MemberId>) = SweepModel.view(
        plan, fractions, SweepSplit.assign(plan.lines.size, members), meId = b, myColor = 1, doneColor = 2, colorOf = { 100 + it.hex.hashCode() % 10 },
    )

    @Test fun aloneEveryUnfinishedLineIsMineAndTheFirstIsNext() {
        val f = DoubleArray(plan.lines.size).also { it[0] = 1.0; it[1] = 1.0 }
        val v = SweepModel.view(plan, f, SweepSplit.assign(plan.lines.size, listOf(b)), b, 1, 2) { 9 }
        assertThat(v.next).isEqualTo(2)
        assertThat(v.states.take(3)).containsExactly(SweepLineState.DONE, SweepLineState.DONE, SweepLineState.NEXT).inOrder()
        assertThat(v.states.drop(3).all { it == SweepLineState.TODO }).isTrue()
        assertThat(v.doneMine).isEqualTo(2)
        assertThat(v.overall).isWithin(1e-9).of(0.2)
        assertThat(v.colors[0]).isEqualTo(2)
        assertThat(v.colors[2]).isEqualTo(1)
    }

    @Test fun aLaneWalkedPastItsEndIsDoneAndTheCounterAdvancesWhileThePercentageStaysHonest() {
        // Lines 0-2 walked to their ends but only 55 % / 60 % / 90 % covered (a fast pace leaves holes).
        val f = DoubleArray(plan.lines.size).also { it[0] = 0.55; it[1] = 0.6; it[2] = 0.9 }
        val before = SweepModel.view(plan, f, SweepSplit.assign(plan.lines.size, listOf(b)), b, 1, 2) { 9 }
        assertThat(before.next).isEqualTo(0)
        assertThat(before.doneMine).isEqualTo(1)
        val after = SweepModel.view(plan, f, SweepSplit.assign(plan.lines.size, listOf(b)), b, 1, 2, passed = setOf(0, 1)) { 9 }
        assertThat(after.next).isEqualTo(3)
        assertThat(after.doneMine).isEqualTo(3)
        assertThat(after.states.take(4)).containsExactly(SweepLineState.DONE, SweepLineState.DONE, SweepLineState.DONE, SweepLineState.NEXT).inOrder()
        assertThat(after.overall).isWithin(1e-9).of(before.overall)
        assertThat(after.lengthLeftMineM).isLessThan(before.lengthLeftMineM)
    }

    @Test fun inAGroupOthersLinesAreDrawnInTheirColourAndDoNotBecomeMyNext() {
        val v = view(DoubleArray(plan.lines.size), listOf(a, b))
        // Sorted ids: a has the first five lines, b the last five.
        assertThat(v.order).isEqualTo((5..9).toList())
        assertThat(v.next).isEqualTo(5)
        assertThat(v.states.take(5).all { it == SweepLineState.OTHER }).isTrue()
        assertThat(v.states[5]).isEqualTo(SweepLineState.NEXT)
        assertThat(v.colors[0]).isNotEqualTo(1)
    }

    @Test fun whenAMemberLeavesTheirLinesFallToTheRestWithoutAnyMessage() {
        val withA = view(DoubleArray(plan.lines.size), listOf(a, b))
        val alone = view(DoubleArray(plan.lines.size), listOf(b))
        assertThat(withA.order).hasSize(5)
        assertThat(alone.order).hasSize(10)
    }

    @Test fun linesWalkedByOthersCountAsDoneForMeToo() {
        val f = DoubleArray(plan.lines.size).also { for (i in 5..7) it[i] = 1.0 }
        val v = view(f, listOf(a, b))
        assertThat(v.next).isEqualTo(8)
        assertThat(v.doneMine).isEqualTo(3)
        assertThat(v.lengthLeftMineM).isWithin(1.0).of(2 * 100.0)
    }

    @Test fun theSplitIsTheSameOnEveryPhoneWhateverTheRosterOrder() {
        val c = id('c')
        val x = SweepSplit.assign(plan.lines.size, listOf(c, a, b))
        val y = SweepSplit.assign(plan.lines.size, listOf(b, c, a))
        assertThat(x).isEqualTo(y)
        assertThat(x.values.flatten().sorted()).isEqualTo(plan.lines.indices.toList())
        // Every phone derives the same line states from the same coverage, so the maps agree without any message.
        val f = DoubleArray(plan.lines.size).also { it[0] = 1.0 }
        val mine = SweepModel.view(plan, f, x, a, 1, 2) { 9 }
        val theirs = SweepModel.view(plan, f, y, a, 1, 2) { 9 }
        assertThat(mine).isEqualTo(theirs)
    }

    @Test fun ringPlansSplitByLineIndexLikeStraightOnesAndProgressUsesTheWholeRing() {
        val rings = (0 until 6).map { i ->
            val pts = (0 until 36).map { k ->
                val r = 8.0 + 4 * i
                proj.toGeo(LocalProjection.Pt(r * Math.cos(2 * Math.PI * k / 36), r * Math.sin(2 * Math.PI * k / 36)))
            }
            val closed = pts + pts.first()
            app.fieldtick.model.coverage.SweepLine(i, i, closed, app.fieldtick.model.coverage.Polyline.lengthM(closed), true, 2.0 * i)
        }
        val ringPlan = SweepPlan(0.0, 4.0, rings, app.fieldtick.model.coverage.SweepMode.FOLLOW_CONTOURS)
        // Every phone computes the same split from the line count alone: contiguous blocks in walking (ascending) order.
        val split = SweepSplit.assign(ringPlan.lines.size, listOf(b, a))
        assertThat(split.getValue(a)).isEqualTo(listOf(0, 1, 2))
        assertThat(split.getValue(b)).isEqualTo(listOf(3, 4, 5))
        assertThat(SweepSplit.assign(ringPlan.lines.size, listOf(a, b))).isEqualTo(split)
        // Half of ring 3 covered is not done; the whole ring is.
        val half = DoubleArray(6).also { it[3] = 0.5 }
        val v = SweepModel.view(ringPlan, half, split, b, 1, 2) { 9 }
        assertThat(v.next).isEqualTo(3)
        assertThat(v.states[3]).isEqualTo(SweepLineState.NEXT)
        val full = DoubleArray(6).also { it[3] = 1.0 }
        assertThat(SweepModel.view(ringPlan, full, split, b, 1, 2) { 9 }.next).isEqualTo(4)
        // Remaining walking length counts the uncovered part of a ring.
        assertThat(v.lengthLeftMineM).isWithin(1.0).of(0.5 * rings[3].lengthM + rings[4].lengthM + rings[5].lengthM)
    }
}

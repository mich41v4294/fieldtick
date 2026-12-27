package app.fieldtick.ui.map

import app.fieldtick.group.MemberId
import app.fieldtick.map.SweepLineState
import app.fieldtick.model.coverage.SweepPlan
import app.fieldtick.model.coverage.SweepProgress

/** What the map and the card show of a running sweep: derived state, no side effects. */
internal data class SweepView(
    val states: List<SweepLineState>,
    /** Argb per line index. */
    val colors: IntArray,
    /** My next line (index into the plan), null when all of mine are done. */
    val next: Int?,
    /** My lines in walking order. */
    val order: List<Int>,
    val doneMine: Int,
    /** 0..1: covered length of all lines (everybody's) over their total length. */
    val overall: Double,
    /** Walking left on my lines, metres. */
    val lengthLeftMineM: Double,
) {
    override fun equals(other: Any?): Boolean = other is SweepView && states == other.states && colors.contentEquals(other.colors) &&
        next == other.next && order == other.order && doneMine == other.doneMine && overall == other.overall && lengthLeftMineM == other.lengthLeftMineM

    override fun hashCode(): Int = states.hashCode() * 31 + next.hashCode()
}

internal object SweepModel {
    /**
     * @param assignment member id to the lines of that member (see `SweepSplit`); [meId] is mine
     * @param fractions covered fraction per line (union of everybody's coverage)
     */
    fun view(
        plan: SweepPlan,
        fractions: DoubleArray,
        assignment: Map<MemberId, List<Int>>,
        meId: MemberId,
        myColor: Int,
        doneColor: Int,
        /** Lanes the walker reached the end of: done even when the coverage stayed below the threshold. */
        passed: Set<Int> = emptySet(),
        colorOf: (MemberId) -> Int,
    ): SweepView {
        val eff = SweepProgress.withPassed(fractions, passed)
        val owner = HashMap<Int, MemberId>()
        for ((m, lines) in assignment) for (i in lines) owner[i] = m
        val order = assignment[meId].orEmpty()
        val next = SweepProgress.next(eff, order)
        val states = ArrayList<SweepLineState>(plan.lines.size)
        val colors = IntArray(plan.lines.size)
        for (l in plan.lines) {
            val done = eff.getOrElse(l.index) { 0.0 } >= SweepProgress.DONE_FRACTION
            val o = owner[l.index]
            val st = when {
                done -> SweepLineState.DONE
                o == meId || o == null -> if (l.index == next) SweepLineState.NEXT else SweepLineState.TODO
                else -> SweepLineState.OTHER
            }
            states += st
            colors[l.index] = when (st) {
                SweepLineState.DONE -> doneColor
                SweepLineState.OTHER -> colorOf(o!!)
                else -> myColor
            }
        }
        val total = plan.lines.sumOf { it.lengthM }
        val covered = plan.lines.sumOf { it.lengthM * fractions.getOrElse(it.index) { 0.0 }.coerceIn(0.0, 1.0) }
        val left = order.sumOf { i -> if (i in passed) 0.0 else plan.lines[i].lengthM * (1.0 - fractions.getOrElse(i) { 0.0 }.coerceIn(0.0, 1.0)) }
        return SweepView(
            states = states,
            colors = colors,
            next = next,
            order = order,
            doneMine = SweepProgress.doneCount(eff, order),
            overall = if (total > 0) covered / total else 0.0,
            lengthLeftMineM = left,
        )
    }
}

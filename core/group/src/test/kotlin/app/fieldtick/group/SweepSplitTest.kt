package app.fieldtick.group

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SweepSplitTest {
    private fun m(c: Char) = MemberId(c.toString().repeat(32))

    @Test fun equalSplitIsAnExactContiguousPartition() {
        val r = SweepSplit.assign(10, listOf(m('c'), m('a'), m('b')))
        assertThat(r.keys.toList()).containsExactly(m('a'), m('b'), m('c')).inOrder()
        assertThat(r.values.flatten().sorted()).isEqualTo((0 until 10).toList())
        assertThat(r.values.map { it.size }.max() - r.values.map { it.size }.min()).isAtMost(1)
        for (l in r.values) if (l.isNotEmpty()) assertThat(l).isEqualTo((l.first()..l.last()).toList())
    }

    @Test fun deterministicRegardlessOfInputOrder() {
        val a = SweepSplit.assign(17, listOf(m('a'), m('b'), m('c'), m('d')), weights = mapOf(m('a') to 2.0))
        val b = SweepSplit.assign(17, listOf(m('d'), m('c'), m('b'), m('a')), weights = mapOf(m('a') to 2.0))
        assertThat(a).isEqualTo(b)
        assertThat(a.getValue(m('a')).size).isGreaterThan(a.getValue(m('b')).size)
    }

    @Test fun claimsOverrideAndRestIsSplit() {
        val r = SweepSplit.assign(6, listOf(m('a'), m('b')), claims = mapOf(0 to m('b'), 1 to m('b'), 2 to m('b')))
        assertThat(r.getValue(m('b'))).containsAtLeast(0, 1, 2)
        assertThat(r.values.flatten().sorted()).isEqualTo((0 until 6).toList())
    }

    @Test fun edgeCases() {
        assertThat(SweepSplit.assign(5, emptyList())).isEmpty()
        assertThat(SweepSplit.assign(0, listOf(m('a')))).isEqualTo(mapOf(m('a') to emptyList<Int>()))
        assertThat(SweepSplit.assign(5, listOf(m('a'))).getValue(m('a'))).isEqualTo(listOf(0, 1, 2, 3, 4))
        // claim for an unknown member / out of range line is ignored
        assertThat(SweepSplit.assign(3, listOf(m('a')), claims = mapOf(9 to m('a'), 1 to m('f'))).getValue(m('a'))).isEqualTo(listOf(0, 1, 2))
    }
}

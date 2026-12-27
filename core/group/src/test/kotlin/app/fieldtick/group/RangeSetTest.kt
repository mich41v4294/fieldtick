package app.fieldtick.group

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.util.Random

class RangeSetTest {
    @Test fun addMergesAdjacentAndOverlapping() {
        var r = RangeSet.EMPTY
        for (i in listOf(1L, 2L, 4L, 5L, 3L, 9L)) r = r.add(i)
        assertThat(r.ranges).containsExactly(1L..5L, 9L..9L).inOrder()
        assertThat(r.add(6, 8).ranges).containsExactly(1L..9L)
        assertThat(r.contains(3)).isTrue(); assertThat(r.contains(7)).isFalse()
        assertThat(r.count).isEqualTo(6L); assertThat(r.max).isEqualTo(9L)
    }

    @Test fun minusAndUnionAgainstASetModel() {
        val rnd = Random(3)
        repeat(300) {
            val a = HashSet<Long>(); val b = HashSet<Long>()
            var ra = RangeSet.EMPTY; var rb = RangeSet.EMPTY
            repeat(rnd.nextInt(30)) { val x = 1L + rnd.nextInt(60); a += x; ra = ra.add(x) }
            repeat(rnd.nextInt(30)) { val x = 1L + rnd.nextInt(60); val y = x + rnd.nextInt(4); for (k in x..y) b += k; rb = rb.add(x, y) }
            val diff = ra.minus(rb).flatMap { it.toList() }.toSet()
            assertThat(diff).isEqualTo(a - b)
            assertThat(ra.union(rb).ranges.flatMap { it.toList() }.toSet()).isEqualTo(a + b)
            for (x in 1L..70L) assertThat(ra.contains(x)).isEqualTo(x in a)
        }
    }

    @Test fun versionVectorMissingFrom() {
        val s = StreamId("s", MemberId("11111111111111111111111111111111"))
        val a = VersionVector(); val b = VersionVector()
        for (i in 1L..10L) a.add(s, i)
        for (i in 1L..4L) b.add(s, i)
        b.add(s, 8)
        assertThat(a.missingFrom(b)).containsExactly(s to 5L..7L, s to 9L..10L)
        assertThat(b.missingFrom(a)).isEmpty()
        assertThat(a.has(s, 10)).isTrue(); assertThat(b.has(s, 5)).isFalse()
        assertThat(a.copy()).isEqualTo(a)
    }
}

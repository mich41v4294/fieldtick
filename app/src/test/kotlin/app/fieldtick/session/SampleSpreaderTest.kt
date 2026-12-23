package app.fieldtick.session

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SampleSpreaderTest {
    @Test
    fun firstBatchIsSpreadAtNominalSpacing() {
        val s = SampleSpreader.spread(3, nowElapsed = 10_000, nowWall = 1_000_000, prevElapsedMs = null)
        assertThat(s.map { it.elapsedMs }).containsExactly(9_000L, 9_500L, 10_000L).inOrder()
        assertThat(s.map { it.wallMs }).containsExactly(999_000L, 999_500L, 1_000_000L).inOrder()
    }

    @Test
    fun batchNeverReachesBackBeforeThePreviousOne() {
        // 4 records in 1 s since the previous batch: spacing shrinks to 250 ms.
        val s = SampleSpreader.spread(4, nowElapsed = 11_000, nowWall = 2_000, prevElapsedMs = 10_000)
        assertThat(s.map { it.elapsedMs }).containsExactly(10_250L, 10_500L, 10_750L, 11_000L).inOrder()
        assertThat(s.first().elapsedMs).isGreaterThan(10_000L)
    }

    @Test
    fun degenerateBatchStaysStrictlyIncreasing() {
        val s = SampleSpreader.spread(5, nowElapsed = 10_002, nowWall = 0, prevElapsedMs = 10_000)
        val t = s.map { it.elapsedMs }
        assertThat(t.first()).isGreaterThan(10_000L)
        assertThat(t.zipWithNext().all { (a, b) -> b > a }).isTrue()
    }

    @Test
    fun emptyBatch() {
        assertThat(SampleSpreader.spread(0, 1, 1, null)).isEmpty()
    }
}

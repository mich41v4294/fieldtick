package app.fieldtick.community.data

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ManualRefreshGuardTest {
    @Test fun firstRefreshPassesSecondWithinAMinuteDoesNot() {
        val g = ManualRefreshGuard()
        assertThat(g.tryAcquire("zhava", 1_000)).isTrue()
        assertThat(g.tryAcquire("zhava", 1_000 + 59_999)).isFalse()
        assertThat(g.tryAcquire("zhava", 1_000 + 60_000)).isTrue()
    }

    @Test fun sourcesAreGuardedIndependently() {
        val g = ManualRefreshGuard()
        assertThat(g.tryAcquire("a", 0)).isTrue()
        assertThat(g.tryAcquire("b", 10)).isTrue()
        assertThat(g.tryAcquire("a", 20)).isFalse()
    }

    @Test fun clockGoingBackwardsDoesNotLockTheButton() {
        val g = ManualRefreshGuard()
        assertThat(g.tryAcquire("a", 100_000)).isTrue()
        assertThat(g.tryAcquire("a", 5_000)).isTrue()
    }
}

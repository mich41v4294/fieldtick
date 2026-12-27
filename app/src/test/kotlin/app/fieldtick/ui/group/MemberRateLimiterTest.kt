package app.fieldtick.ui.group

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class MemberRateLimiterTest {
    @Test fun eachMemberGetsItsOwnBudgetPerWindow() {
        val l = MemberRateLimiter(max = 2, windowMs = 60_000)
        assertThat(l.admit("jana", 0)).isTrue()
        assertThat(l.admit("jana", 1_000)).isTrue()
        assertThat(l.admit("jana", 2_000)).isFalse()
        assertThat(l.admit("jana", 3_000)).isFalse()
        assertThat(l.overflow("jana")).isEqualTo(2)
        // another member is not affected by Jana's flood
        assertThat(l.admit("petr", 3_000)).isTrue()
        assertThat(l.overflow("petr")).isEqualTo(0)
    }

    @Test fun theWindowSlidesAndAnAdmittedEventResetsTheOverflow() {
        val l = MemberRateLimiter(max = 2, windowMs = 60_000)
        l.admit("jana", 0); l.admit("jana", 30_000)
        assertThat(l.admit("jana", 59_999)).isFalse()
        assertThat(l.overflow("jana")).isEqualTo(1)
        // the first event left the window: one slot is free again
        assertThat(l.admit("jana", 60_000)).isTrue()
        assertThat(l.overflow("jana")).isEqualTo(0)
        assertThat(l.admit("jana", 60_001)).isFalse()
        assertThat(l.admit("jana", 90_000)).isTrue()
    }

    @Test fun aSteadyFloodNeverExceedsTheBudget() {
        val l = MemberRateLimiter(max = 2, windowMs = 60_000)
        val admitted = (0 until 600).filter { l.admit("x", it * 1_000L) }.map { it * 1_000L }
        // ten minutes of one event a second: two per minute
        assertThat(admitted).hasSize(20)
        for (t in admitted) assertThat(admitted.count { it in t until t + 60_000 }).isAtMost(2)
    }
}

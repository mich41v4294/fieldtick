package app.fieldtick.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ClockTest {
    @Test fun fakeAdvancesBothReadings() {
        val c = FakeClock(wallMs = 1_000, monotonicMs = 5)
        c.advance(250)
        assertThat(c.nowMs()).isEqualTo(1_250)
        assertThat(c.elapsedMs()).isEqualTo(255)
    }

    @Test fun systemClockIsMonotonicAndPlausible() {
        val a = SystemClock.elapsedMs()
        val b = SystemClock.elapsedMs()
        assertThat(b).isAtLeast(a)
        assertThat(SystemClock.nowMs()).isGreaterThan(1_700_000_000_000L)
    }
}

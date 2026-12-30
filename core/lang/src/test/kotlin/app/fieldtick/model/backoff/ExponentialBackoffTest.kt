package app.fieldtick.model.backoff

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.random.Random

class ExponentialBackoffTest {
    @Test fun growsFromTwoSecondsToTheSixtySecondCapWithJitter() {
        val b = ExponentialBackoff(random = Random(1))
        val delays = List(12) { b.next() }
        assertThat(delays[0]).isIn(1_500L..2_500L)
        assertThat(delays[1]).isIn(3_000L..5_000L)
        assertThat(delays[2]).isIn(6_000L..10_000L)
        assertThat(delays.drop(6).all { it in 45_000L..60_000L }).isTrue() // capped, never above 60 s
        assertThat(delays.max()).isAtMost(60_000L)
        assertThat(delays.min()).isAtLeast(1_000L)
    }

    @Test fun resetStartsOver() {
        val b = ExponentialBackoff(random = Random(2))
        repeat(8) { b.next() }
        b.reset()
        assertThat(b.next()).isAtMost(2_500L)
        assertThat(b.attempts).isEqualTo(1)
    }

    @Test fun neverOverflowsAfterManyFailures() {
        val b = ExponentialBackoff(random = Random(3))
        repeat(10_000) { assertThat(b.next()).isIn(1_000L..60_000L) }
    }

    @Test fun noJitterIsExactDoubling() {
        val b = ExponentialBackoff(jitter = 0.0)
        assertThat(List(7) { b.next() }).containsExactly(2_000L, 4_000L, 8_000L, 16_000L, 32_000L, 60_000L, 60_000L).inOrder()
    }
}

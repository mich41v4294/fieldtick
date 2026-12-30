package app.fieldtick.net

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Virtual time: the pacer never reads a clock. */
class RequestPacerTest {
    @Test
    fun `reserve spaces request starts by the minimum interval`() {
        val p = RequestPacer(PacerPolicy(minIntervalMs = 100))
        assertThat(p.reserve(1_000)).isEqualTo(0)
        assertThat(p.reserve(1_000)).isEqualTo(100)
        assertThat(p.reserve(1_000)).isEqualTo(200)
        // A late arrival after the slots have passed starts at once.
        assertThat(p.reserve(5_000)).isEqualTo(0)
    }

    @Test
    fun `delayUntilStart does not claim the slot until markStarted`() {
        val p = RequestPacer(PacerPolicy(minIntervalMs = 1_000))
        assertThat(p.delayUntilStart(0)).isAtMost(0)
        p.markStarted(0)
        assertThat(p.delayUntilStart(400)).isEqualTo(600)
        assertThat(p.delayUntilStart(1_000)).isEqualTo(0)
    }

    @Test
    fun `back-off doubles per failure, is capped and cleared by success`() {
        val p = RequestPacer(PacerPolicy(minIntervalMs = 0, baseBackoffMs = 1_000, maxBackoffMs = 3_000))
        assertThat(p.onFailure(null, 0)).isEqualTo(1_000)
        assertThat(p.onFailure(null, 0)).isEqualTo(2_000)
        assertThat(p.onFailure(null, 0)).isEqualTo(3_000)
        assertThat(p.onFailure(null, 0)).isEqualTo(3_000)
        assertThat(p.consecutiveFailures).isEqualTo(4)
        assertThat(p.backoffUntilMs).isEqualTo(3_000)
        p.onSuccess()
        assertThat(p.backoffUntilMs).isEqualTo(0)
        assertThat(p.consecutiveFailures).isEqualTo(0)
    }

    @Test
    fun `community flavour takes the longer of back-off and Retry-After, capped at six times the maximum`() {
        val p = RequestPacer(PacerPolicy(baseBackoffMs = 2_000, maxBackoffMs = 10_000, retryAfter = PacerPolicy.RetryAfter.LONGER_OF))
        assertThat(p.onFailure(500, 0)).isEqualTo(2_000)
        assertThat(p.onFailure(30_000, 0)).isEqualTo(30_000)
        assertThat(p.onFailure(1_000_000, 0)).isEqualTo(60_000)
    }

    @Test
    fun `tile host flavour lets Retry-After replace the back-off, capped at the maximum`() {
        val p = RequestPacer(hostPolicy(baseBackoffMs = 2_000, maxBackoffMs = 60_000))
        assertThat(p.onFailure(500, 0)).isEqualTo(500)
        assertThat(p.onFailure(1_000_000, 0)).isEqualTo(60_000)
        assertThat(p.onFailure(null, 0)).isEqualTo(8_000)
    }

    @Test
    fun `the start is held back until the back-off ends`() {
        val p = RequestPacer(PacerPolicy(minIntervalMs = 0, baseBackoffMs = 5_000))
        p.onFailure(null, 1_000)
        assertThat(p.delayUntilStart(2_000)).isEqualTo(4_000)
        assertThat(p.reserve(2_000)).isEqualTo(4_000)
    }

    @Test
    fun `Retry-After parses seconds and http dates`() {
        assertThat(RequestPacer.parseRetryAfter("7", 0)).isEqualTo(7_000L)
        assertThat(RequestPacer.parseRetryAfter(null, 0)).isNull()
        assertThat(RequestPacer.parseRetryAfter("soon", 0)).isNull()
        val now = 1_000_000_000_000L
        val date = java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME
            .format(java.time.Instant.ofEpochMilli(now + 30_000).atZone(java.time.ZoneOffset.UTC))
        assertThat(RequestPacer.parseRetryAfter(date, now)).isIn(29_000L..30_000L)
        assertThat(RequestPacer.parseRetryAfter(date, now + 60_000)).isEqualTo(0L)
    }

    @Test
    fun `tile hosts keep a Retry-After pause when an in-flight request succeeds`() {
        val p = RequestPacer(PacerPolicy(minIntervalMs = 0, baseBackoffMs = 2_000, maxBackoffMs = 60_000, retryAfter = PacerPolicy.RetryAfter.REPLACES))
        p.onFailure(retryAfterMs = 30_000, now = 1_000)
        p.onSuccess() // a 200 that was already in flight
        assertThat(p.delayUntilStart(2_000)).isEqualTo(29_000)
    }

    @Test
    fun `community gates still lift the pause on success`() {
        val p = RequestPacer(PacerPolicy(minIntervalMs = 0, baseBackoffMs = 2_000, maxBackoffMs = 60_000, retryAfter = PacerPolicy.RetryAfter.LONGER_OF))
        p.onFailure(retryAfterMs = 30_000, now = 1_000)
        p.onSuccess()
        assertThat(p.delayUntilStart(2_000)).isAtMost(0)
    }

    @Test
    fun `backoffAfter doubles from the base and stops at the cap`() {
        val policy = PacerPolicy(baseBackoffMs = 1_000, maxBackoffMs = 32_000)
        assertThat((1..8).map { policy.backoffAfter(it) })
            .containsExactly(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 32_000L, 32_000L, 32_000L).inOrder()
        assertThat(policy.backoffAfter(0)).isEqualTo(1_000L)
    }

    @Test
    fun `a Retry-After is capped by retryAfterCapMs and wins over a shorter back-off`() {
        val p = RequestPacer(PacerPolicy(minIntervalMs = 0, baseBackoffMs = 10_000, maxBackoffMs = 60_000, retryAfterCapMs = 60_000))
        assertThat(p.onFailure(retryAfterMs = 3_600_000, now = 0)).isEqualTo(60_000)
        val q = RequestPacer(PacerPolicy(minIntervalMs = 0, baseBackoffMs = 10_000, maxBackoffMs = 60_000, retryAfterCapMs = 60_000))
        assertThat(q.onFailure(retryAfterMs = 30_000, now = 0)).isEqualTo(30_000)
        assertThat(q.backoffUntilMs).isEqualTo(30_000)
    }
}

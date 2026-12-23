package app.fieldtick.zhava.data

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.time.Instant

class PolitenessTest {
    /** Virtual time: [Politeness] reads the test scheduler clock and sleeps with the (virtual) delay. */
    private fun TestScope.politeness(minIntervalMs: Long = 1_000, maxConcurrent: Int = 2) =
        Politeness(maxConcurrent = maxConcurrent, minIntervalMs = minIntervalMs, now = { testScheduler.currentTime })

    @Test
    fun `request starts are spaced at least one second apart`() = runTest {
        val p = politeness()
        val starts = ArrayList<Long>()
        repeat(4) { p.run { starts += currentTime } }
        assertThat(starts).containsExactly(0L, 1_000L, 2_000L, 3_000L).inOrder()
    }

    @Test
    fun `no wait when requests are already far apart`() = runTest {
        val p = politeness()
        p.run { }
        delay(5_000)
        val t0 = currentTime
        p.run { assertThat(currentTime).isEqualTo(t0) }
    }

    @Test
    fun `at most two requests in flight`() = runTest {
        val p = politeness()
        var inFlight = 0
        var maxInFlight = 0
        val starts = (1..4).map { i ->
            async {
                p.run {
                    val start = currentTime
                    inFlight++
                    maxInFlight = maxOf(maxInFlight, inFlight)
                    delay(5_000)
                    inFlight--
                    i to start
                }
            }
        }.awaitAll()
        assertThat(maxInFlight).isEqualTo(2)
        assertThat(starts.map { it.second }).containsExactly(0L, 1_000L, 5_000L, 6_000L).inOrder()
    }

    @Test
    fun `back-off doubles per failure and is capped`() = runTest {
        val p = Politeness(baseBackoffMs = 2_000, maxBackoffMs = 60_000, now = { testScheduler.currentTime })
        assertThat(p.onFailure()).isEqualTo(2_000)
        assertThat(p.onFailure()).isEqualTo(4_000)
        assertThat(p.onFailure()).isEqualTo(8_000)
        assertThat(p.consecutiveFailures).isEqualTo(3)
        repeat(40) { p.onFailure() }
        assertThat(p.onFailure()).isEqualTo(60_000)
    }

    @Test
    fun `nobody starts before the back-off ends`() = runTest {
        val p = politeness(minIntervalMs = 0)
        assertThat(p.onFailure()).isEqualTo(2_000)
        assertThat(p.backoffUntilMs).isEqualTo(2_000)
        p.run { assertThat(currentTime).isEqualTo(2_000) }
        assertThat(p.onFailure()).isEqualTo(4_000)
        p.run { assertThat(currentTime).isEqualTo(6_000) }
    }

    @Test
    fun `success resets the back-off`() = runTest {
        val p = politeness(minIntervalMs = 0)
        p.onFailure()
        p.onFailure()
        p.onSuccess()
        assertThat(p.consecutiveFailures).isEqualTo(0)
        assertThat(p.backoffUntilMs).isEqualTo(0)
        p.run { assertThat(currentTime).isEqualTo(0) }
        assertThat(p.onFailure()).isEqualTo(2_000) // starts again from the base
    }

    @Test
    fun `Retry-After wins when longer than the exponential step`() = runTest {
        val p = politeness(minIntervalMs = 0)
        assertThat(p.onFailure(retryAfterMs = 30_000)).isEqualTo(30_000)
        assertThat(p.backoffUntilMs).isEqualTo(30_000)
        // Shorter Retry-After: exponential step (4 s) wins.
        assertThat(p.onFailure(retryAfterMs = 500)).isEqualTo(4_000)
        // An earlier block is never shortened.
        assertThat(p.backoffUntilMs).isEqualTo(30_000)
        p.run { assertThat(currentTime).isEqualTo(30_000) }
    }

    @Test
    fun `parseRetryAfter delta seconds`() {
        assertThat(Politeness.parseRetryAfter("120", 0)).isEqualTo(120_000)
        assertThat(Politeness.parseRetryAfter(" 0 ", 0)).isEqualTo(0)
        assertThat(Politeness.parseRetryAfter("-5", 0)).isEqualTo(0)
        assertThat(Politeness.parseRetryAfter(null, 0)).isNull()
        assertThat(Politeness.parseRetryAfter("", 0)).isNull()
        assertThat(Politeness.parseRetryAfter("soon", 0)).isNull()
    }

    @Test
    fun `parseRetryAfter HTTP date`() {
        val now = Instant.parse("2026-12-23T10:00:00Z").toEpochMilli()
        assertThat(Politeness.parseRetryAfter("Wed, 23 Dec 2026 10:00:30 GMT", now)).isEqualTo(30_000)
        assertThat(Politeness.parseRetryAfter("Wed, 23 Dec 2026 09:00:00 GMT", now)).isEqualTo(0)
    }
}

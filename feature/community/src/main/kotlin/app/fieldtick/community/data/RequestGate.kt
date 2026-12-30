package app.fieldtick.community.data

import app.fieldtick.net.PacerPolicy
import app.fieldtick.net.RequestPacer
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

/**
 * Client-side gate towards a small volunteer-run server (coroutine adapter over [RequestPacer]):
 * - at most [maxConcurrent] requests in flight;
 * - request *starts* spaced at least [minIntervalMs] apart (≤ 1 req/s sustained by default);
 * - after a 429 / 5xx / network failure, nobody may start a request before the back-off ends
 *   (exponential, honouring `Retry-After`), reset by the next success.
 *
 * [now] and [sleep] are injectable for tests (virtual time).
 */
class RequestGate(
    maxConcurrent: Int = 2,
    minIntervalMs: Long = 1_000,
    baseBackoffMs: Long = 2_000,
    maxBackoffMs: Long = 10 * 60_000,
    private val now: () -> Long = System::currentTimeMillis,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) {
    private val pacer = RequestPacer(PacerPolicy(maxConcurrent, minIntervalMs, baseBackoffMs, maxBackoffMs))
    private val permits = Semaphore(maxConcurrent)
    private val gate = Mutex()

    /** Epoch ms until which requests are held back (0 = none). */
    val backoffUntilMs: Long get() = pacer.backoffUntilMs

    val consecutiveFailures: Int get() = pacer.consecutiveFailures

    suspend fun <T> run(block: suspend () -> T): T = permits.withPermit {
        gate.withLock {
            while (true) {
                val wait = pacer.delayUntilStart(now())
                if (wait <= 0) break
                sleep(wait)
            }
            pacer.markStarted(now())
        }
        block()
    }

    /** A 2xx/304 answer: clears the back-off. */
    fun onSuccess() = pacer.onSuccess()

    /**
     * A 429/5xx answer or a network failure. [retryAfterMs] (from `Retry-After`) wins when longer.
     * @return the back-off applied, ms.
     */
    fun onFailure(retryAfterMs: Long? = null): Long = pacer.onFailure(retryAfterMs, now())

    companion object {
        /** `Retry-After`: delta-seconds or an HTTP date. */
        fun parseRetryAfter(header: String?, nowMs: Long): Long? = RequestPacer.parseRetryAfter(header, nowMs)
    }
}

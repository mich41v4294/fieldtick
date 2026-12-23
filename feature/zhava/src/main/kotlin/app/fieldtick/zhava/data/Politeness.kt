package app.fieldtick.zhava.data

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlin.math.min

/**
 * Client-side politeness towards a small volunteer-run server:
 * - at most [maxConcurrent] requests in flight;
 * - request *starts* spaced at least [minIntervalMs] apart (≤ 1 req/s sustained by default);
 * - after a 429 / 5xx / network failure, nobody may start a request before the back-off ends
 *   (exponential, honouring `Retry-After`), reset by the next success.
 *
 * [now] and [sleep] are injectable for tests (virtual time).
 */
class Politeness(
    private val maxConcurrent: Int = 2,
    private val minIntervalMs: Long = 1_000,
    private val baseBackoffMs: Long = 2_000,
    private val maxBackoffMs: Long = 10 * 60_000,
    private val now: () -> Long = System::currentTimeMillis,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) {
    private val permits = Semaphore(maxConcurrent)
    private val gate = Mutex()
    private var nextStartAt = 0L
    private var blockedUntil = 0L
    private var failures = 0

    /** Epoch ms until which requests are held back (0 = none). */
    val backoffUntilMs: Long get() = synchronized(this) { blockedUntil }

    val consecutiveFailures: Int get() = synchronized(this) { failures }

    suspend fun <T> run(block: suspend () -> T): T = permits.withPermit {
        gate.withLock {
            while (true) {
                val t = now()
                val wait = synchronized(this) { maxOf(nextStartAt, blockedUntil) } - t
                if (wait <= 0) break
                sleep(wait)
            }
            synchronized(this) { nextStartAt = now() + minIntervalMs }
        }
        block()
    }

    /** A 2xx/304 answer: clears the back-off. */
    fun onSuccess() = synchronized(this) {
        failures = 0
        blockedUntil = 0
    }

    /**
     * A 429/5xx answer or a network failure. [retryAfterMs] (from `Retry-After`) wins when longer.
     * @return the back-off applied, ms.
     */
    fun onFailure(retryAfterMs: Long? = null): Long = synchronized(this) {
        failures++
        val exp = baseBackoffMs * (1L shl min(failures - 1, 16))
        val backoff = maxOf(min(exp, maxBackoffMs), (retryAfterMs ?: 0).coerceAtMost(maxBackoffMs * 6))
        blockedUntil = maxOf(blockedUntil, now() + backoff)
        backoff
    }

    companion object {
        /** `Retry-After`: delta-seconds or an HTTP date. */
        fun parseRetryAfter(header: String?, nowMs: Long): Long? {
            val h = header?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            h.toLongOrNull()?.let { return (it * 1000).coerceAtLeast(0) }
            return runCatching {
                val t = java.time.ZonedDateTime.parse(h, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
                (t - nowMs).coerceAtLeast(0)
            }.getOrNull()
        }
    }
}

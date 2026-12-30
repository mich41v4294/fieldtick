package app.fieldtick.net

import kotlin.math.min

/** How one server is paced and backed off. Defaults are the community-server lane (the most careful one). */
data class PacerPolicy(
    /** Requests in flight to the server (enforced by the adapter that runs the calls, not by [RequestPacer]). */
    val maxConcurrent: Int = 2,
    /** Minimum gap between two request starts. */
    val minIntervalMs: Long = 1_000,
    /** First back-off after a failure; doubles per consecutive failure. */
    val baseBackoffMs: Long = 2_000,
    val maxBackoffMs: Long = 10 * 60_000,
    /**
     * How `Retry-After` combines with the exponential back-off. [RetryAfter.LONGER_OF] (community servers): the longer of
     * the two, `Retry-After` capped at six times [maxBackoffMs]. [RetryAfter.REPLACES] (tile hosts): `Retry-After`
     * replaces the exponential value, and the result is capped at [maxBackoffMs].
     */
    val retryAfter: RetryAfter = RetryAfter.LONGER_OF,
    /** Cap of a server's `Retry-After` under [RetryAfter.LONGER_OF]. */
    val retryAfterCapMs: Long = maxBackoffMs * 6,
) {
    enum class RetryAfter { LONGER_OF, REPLACES }

    /** The exponential back-off after [failures] consecutive failures (1 = [baseBackoffMs]), capped at [maxBackoffMs]. */
    fun backoffAfter(failures: Int): Long = minOf(baseBackoffMs * (1L shl (failures - 1).coerceIn(0, 16)), maxBackoffMs)
}

/**
 * The pacing state of one server, with no clock, no sleeping and no threads of its own (callers pass the time in), so it is
 * testable in virtual time. Adapters wait and cap concurrency in their own way: a coroutine gate for the community
 * clients, an OkHttp interceptor for the tile hosts.
 *
 * - request starts are at least [PacerPolicy.minIntervalMs] apart;
 * - after a failure nobody may start before the back-off ends (exponential per consecutive failure, honouring
 *   `Retry-After`); a success clears it.
 */
class RequestPacer(val policy: PacerPolicy = PacerPolicy()) {
    private var nextStartAt = 0L
    private var blockedUntil = 0L
    private var failures = 0

    /** Epoch ms until which requests are held back (0 = none). */
    val backoffUntilMs: Long get() = synchronized(this) { blockedUntil }

    val consecutiveFailures: Int get() = synchronized(this) { failures }

    /** How long a request arriving at [now] still has to wait; does not claim the slot. */
    fun delayUntilStart(now: Long): Long = synchronized(this) { maxOf(nextStartAt, blockedUntil) - now }

    /** Claims the start slot: the next start is allowed [PacerPolicy.minIntervalMs] after [now]. */
    fun markStarted(now: Long) = synchronized(this) { nextStartAt = now + policy.minIntervalMs }

    /**
     * Claims the next free slot for a request arriving at [now] and returns how long it has to wait (0 = start now). For
     * callers that sleep once and do not re-check the back-off afterwards.
     */
    fun reserve(now: Long): Long = synchronized(this) {
        val start = maxOf(now, nextStartAt, blockedUntil)
        nextStartAt = start + policy.minIntervalMs
        start - now
    }

    /** A 2xx/304 answer: clears the back-off. */
    fun onSuccess() = synchronized(this) {
        failures = 0
        // Tile hosts (REPLACES): a success that was already in flight must not lift a pause another request's
        // 429/503 just set; only the refusal counter resets, as the old tile interceptor did.
        if (policy.retryAfter == PacerPolicy.RetryAfter.LONGER_OF) blockedUntil = 0
    }

    /**
     * A refusal (429/503/5xx) or a network failure at [now]; [retryAfterMs] comes from `Retry-After`.
     * @return the back-off applied, ms.
     */
    fun onFailure(retryAfterMs: Long?, now: Long): Long = synchronized(this) {
        failures++
        val exp = policy.baseBackoffMs * (1L shl min(failures - 1, 16))
        val backoff = when (policy.retryAfter) {
            PacerPolicy.RetryAfter.LONGER_OF ->
                maxOf(min(exp, policy.maxBackoffMs), (retryAfterMs ?: 0).coerceAtMost(policy.retryAfterCapMs))
            PacerPolicy.RetryAfter.REPLACES -> min(retryAfterMs ?: exp, policy.maxBackoffMs)
        }
        blockedUntil = maxOf(blockedUntil, now + backoff)
        backoff
    }

    companion object {
        /** `Retry-After` as delta-seconds or an HTTP date; null when absent or unusable. */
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

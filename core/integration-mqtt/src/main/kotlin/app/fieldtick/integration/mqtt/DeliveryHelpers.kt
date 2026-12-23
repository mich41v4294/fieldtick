package app.fieldtick.integration.mqtt

import kotlin.math.min
import kotlin.math.pow
import kotlin.random.Random

/**
 * Exponential backoff with symmetric jitter for MQTT reconnection.
 *
 * Delay for attempt `n` (0-indexed): `min(maxMs, baseMs * 2^n) * (1 ± jitterFraction)`.
 */
class BackoffPolicy(
    private val baseMs: Long = 1_000L,
    private val maxMs: Long = 60_000L,
    private val jitterFraction: Double = 0.25,
    private val random: () -> Double = { Random.nextDouble() },
) {
    init {
        require(baseMs > 0) { "baseMs must be > 0" }
        require(maxMs >= baseMs) { "maxMs must be >= baseMs" }
        require(jitterFraction in 0.0..1.0) { "jitterFraction must be in 0..1" }
    }

    fun nextDelayMs(attempt: Int): Long {
        val safeAttempt = attempt.coerceIn(0, 20)
        val raw = min(maxMs.toDouble(), baseMs.toDouble() * 2.0.pow(safeAttempt))
        val factor = 1.0 + ((random().coerceIn(0.0, 1.0) * 2.0 - 1.0) * jitterFraction)
        return (raw * factor).toLong().coerceIn(1L, maxMs)
    }
}

/**
 * Bounded FIFO queue that drops the oldest item when full and never blocks the caller.
 * Thread-safe for concurrent producer (SurveyEngine) and consumer (MQTT publisher loop).
 */
class BoundedEventQueue<T>(private val capacity: Int) {
    init {
        require(capacity > 0) { "capacity must be > 0" }
    }

    private val lock = Any()
    private val deque = ArrayDeque<T>(capacity)
    private var droppedTotal = 0L

    /** Enqueues [item], dropping the oldest item if full. Returns `true` if an old item was dropped. */
    fun offer(item: T): Boolean = synchronized(lock) {
        val dropped = if (deque.size >= capacity) {
            deque.removeFirst()
            droppedTotal++
            true
        } else {
            false
        }
        deque.addLast(item)
        dropped
    }

    /** Removes and returns the oldest item, or `null` if empty. */
    fun poll(): T? = synchronized(lock) { deque.removeFirstOrNull() }

    /** Peeks the oldest item without removing it. */
    fun peek(): T? = synchronized(lock) { deque.firstOrNull() }

    /** Returns an item back to the front if capacity permits (used after a transient publish failure). */
    fun pushFrontIfSpace(item: T): Boolean = synchronized(lock) {
        if (deque.size >= capacity) {
            droppedTotal++
            false
        } else {
            deque.addFirst(item)
            true
        }
    }

    fun clear(): Int = synchronized(lock) {
        val n = deque.size
        deque.clear()
        n
    }

    val size: Int get() = synchronized(lock) { deque.size }
    val droppedCount: Long get() = synchronized(lock) { droppedTotal }
}

/** Simple monotonic rate limiter for non-urgent reading events. */
class EventRateLimiter(private val minIntervalMs: Long) {
    private var lastAllowedMs: Long = Long.MIN_VALUE

    @Synchronized
    fun allow(nowMs: Long): Boolean {
        if (minIntervalMs <= 0L) {
            lastAllowedMs = nowMs
            return true
        }
        if (lastAllowedMs == Long.MIN_VALUE || nowMs - lastAllowedMs >= minIntervalMs || nowMs < lastAllowedMs) {
            lastAllowedMs = nowMs
            return true
        }
        return false
    }

    @Synchronized
    fun reset() {
        lastAllowedMs = Long.MIN_VALUE
    }
}

package app.fieldtick.model.backoff

import kotlin.random.Random

/**
 * Exponential backoff with jitter, 2 s .. 60 s by default (the group transports' redial, design 3.4). Pure: the
 * caller supplies the delay clock, so a fake clock test can drive it. [next] returns how long to wait before the next attempt; [reset] after a link was
 * up long enough to be considered healthy.
 */
class ExponentialBackoff(
    private val minMs: Long = 2_000,
    private val maxMs: Long = 60_000,
    private val jitter: Double = 0.25,
    private val random: Random = Random.Default,
) {
    private var attempt = 0

    fun next(): Long {
        val base = minOf(maxMs, minMs shl minOf(attempt, 20))
        attempt++
        val spread = (base * jitter).toLong()
        val delta = if (spread > 0) random.nextLong(-spread, spread + 1) else 0L
        return (base + delta).coerceIn(minMs / 2, maxMs)
    }

    fun reset() { attempt = 0 }

    val attempts: Int get() = attempt
}

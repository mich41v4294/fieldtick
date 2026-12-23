package app.fieldtick.zhava.data

import java.util.concurrent.atomic.AtomicLong

/**
 * One mutable clock shared by [Politeness], [ZhavaApi], [ZhavaCache] and [ZhavaRepository].
 * Politeness "sleeps" by advancing it, so waits resolve instantly and never hang a test.
 */
class FakeClock(start: Long = 1_766_000_000_000L) {
    private val t = AtomicLong(start)
    fun now(): Long = t.get()
    fun advance(ms: Long) { t.addAndGet(ms) }

    fun politeness(minIntervalMs: Long = 1_000, baseBackoffMs: Long = 2_000) =
        Politeness(minIntervalMs = minIntervalMs, baseBackoffMs = baseBackoffMs, now = ::now, sleep = { advance(it) })
}

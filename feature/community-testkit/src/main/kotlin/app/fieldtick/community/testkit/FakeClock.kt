package app.fieldtick.community.testkit

import app.fieldtick.community.data.RequestGate
import java.util.concurrent.atomic.AtomicLong

/**
 * One mutable clock shared by [RequestGate], [ZhavaApi], [ResponseCache] and [ZhavaRepository].
 * RequestGate "sleeps" by advancing it, so waits resolve instantly and never hang a test.
 */
class FakeClock(start: Long = 1_766_000_000_000L) {
    private val t = AtomicLong(start)
    fun now(): Long = t.get()
    fun advance(ms: Long) { t.addAndGet(ms) }

    fun gate(minIntervalMs: Long = 1_000, baseBackoffMs: Long = 2_000) =
        RequestGate(minIntervalMs = minIntervalMs, baseBackoffMs = baseBackoffMs, now = ::now, sleep = { advance(it) })
}

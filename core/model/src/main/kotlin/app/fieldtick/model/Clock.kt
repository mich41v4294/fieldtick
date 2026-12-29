package app.fieldtick.model

/**
 * Time source for new code. [nowMs] is wall time (epoch ms UTC: display, recording, export); [elapsedMs] is
 * monotonic (ageing, timeouts) and never goes backwards when the user changes the clock. Pass it instead of
 * calling `System.currentTimeMillis()` so tests run in virtual time (`FakeClock` in the core:model test fixtures).
 */
interface Clock {
    fun nowMs(): Long
    fun elapsedMs(): Long
}

/** JVM clocks; on Android `SystemClock.elapsedRealtime` is also monotonic, `nanoTime` is the pure-JVM equivalent. */
object SystemClock : Clock {
    override fun nowMs(): Long = System.currentTimeMillis()
    override fun elapsedMs(): Long = System.nanoTime() / 1_000_000L
}

/** A [Clock] that reads [now] (a test's virtual time, a skewed clock) for both wall and elapsed time. */
fun Clock(now: () -> Long): Clock = object : Clock {
    override fun nowMs(): Long = now()
    override fun elapsedMs(): Long = now()
}

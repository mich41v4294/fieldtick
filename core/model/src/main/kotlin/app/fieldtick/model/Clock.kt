package app.fieldtick.model

/**
 * Time source for new code. [nowMs] is wall time (epoch ms UTC: display, recording, export); [elapsedMs] is
 * monotonic (ageing, timeouts) and never goes backwards when the user changes the clock. Pass it instead of
 * calling `System.currentTimeMillis()` so tests run in virtual time ([FakeClock]).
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

/** Test clock: both readings move only when told to. */
class FakeClock(var wallMs: Long = 0L, var monotonicMs: Long = 0L) : Clock {
    override fun nowMs(): Long = wallMs
    override fun elapsedMs(): Long = monotonicMs

    fun advance(ms: Long) {
        wallMs += ms
        monotonicMs += ms
    }
}

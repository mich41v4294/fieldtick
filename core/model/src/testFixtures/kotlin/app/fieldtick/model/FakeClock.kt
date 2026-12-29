package app.fieldtick.model

/** Test clock: both readings move only when told to. Safe to advance from several threads. */
class FakeClock(wallMs: Long = 0L, monotonicMs: Long = 0L) : Clock {
    @Volatile var wallMs: Long = wallMs
    @Volatile var monotonicMs: Long = monotonicMs

    override fun nowMs(): Long = wallMs
    override fun elapsedMs(): Long = monotonicMs

    @Synchronized fun advance(ms: Long) {
        wallMs += ms
        monotonicMs += ms
    }
}

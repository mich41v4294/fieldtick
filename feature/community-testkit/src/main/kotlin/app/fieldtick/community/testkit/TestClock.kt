package app.fieldtick.community.testkit

import app.fieldtick.community.data.RequestGate
import app.fieldtick.model.FakeClock

/** A [FakeClock] starting at a fixed, realistic wall time, so cache ages and back-offs are plain arithmetic. */
fun communityClock(startMs: Long = 1_766_000_000_000L): FakeClock = FakeClock(wallMs = startMs)

/** A [RequestGate] on this clock: it "sleeps" by advancing the clock, so waits resolve instantly in tests. */
fun FakeClock.gate(minIntervalMs: Long = 1_000, baseBackoffMs: Long = 2_000) =
    RequestGate(minIntervalMs = minIntervalMs, baseBackoffMs = baseBackoffMs, now = ::nowMs, sleep = { advance(it) })

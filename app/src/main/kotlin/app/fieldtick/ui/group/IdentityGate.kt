package app.fieldtick.ui.group

import android.os.Looper
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Group mode is still starting (its start-up check has not looked at the identity yet): try again in a moment. */
class GroupNotReadyException : Exception("Group mode is still starting")

/**
 * Holds identity access back until the start-up check ([app.fieldtick.data.group.GroupDataGuard.checkOnStart]) has run: the check
 * decides on "is there an identity?" and must see the state before anything creates or loads one (GROUP_MODE.md 2.6, C5).
 *
 * The main thread never waits: before the check has finished, an identity access there fails at once with
 * [GroupNotReadyException] (the group screens show their "Try again" banner; the check takes milliseconds). Background threads wait,
 * bounded by [waitMs].
 */
class IdentityGate(
    private val waitMs: Long = 10_000,
    private val onMainThread: () -> Boolean = { Looper.myLooper() == Looper.getMainLooper() },
) {
    private val latch = CountDownLatch(1)

    val isOpen: Boolean get() = latch.count == 0L

    /** The start-up check is done (whatever its result). */
    fun open() = latch.countDown()

    /**
     * Call before every identity access. A background wait that runs out also fails with [GroupNotReadyException]: going ahead
     * would load or create an identity the start-up check has not looked at yet, which is what the gate exists to prevent.
     */
    fun beforeIdentity() {
        if (isOpen) return
        if (onMainThread()) throw GroupNotReadyException()
        if (!latch.await(waitMs, TimeUnit.MILLISECONDS)) throw GroupNotReadyException()
    }
}

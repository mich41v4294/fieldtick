package app.fieldtick.android

import android.os.SystemClock
import app.fieldtick.model.Clock

/** The device clocks: [System.currentTimeMillis] and [SystemClock.elapsedRealtime] (monotonic and counting deep sleep, unlike `nanoTime`). */
object AndroidClock : Clock {
    override fun nowMs(): Long = System.currentTimeMillis()
    override fun elapsedMs(): Long = SystemClock.elapsedRealtime()
}

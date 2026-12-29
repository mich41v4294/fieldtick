package app.fieldtick.engine

import android.os.SystemClock

/**
 * Time source for the session and the engine. `elapsedMs` is monotonic (maths, ageing, watchdogs),
 * `wallMs` is epoch-ms UTC (display, recording, export). Injectable so tests run in virtual time.
 */
interface SurveyClock : app.fieldtick.model.Clock {
    override fun elapsedMs(): Long
    fun wallMs(): Long
    override fun nowMs(): Long = wallMs()
}

/** The real clocks: [SystemClock.elapsedRealtime] and [System.currentTimeMillis]. */
object SystemSurveyClock : SurveyClock {
    override fun elapsedMs(): Long = SystemClock.elapsedRealtime()
    override fun wallMs(): Long = System.currentTimeMillis()
}

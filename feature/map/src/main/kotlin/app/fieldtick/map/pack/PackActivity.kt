package app.fieldtick.map.pack

/**
 * True while an offline pack is downloading: only then are the pack's upstream hosts paced. Counted, not a flag: several
 * packs can download at once (a resumed one next to a new one), and the first to finish must not switch pacing off for
 * the others.
 */
object PackActivity {
    private val running = java.util.concurrent.atomic.AtomicInteger(0)
    val active: Boolean get() = running.get() > 0

    internal fun begin() { running.incrementAndGet() }
    internal fun end() { running.updateAndGet { (it - 1).coerceAtLeast(0) } }
}

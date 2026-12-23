package app.fieldtick.audio

/**
 * How often a crashed render loop may be restarted: at most [maxCrashes] crashes within [windowMs], with an
 * exponential backoff from [firstDelayMs] up to [maxDelayMs]. Bounded so a loop that crashes deterministically
 * doesn't spin; the window lets a long survey survive the occasional crash. Not thread-safe (render thread only).
 */
class RenderRestartBudget(
    private val maxCrashes: Int = 5,
    private val windowMs: Long = 10 * 60_000L,
    private val firstDelayMs: Long = 250L,
    private val maxDelayMs: Long = 4_000L,
) {
    private val crashes = ArrayDeque<Long>()

    /** Records a crash at [nowMs]: the delay before restarting, or null to give up. */
    fun onCrash(nowMs: Long): Long? {
        while (crashes.isNotEmpty() && nowMs - crashes.first() > windowMs) crashes.removeFirst()
        crashes.addLast(nowMs)
        if (crashes.size > maxCrashes) return null
        return (firstDelayMs shl (crashes.size - 1)).coerceAtMost(maxDelayMs)
    }
}

package app.fieldtick.community.data

/**
 * Politeness guard for the user's "Refresh" action: a manual refresh of a source is let through at most once
 * per [windowMs]. A second tap inside the window is not an error, the UI just says "Updated just now".
 * The shared [CachedLoader] repeats the same bound on the age of the cached copy, so even a restarted
 * app cannot fetch a list more than once a minute.
 */
class ManualRefreshGuard(private val windowMs: Long = CachedLoader.MIN_REFRESH_MS) {
    private val last = HashMap<String, Long>()

    /** True (and remembers [nowMs]) when [key] may refresh now; false when it refreshed less than the window ago. */
    @Synchronized
    fun tryAcquire(key: String, nowMs: Long): Boolean {
        val prev = last[key]
        if (prev != null && nowMs - prev in 0 until windowMs) return false
        last[key] = nowMs
        return true
    }
}

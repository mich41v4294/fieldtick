package app.fieldtick.engine

import app.fieldtick.model.GeoFix

/**
 * The phone's recent GNSS fixes, so readings that arrive late (a detector's replayed history after a link gap) can
 * be placed where the phone was when they were measured. Bounded by age and count; thread-safe.
 *
 * Lookup is the nearest fix within [maxDistanceMs] of the reading's time — no interpolation: between two fixes the
 * phone may have gone anywhere, and a made-up position on a radiation map is worse than none.
 */
class FixHistory(
    private val keepMs: Long = 30 * 60_000L,
    private val maxFixes: Int = 4_000,
) {
    private val fixes = ArrayDeque<GeoFix>()

    @Synchronized
    fun add(fix: GeoFix) {
        if (!fix.lat.isFinite() || !fix.lon.isFinite()) return
        val last = fixes.lastOrNull()
        if (last != null && fix.elapsedMs <= last.elapsedMs) return // out of order or repeated
        fixes.addLast(fix)
        while (fixes.size > maxFixes || (fixes.isNotEmpty() && fix.elapsedMs - fixes.first().elapsedMs > keepMs)) fixes.removeFirst()
    }

    @Synchronized
    fun clear() = fixes.clear()

    /** The fix nearest to [elapsedMs] if one lies within [maxDistanceMs] of it, else null. */
    @Synchronized
    fun nearest(elapsedMs: Long, maxDistanceMs: Long): GeoFix? {
        if (fixes.isEmpty()) return null
        // Binary search for the first fix at or after elapsedMs; the nearest is it or its predecessor.
        var lo = 0
        var hi = fixes.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (fixes[mid].elapsedMs < elapsedMs) lo = mid + 1 else hi = mid
        }
        val after = fixes.getOrNull(lo)
        val before = fixes.getOrNull(lo - 1)
        val best = listOfNotNull(before, after).minByOrNull { kotlin.math.abs(it.elapsedMs - elapsedMs) } ?: return null
        return best.takeIf { kotlin.math.abs(it.elapsedMs - elapsedMs) <= maxDistanceMs }
    }
}

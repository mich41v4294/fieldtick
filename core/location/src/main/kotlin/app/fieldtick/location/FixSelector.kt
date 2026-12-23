package app.fieldtick.location

import app.fieldtick.model.GeoFix

/**
 * Merges fixes from several providers (GPS + platform fused) into one stream without zig-zag.
 *
 * A candidate is accepted when it is strictly newer than the current fix (by `elapsedMs`) and either
 * - it is at least as accurate as the current fix *aged* by [degradeMps] per second since it was taken
 *   (you may have walked that far), plus [accuracySlackM] of slack, or
 * - the current fix is older than [staleAfterMs] (so a worse fix beats no fix).
 *
 * The ageing lets a slowly worsening GPS-only solution (e.g. under trees, 4 → 6.5 → 7 m) keep updating
 * every second, while a much worse fused/network fix still cannot replace a fresh precise GPS fix.
 *
 * Pure and not thread-safe; callers serialise access.
 */
class FixSelector(
    private val staleAfterMs: Long = 5_000,
    private val accuracySlackM: Float = 2f,
    private val degradeMps: Float = 2f,
) {
    /** The currently selected fix, or null if none accepted yet. */
    var current: GeoFix? = null
        private set

    /** Offers [candidate]; returns true (and makes it [current]) if accepted. */
    fun offer(candidate: GeoFix): Boolean {
        val cur = current
        val accept = when {
            cur == null -> true
            candidate.elapsedMs <= cur.elapsedMs -> false
            candidate.accuracyM <= cur.accuracyM + accuracySlackM +
                degradeMps * (candidate.elapsedMs - cur.elapsedMs) / 1000f -> true
            candidate.elapsedMs - cur.elapsedMs >= staleAfterMs -> true
            else -> false
        }
        if (accept) current = candidate
        return accept
    }

    /** Forgets the current fix (e.g. after the tracker restarts). */
    fun reset() {
        current = null
    }
}

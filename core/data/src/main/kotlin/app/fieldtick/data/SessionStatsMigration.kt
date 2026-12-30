package app.fieldtick.data

import android.util.Log
import app.fieldtick.data.settings.SettingsRepository

/**
 * One-time, versioned recompute of the stored session stats (distance, dose, max, count) after the stats algorithm
 * changed (v1: GPS jitter filter in `DistanceAccumulator`). The done-version is kept in the settings store under
 * [KEY]; bump [CURRENT_VERSION] whenever a later change needs sessions recorded earlier to be recomputed again.
 * Idempotent: once the stored version is current, [runIfNeeded] does nothing.
 */
internal class SessionStatsMigration(
    private val sessions: SessionRepository,
    private val settings: SettingsRepository,
) {
    /** Runs the recompute when the stored version is older than [CURRENT_VERSION]. Returns the number of sessions recomputed (0 if skipped). */
    suspend fun runIfNeeded(): Int {
        val stored = settings.getStringPref(KEY)?.toIntOrNull() ?: 0
        if (stored >= CURRENT_VERSION) return 0
        var failed = 0
        val n = sessions.recomputeAllFinishedStats { id, e ->
            failed++
            Log.w(TAG, "Stats recompute failed for session $id", e)
        }
        // Reached only when not cancelled; a persistently broken session must not re-trigger the whole run at every start.
        settings.putStringPref(KEY, CURRENT_VERSION.toString())
        Log.i(TAG, "Recomputed stats of $n sessions ($failed failed)")
        return n
    }

    companion object {
        const val KEY = "session_stats_version"
        const val CURRENT_VERSION = 1
        private const val TAG = "SessionStatsMigration"
    }
}

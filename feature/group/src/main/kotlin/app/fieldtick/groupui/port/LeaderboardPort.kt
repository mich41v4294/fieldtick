package app.fieldtick.groupui.port

import app.fieldtick.model.board.OutingArchive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/**
 * What the leaderboard screens need. `:app` implements it over the stored outing archives (the normal, backed-up database) and
 * the running group engine; the viewer's own Private finds travel in [OutingArchive.viewerPrivateFinds] and are shown on screen only.
 */
interface LeaderboardSource {
    /** Every outing this phone knows (stored archives, with running or not yet saved outings refreshed from live data), newest first. */
    fun archives(): Flow<List<OutingArchive>>

    /** Writes the current results of the outing into the backed-up archive. True when they are saved. */
    suspend fun saveResults(outingKey: String): Boolean = false

    /** The local find that [findUuid] belongs to (the viewer's own or a kept one), for "Open find". Null = not on this phone. */
    suspend fun localFindId(findUuid: String): Long? = null

    /**
     * Members' public-sharing consent as it is NOW: group key, then member key (`ArchiveKeys.member`) to the member's current flag,
     * for the groups whose roster this phone holds. Exports apply it instead of the flag saved when the outing ended (a friend may
     * have allowed or withdrawn public sharing since); a member not listed keeps the saved flag.
     */
    fun publicConsent(): Flow<Map<String, Map<String, Boolean>>> = flowOf(emptyMap())

    companion object {
        val None = object : LeaderboardSource {
            override fun archives(): Flow<List<OutingArchive>> = flowOf(emptyList())
        }
    }
}

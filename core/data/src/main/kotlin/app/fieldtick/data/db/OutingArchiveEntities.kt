package app.fieldtick.data.db

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/**
 * Outing archive (schema v17): the non-secret summary of a finished (or running) group outing, so its leaderboards can still
 * be shown after a backup and restore. Deliberately NOT a `group_*` table: those are emptied by
 * [app.fieldtick.data.group.GroupDataGuard] and never leave the device, this one is part of the normal backup.
 *
 * [json] is the codec output of [app.fieldtick.data.OutingArchiveJson]: display names, colours, shared finds and per-member totals.
 * The keys are pseudonymous hashes ([app.fieldtick.model.board.ArchiveKeys]); no group id, member id, key, event or photo is stored.
 */
@Entity(tableName = "outing_archives", indices = [Index("groupKey", "startMs")])
data class OutingArchiveRow(
    @PrimaryKey val outingKey: String,
    val groupKey: String,
    val groupName: String,
    val outingName: String,
    val startMs: Long,
    val endMs: Long?,
    val savedAtMs: Long,
    val json: String,
)

/** An archive row without its JSON ([OutingArchiveDao.heads]). */
data class OutingArchiveHead(val outingKey: String, val jsonLength: Int)

@Dao
interface OutingArchiveDao {
    @Upsert suspend fun upsert(row: OutingArchiveRow)

    /**
     * The archives without their JSON, newest first. The JSON is read in pieces ([jsonPart]): an outing whose members shared
     * thousands of finds can be several MiB, more than one cursor window (2 MiB) holds, and a single such row would otherwise make
     * every read of the table fail.
     */
    @Query("SELECT outingKey, length(json) AS jsonLength FROM outing_archives ORDER BY startMs DESC")
    fun observeHeads(): Flow<List<OutingArchiveHead>>

    @Query("SELECT outingKey, length(json) AS jsonLength FROM outing_archives ORDER BY startMs DESC")
    suspend fun heads(): List<OutingArchiveHead>

    @Query("SELECT outingKey, length(json) AS jsonLength FROM outing_archives WHERE outingKey = :key")
    suspend fun head(key: String): OutingArchiveHead?

    /** [length] characters of the JSON from character [start] (1-based, as SQLite's `substr`). */
    @Query("SELECT substr(json, :start, :length) FROM outing_archives WHERE outingKey = :key")
    suspend fun jsonPart(key: String, start: Int, length: Int): String?

    @Query("SELECT outingKey FROM outing_archives")
    suspend fun keys(): List<String>

    @Query("DELETE FROM outing_archives WHERE outingKey = :key")
    suspend fun delete(key: String)

    @Query("DELETE FROM outing_archives WHERE groupKey = :groupKey")
    suspend fun deleteGroup(groupKey: String)

    @Query("SELECT COUNT(*) FROM outing_archives")
    suspend fun count(): Int
}

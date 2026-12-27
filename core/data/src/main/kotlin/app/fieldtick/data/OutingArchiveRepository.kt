package app.fieldtick.data

import app.fieldtick.data.db.FieldTickDatabase
import app.fieldtick.data.db.OutingArchiveRow
import app.fieldtick.model.board.OutingArchive
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * Stored outing archives (see [OutingArchiveRow]). They are in the normal database, so a backup contains them and a restore brings
 * them back; the group tables themselves are never part of a backup.
 */
class OutingArchiveRepository internal constructor(db: FieldTickDatabase, private val io: CoroutineDispatcher) {
    private val dao = db.outingArchiveDao()

    /** Inserts or refreshes the archive of an outing (keyed by [OutingArchive.outingKey]). The viewer's private finds are not stored. */
    suspend fun save(a: OutingArchive) = withContext(io) {
        dao.upsert(OutingArchiveRow(a.outingKey, a.groupKey, a.groupName, a.outingName, a.startMs, a.endMs, a.savedAtMs, OutingArchiveJson.encode(a)))
    }

    fun observeAll(): Flow<List<OutingArchive>> = dao.observeAll().map { rows -> rows.mapNotNull(::decode) }

    suspend fun all(): List<OutingArchive> = withContext(io) { dao.all().mapNotNull(::decode) }
    suspend fun get(key: String): OutingArchive? = withContext(io) { dao.get(key)?.let(::decode) }
    suspend fun keys(): Set<String> = withContext(io) { dao.keys().toSet() }
    suspend fun delete(key: String) = withContext(io) { dao.delete(key) }
    suspend fun count(): Int = withContext(io) { dao.count() }

    /** A damaged row (hand-edited backup) is skipped, never fatal. */
    private fun decode(row: OutingArchiveRow): OutingArchive? = runCatching { OutingArchiveJson.decode(row.json) }.getOrNull()
}

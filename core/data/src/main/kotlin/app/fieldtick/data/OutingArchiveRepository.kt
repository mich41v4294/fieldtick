package app.fieldtick.data

import app.fieldtick.data.db.FieldTickDatabase
import app.fieldtick.data.db.OutingArchiveHead
import app.fieldtick.data.db.OutingArchiveRow
import androidx.room.withTransaction
import app.fieldtick.model.board.OutingArchive
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * Stored outing archives (see [OutingArchiveRow]). They are in the normal database, so a backup contains them and a restore brings
 * them back; the group tables themselves are never part of a backup.
 */
class OutingArchiveRepository internal constructor(private val db: FieldTickDatabase, private val io: CoroutineDispatcher) {
    private val dao = db.outingArchiveDao()

    /** Inserts or refreshes the archive of an outing (keyed by [OutingArchive.outingKey]). The viewer's private finds are not stored. */
    suspend fun save(a: OutingArchive) = withContext(io) {
        dao.upsert(OutingArchiveRow(a.outingKey, a.groupKey, a.groupName, a.outingName, a.startMs, a.endMs, a.savedAtMs, OutingArchiveJson.encode(a)))
    }

    fun observeAll(): Flow<List<OutingArchive>> = dao.observeHeads().map { readAll() }.flowOn(io)

    suspend fun all(): List<OutingArchive> = withContext(io) { readAll() }
    suspend fun get(key: String): OutingArchive? = withContext(io) { db.withTransaction { dao.head(key)?.let { read(it) } } }
    suspend fun keys(): Set<String> = withContext(io) { dao.keys().toSet() }
    suspend fun delete(key: String) = withContext(io) { dao.delete(key) }
    suspend fun count(): Int = withContext(io) { dao.count() }

    /** One read transaction, so the pieces of a JSON never come from two versions of a row. */
    private suspend fun readAll(): List<OutingArchive> = db.withTransaction { dao.heads().mapNotNull { read(it) } }

    /** A damaged row (hand-edited backup) is skipped, never fatal. */
    private suspend fun read(head: OutingArchiveHead): OutingArchive? {
        val json = StringBuilder(head.jsonLength)
        var start = 1
        while (start <= head.jsonLength) {
            val part = dao.jsonPart(head.outingKey, start, JSON_PART_CHARS) ?: return null
            if (part.isEmpty()) break
            // SQLite counts characters (code points); a name with an emoji is two UTF-16 units here
            json.append(part); start += part.codePointCount(0, part.length)
        }
        return runCatching { OutingArchiveJson.decode(json.toString()) }.getOrNull()
    }

    internal companion object {
        /** Characters per read: at most 4 bytes each in UTF-8, so a piece stays well below the 2 MiB cursor window. */
        const val JSON_PART_CHARS = 256 * 1024
    }
}

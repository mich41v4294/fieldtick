package app.fieldtick.data

import androidx.room.withTransaction
import app.fieldtick.data.db.FieldTickDatabase
import app.fieldtick.data.db.SessionSpectrumInfo
import app.fieldtick.data.db.SessionSpectrumRow
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * The spectrum along the walk: ~20 s slices of a recording ([SessionSpectrumRow]). Written by the survey engine
 * while recording and by the `.rcspg` import; read by the session detail's spectrogram and "spectrum of this stretch".
 * Rows go with their session (foreign key CASCADE) and travel in backups with the database file.
 */
class SessionSpectraRepository internal constructor(
    private val database: FieldTickDatabase,
    private val io: CoroutineDispatcher,
) {
    private val dao = database.sessionSpectrumDao()

    /** Appends a slice. Returns its id, or null when the session already holds [SessionSpectrumRow.MAX_ROWS_PER_SESSION] rows. */
    suspend fun add(row: SessionSpectrumRow): Long? = withContext(io) {
        database.withTransaction {
            if (dao.count(row.sessionId) >= SessionSpectrumRow.MAX_ROWS_PER_SESSION) null else dao.insert(row)
        }
    }

    suspend fun addAll(rows: List<SessionSpectrumRow>): Int = withContext(io) {
        if (rows.isEmpty()) return@withContext 0
        database.withTransaction {
            val sessionId = rows.first().sessionId
            val room = (SessionSpectrumRow.MAX_ROWS_PER_SESSION - dao.count(sessionId)).coerceAtLeast(0)
            dao.insertAll(rows.take(room)).size
        }
    }

    suspend fun forSession(sessionId: Long): List<SessionSpectrumRow> = withContext(io) { dao.forSession(sessionId) }

    suspend fun inRange(sessionId: Long, fromMs: Long, toMs: Long): List<SessionSpectrumRow> =
        withContext(io) { dao.inRange(sessionId, fromMs, toMs) }

    suspend fun info(sessionId: Long): List<SessionSpectrumInfo> = withContext(io) { dao.infoForSession(sessionId) }

    suspend fun count(sessionId: Long): Int = withContext(io) { dao.count(sessionId) }

    suspend fun sessionsWithSpectra(ids: List<Long>): Set<Long> = withContext(io) {
        ids.chunked(500).flatMap { dao.sessionsWithSpectra(it) }.toSet()
    }

    suspend fun sessionsOverlapping(fromMs: Long, toMs: Long) = withContext(io) { dao.sessionsOverlapping(fromMs, toMs) }

    suspend fun countInRange(sessionId: Long, fromMs: Long, toMs: Long): Int = withContext(io) { dao.countInRange(sessionId, fromMs, toMs) }

    suspend fun lastEnd(sessionId: Long): Long? = withContext(io) { dao.lastEnd(sessionId) }

    suspend fun deleteForSession(sessionId: Long): Int = withContext(io) { dao.deleteForSession(sessionId) }
}

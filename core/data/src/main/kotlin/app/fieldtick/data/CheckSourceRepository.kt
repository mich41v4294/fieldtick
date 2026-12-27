package app.fieldtick.data

import app.fieldtick.data.db.CheckRunRecord
import app.fieldtick.data.db.CheckSourceRecord
import app.fieldtick.data.db.FieldTickDatabase
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

/**
 * The check-source log: the sources the user checks detectors with and every finished run. Part of the database,
 * so backups and restores carry it. Statistics (reference, drift) are computed from the runs, never stored.
 */
class CheckSourceRepository internal constructor(
    db: FieldTickDatabase,
    private val io: CoroutineDispatcher,
    private val nowWallMs: () -> Long = System::currentTimeMillis,
) {
    private val dao = db.checkSourceDao()

    fun observeSources(): Flow<List<CheckSourceRecord>> = dao.observeSources()

    suspend fun sources(): List<CheckSourceRecord> = withContext(io) { dao.sources() }

    suspend fun source(id: Long): CheckSourceRecord? = withContext(io) { dao.getSource(id) }

    /** Adds a source; a blank [name] is refused (null). A half-life that is not a positive number is dropped. */
    suspend fun addSource(name: String, note: String = "", halfLifeDays: Double? = null): Long? = withContext(io) {
        val n = name.trim()
        if (n.isEmpty()) return@withContext null
        dao.insertSource(CheckSourceRecord(name = n, note = note.trim(), halfLifeDays = halfLifeDays.positiveOrNull(), createdAtWallMs = nowWallMs()))
    }

    /** Edits name, note and half-life. Changing the half-life re-evaluates the whole history on the next view. */
    suspend fun updateSource(id: Long, name: String, note: String, halfLifeDays: Double?): Boolean = withContext(io) {
        val old = dao.getSource(id) ?: return@withContext false
        val n = name.trim()
        if (n.isEmpty()) return@withContext false
        dao.updateSource(old.copy(name = n, note = note.trim(), halfLifeDays = halfLifeDays.positiveOrNull()))
        true
    }

    /** Deletes a source and all its runs. */
    suspend fun deleteSource(id: Long): Boolean = withContext(io) { dao.deleteSource(id) > 0 }

    /** Stores a finished run (the id is assigned here). */
    suspend fun saveRun(run: CheckRunRecord): Long = withContext(io) { dao.insertRun(run.copy(id = 0)) }

    suspend fun deleteRun(id: Long): Boolean = withContext(io) { dao.deleteRun(id) > 0 }

    fun observeRuns(sourceId: Long): Flow<List<CheckRunRecord>> = dao.observeRunsOfSource(sourceId)

    suspend fun runs(sourceId: Long): List<CheckRunRecord> = withContext(io) { dao.runsOfSource(sourceId) }

    suspend fun allRuns(): List<CheckRunRecord> = withContext(io) { dao.allRuns() }

    fun observeAllRuns(): Flow<List<CheckRunRecord>> = dao.observeAllRuns()

    /** Newest run of any source on any detector (reminder), or null when there is none. */
    suspend fun newestRunWallMs(): Long? = withContext(io) { dao.newestRunWallMs() }

    suspend fun hasSources(): Boolean = withContext(io) { dao.sourceCount() > 0 }

    /**
     * The newest background counted on this detector (by any source) that is at most [maxAgeMs] old, for "reuse the
     * background of N minutes ago"; null when there is none or it is older.
     */
    suspend fun recentBackground(driver: String, key: String, simulated: Boolean, maxAgeMs: Long): CheckRunRecord? = withContext(io) {
        dao.latestBackgroundRun(driver, key, simulated)?.takeIf { nowWallMs() - it.backgroundWallMs in 0..maxAgeMs }
    }

    private fun Double?.positiveOrNull(): Double? = this?.takeIf { it.isFinite() && it > 0.0 }
}

package app.fieldtick.data

import androidx.room.withTransaction
import app.fieldtick.data.db.FieldTickDatabase
import app.fieldtick.data.db.SpectrumSnapshot
import app.fieldtick.data.db.SpectrumSummary
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

/** Stored spectra (counts compressed in the DB). */
class SpectrumRepository internal constructor(
    private val db: FieldTickDatabase,
    private val io: CoroutineDispatcher,
) {
    private val dao = db.spectrumDao()

    /**
     * Saves a spectrum; links it to its find (if [SpectrumSnapshot.findId] set and [linkToFind]). A blank
     * [SpectrumSnapshot.deviceKey] is stored as the serial (DAO safety net).
     */
    suspend fun save(s: SpectrumSnapshot, linkToFind: Boolean = true): Long = withContext(io) {
        db.withTransaction {
            val id = dao.insert(s.copy(id = 0))
            if (linkToFind && s.findId != null) db.findDao().linkSpectrum(s.findId, id)
            id
        }
    }

    suspend fun get(id: Long): SpectrumSnapshot? = withContext(io) { dao.get(id) }
    fun observeList(): Flow<List<SpectrumSummary>> = dao.observeSummaries()
    fun observeForFind(findId: Long): Flow<List<SpectrumSummary>> = dao.observeSummariesForFind(findId)

    /**
     * Most recent background spectrum, optionally for one detector, identified by its **storage key**
     * ([SpectrumSnapshot.deviceKey]: the bare serial for RadiaCode/simulator, `"$driverId:$serial"` otherwise).
     */
    suspend fun latestBackground(deviceKey: String? = null): SpectrumSnapshot? = withContext(io) { dao.latestBackground(deviceKey) }

    /**
     * Makes spectrum [id] the only background of its detector (all spectra with the same
     * [SpectrumSnapshot.deviceKey]). Only the flag column is written. False if [id] does not exist.
     */
    suspend fun setOnlyBackground(id: Long): Boolean = withContext(io) { dao.setOnlyBackground(id) > 0 }

    suspend fun rename(id: Long, name: String, note: String) = withContext(io) { dao.rename(id, name, note) }

    /** Deletes a spectrum and clears any find link to it. */
    suspend fun delete(id: Long): Boolean = withContext(io) {
        db.withTransaction {
            db.findDao().unlinkSpectrum(id)
            dao.delete(id) > 0
        }
    }
}

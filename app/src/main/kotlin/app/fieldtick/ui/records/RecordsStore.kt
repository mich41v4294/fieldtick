package app.fieldtick.ui.records

import androidx.room.withTransaction
import app.fieldtick.data.FieldTickData
import app.fieldtick.data.FindSort
import app.fieldtick.data.RockSort
import app.fieldtick.data.db.ChartPoint
import app.fieldtick.data.db.FieldTickDatabase
import app.fieldtick.data.db.FindWithRock
import app.fieldtick.data.db.RockMeasurement
import app.fieldtick.data.db.SamplePoint
import app.fieldtick.data.db.Session
import app.fieldtick.data.db.SessionEvent
import app.fieldtick.data.db.SessionSummary
import app.fieldtick.data.db.SpectrumSnapshot
import app.fieldtick.data.db.SpectrumSummary
import app.fieldtick.model.AppSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Everything the records screens read and write, as one narrow port. Production: [FieldTickRecordsStore]
 * over `AppGraph.data`; tests: an in-memory fake (the `:core:data` repositories have internal constructors).
 */
interface RecordsStore {
    // ---- settings -------------------------------------------------------------------------------
    val settings: Flow<AppSettings>
    suspend fun updateSettings(transform: (AppSettings) -> AppSettings)

    // ---- sessions -------------------------------------------------------------------------------
    fun observeSessions(): Flow<List<SessionSummary>>
    fun observeSession(id: Long): Flow<Session?>
    fun observeEvents(sessionId: Long): Flow<List<SessionEvent>>
    fun observeSessionFinds(sessionId: Long): Flow<List<FindWithRock>>
    suspend fun samples(sessionId: Long): List<SamplePoint>
    suspend fun chart(sessionId: Long, fromMs: Long, toMs: Long, maxPoints: Int): List<ChartPoint>
    suspend fun renameSession(id: Long, name: String, note: String)
    suspend fun setSessionPrivate(id: Long, isPrivate: Boolean)

    /** False when refused (the session is recording). */
    suspend fun deleteSession(id: Long, deleteFinds: Boolean): Boolean

    // ---- finds ----------------------------------------------------------------------------------
    fun observeFinds(sort: FindSort): Flow<List<FindWithRock>>
    fun observeFind(id: Long): Flow<FindWithRock?>
    suspend fun renameFind(id: Long, name: String, note: String)
    suspend fun setFindPrivate(id: Long, isPrivate: Boolean)
    suspend fun markFindShared(id: Long)
    suspend fun addPhoto(findId: Long, photo: File): Boolean
    suspend fun removePhoto(findId: Long, photoName: String): Boolean
    suspend fun deleteFind(id: Long): Boolean

    // ---- rocks ----------------------------------------------------------------------------------
    fun observeRocks(sort: RockSort, onlySettled: Boolean): Flow<List<RockMeasurement>>
    fun observeRocksForFind(findId: Long): Flow<List<RockMeasurement>>

    // ---- spectra --------------------------------------------------------------------------------
    fun observeSpectra(): Flow<List<SpectrumSummary>>
    suspend fun spectrum(id: Long): SpectrumSnapshot?
    suspend fun latestBackground(deviceSerial: String?): SpectrumSnapshot?
    suspend fun saveSpectrum(s: SpectrumSnapshot): Long
    suspend fun renameSpectrum(id: Long, name: String, note: String)
    suspend fun deleteSpectrum(id: Long): Boolean

    /** Makes [id] the background spectrum of its detector (clears the flag on that detector's other spectra). */
    suspend fun setBackgroundSpectrum(id: Long): Boolean
}

/** [RecordsStore] over the process-wide [FieldTickData]. */
class FieldTickRecordsStore(private val data: FieldTickData) : RecordsStore {
    override val settings: Flow<AppSettings> get() = data.settings.settings
    override suspend fun updateSettings(transform: (AppSettings) -> AppSettings) { data.settings.update(transform) }

    override fun observeSessions() = data.sessions.observeSessions()
    override fun observeSession(id: Long) = data.sessions.observeSession(id)
    override fun observeEvents(sessionId: Long) = data.sessions.observeEvents(sessionId)
    override fun observeSessionFinds(sessionId: Long) = data.finds.observeSessionFinds(sessionId)
    override suspend fun samples(sessionId: Long) = data.sessions.samples(sessionId)
    override suspend fun chart(sessionId: Long, fromMs: Long, toMs: Long, maxPoints: Int) =
        data.sessions.chart(sessionId, fromMs, toMs, maxPoints)
    override suspend fun renameSession(id: Long, name: String, note: String) = data.sessions.rename(id, name, note)
    override suspend fun setSessionPrivate(id: Long, isPrivate: Boolean) = data.sessions.setPrivate(id, isPrivate)
    override suspend fun deleteSession(id: Long, deleteFinds: Boolean) = data.sessions.delete(id, deleteFinds)

    override fun observeFinds(sort: FindSort) = data.finds.observeFinds(sort)
    override fun observeFind(id: Long) = data.finds.observeFind(id)
    override suspend fun renameFind(id: Long, name: String, note: String) { data.finds.rename(id, name, note) }
    override suspend fun setFindPrivate(id: Long, isPrivate: Boolean) { data.finds.setPrivate(id, isPrivate) }
    override suspend fun markFindShared(id: Long) { data.finds.markShared(id) }
    override suspend fun addPhoto(findId: Long, photo: File) = data.finds.addPhoto(findId, photo)
    override suspend fun removePhoto(findId: Long, photoName: String) = data.finds.removePhoto(findId, photoName)
    override suspend fun deleteFind(id: Long) = data.finds.delete(id)

    override fun observeRocks(sort: RockSort, onlySettled: Boolean) = data.rocks.observeRanking(sort, onlySettled)
    override fun observeRocksForFind(findId: Long) = data.rocks.observeForFind(findId)

    override fun observeSpectra() = data.spectra.observeList()
    override suspend fun spectrum(id: Long) = data.spectra.get(id)
    override suspend fun latestBackground(deviceSerial: String?) = data.spectra.latestBackground(deviceSerial)
    override suspend fun saveSpectrum(s: SpectrumSnapshot) = data.spectra.save(s)
    override suspend fun renameSpectrum(id: Long, name: String, note: String) = data.spectra.rename(id, name, note)
    override suspend fun deleteSpectrum(id: Long) = data.spectra.delete(id)

    // SpectrumRepository has no API for this. One UPDATE flips only the flag column (a full-row @Update would
    // rewrite every counts BLOB); Room's invalidation triggers still refresh the observing flows.
    override suspend fun setBackgroundSpectrum(id: Long): Boolean = setBackgroundFlag(data.database, id)
}

/**
 * Makes spectrum [id] the only background of its detector. One UPDATE flips just the flag column (a full-row
 * `@Update` would rewrite every counts BLOB); Room's invalidation triggers refresh the observing flows.
 */
internal suspend fun setBackgroundFlag(db: FieldTickDatabase, id: Long): Boolean = withContext(Dispatchers.IO) {
    db.withTransaction {
        val target = db.spectrumDao().get(id) ?: return@withTransaction false
        db.openHelper.writableDatabase.execSQL(
            "UPDATE spectra SET isBackground = CASE WHEN id = ? THEN 1 ELSE 0 END " +
                "WHERE deviceSerial = ? AND (isBackground = 1 OR id = ?)",
            arrayOf<Any>(id, target.deviceSerial, id),
        )
        true
    }
}

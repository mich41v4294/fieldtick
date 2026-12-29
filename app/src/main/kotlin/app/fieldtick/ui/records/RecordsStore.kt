package app.fieldtick.ui.records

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
import app.fieldtick.data.db.VoiceNote
import app.fieldtick.model.AppSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File

/** A find together with its current session, including when the session-list projection is stale. */
data class FindWithSession(
    val find: FindWithRock,
    val session: Session?,
)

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

    /**
     * Resolves sessions from their own rows rather than assuming the sessions-list projection contains
     * every find's session. This keeps imported/legacy finds and detail/leaderboard metadata consistent.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeFindsWithSessions(sort: FindSort): Flow<List<FindWithSession>> =
        observeFinds(sort).flatMapLatest { finds ->
            if (finds.isEmpty()) return@flatMapLatest flowOf(emptyList())
            val sessions: List<Flow<Pair<FindWithRock, Session?>>> = finds.map { item ->
                val sessionId = item.find.sessionId
                if (sessionId == null) flowOf(item to null)
                else observeSession(sessionId).map { session -> item to session }
            }
            combine(sessions) { values ->
                values.map { (find, session) -> FindWithSession(find, session) }
            }
        }

    fun observeFind(id: Long): Flow<FindWithRock?>

    /** Id of the find with this UUID (QR label scan / deep link), or null when it is not on this phone. */
    suspend fun findIdForUuid(uuid: String): Long? = observeFinds(FindSort.NEWEST).first().firstOrNull { it.find.uuid.equals(uuid, ignoreCase = true) }?.find?.id

    /** Database id to UUID of every find (typed label ID lookup). */
    suspend fun findUuids(): Map<Long, String> = observeFinds(FindSort.NEWEST).first().associate { it.find.id to it.find.uuid }
    suspend fun renameFind(id: Long, name: String, note: String)
    suspend fun setFindPrivate(id: Long, isPrivate: Boolean)
    /** Sets Private / Group / Public on every find in [ids]. */
    suspend fun setFindVisibility(ids: Collection<Long>, visibility: app.fieldtick.data.db.FindVisibility)

    /**
     * Sets the level on every find in [ids], but only [shareIds] count as the user's explicit choice for group mode (the others
     * change here, and in the group only where they were shared already). "Only new" of the bulk-share confirmation.
     */
    suspend fun setFindVisibility(ids: Collection<Long>, visibility: app.fieldtick.data.db.FindVisibility, shareIds: Collection<Long>) =
        setFindVisibility(ids, visibility)

    /** Of [ids], the finds from before the running group outing that a Group / Public choice would newly send to it. */
    suspend fun findsFromBeforeOuting(ids: Collection<Long>): List<Long> = emptyList()
    suspend fun markFindShared(id: Long)
    suspend fun addPhoto(findId: Long, photo: File): Boolean
    suspend fun removePhoto(findId: Long, photoName: String): Boolean
    suspend fun deleteFind(id: Long): Boolean

    // ---- voice notes ----------------------------------------------------------------------------
    fun observeVoiceNotes(findId: Long): Flow<List<VoiceNote>> = flowOf(emptyList())
    suspend fun voiceNotes(findId: Long): List<VoiceNote> = emptyList()
    /** Attaches a finished recording (made with `FileStore.newVoiceNoteFile`); null when the find is gone. */
    suspend fun addVoiceNote(findId: Long, audio: File, durationMs: Long): VoiceNote? = null
    suspend fun renameVoiceNote(id: Long, label: String): Boolean = false
    suspend fun deleteVoiceNote(id: Long): Boolean = false

    // ---- saved survey areas (shared along with trips) -------------------------------------------------
    /** The saved survey areas as trip-file areas (rings open); empty by default for lightweight fakes. */
    suspend fun surveyAreas(): List<app.fieldtick.export.TripArea> = emptyList()

    // ---- rocks ----------------------------------------------------------------------------------
    fun observeRocks(sort: RockSort, onlySettled: Boolean): Flow<List<RockMeasurement>>
    fun observeRocksForFind(findId: Long): Flow<List<RockMeasurement>>

    // ---- spectra --------------------------------------------------------------------------------
    fun observeSpectra(): Flow<List<SpectrumSummary>>
    suspend fun spectrum(id: Long): SpectrumSnapshot?
    /** The latest background spectrum of the detector with storage key [deviceKey]. */
    suspend fun latestBackground(deviceKey: String?): SpectrumSnapshot?
    suspend fun saveSpectrum(s: SpectrumSnapshot): Long
    suspend fun renameSpectrum(id: Long, name: String, note: String)
    suspend fun deleteSpectrum(id: Long): Boolean

    /** Makes [id] the background spectrum of its detector (clears the flag on that detector's other spectra). */
    suspend fun setBackgroundSpectrum(id: Long): Boolean
    // ---- spectrum along the walk ----------------------------------------------------------------
    /** The slices of the detector's spectrum recorded along the session, oldest first (empty when it recorded none). */
    suspend fun sessionSpectra(sessionId: Long): List<app.fieldtick.data.db.SessionSpectrumRow> = emptyList()
}

/** [RecordsStore] over the process-wide [FieldTickData]. */
class FieldTickRecordsStore(
    private val data: FieldTickData,
    /** Forwards edits and deletes of finds to the group; null in tests. */
    private val groupSync: app.fieldtick.ui.group.GroupFindSync? = null,
) : RecordsStore {
    override val settings: Flow<AppSettings> get() = data.settings.settings
    override suspend fun updateSettings(transform: (AppSettings) -> AppSettings) { data.settings.update(transform) }

    override fun observeSessions() = data.sessions.observeSessions()
    override fun observeSession(id: Long) = data.sessions.observeSession(id)
    /** Without the detector dose-counter readings (`device_dose`): bookkeeping for the dose log, not timeline events. */
    override fun observeEvents(sessionId: Long) = data.sessions.observeEvents(sessionId).map { l -> l.filterNot { it.kind == app.fieldtick.data.doselog.DoseMath.DEVICE_DOSE_EVENT } }
    override fun observeSessionFinds(sessionId: Long) = data.finds.observeSessionFinds(sessionId)
    override suspend fun samples(sessionId: Long) = data.sessions.samples(sessionId)
    override suspend fun chart(sessionId: Long, fromMs: Long, toMs: Long, maxPoints: Int) =
        data.sessions.chart(sessionId, fromMs, toMs, maxPoints)
    override suspend fun renameSession(id: Long, name: String, note: String) = data.sessions.rename(id, name, note)
    override suspend fun setSessionPrivate(id: Long, isPrivate: Boolean) = data.sessions.setPrivate(id, isPrivate)
    override suspend fun deleteSession(id: Long, deleteFinds: Boolean): Boolean {
        // The finds that go with the walk are withdrawn from the group too.
        val uuids = if (deleteFinds && groupSync != null) data.finds.observeSessionFinds(id).first().map { it.find.uuid } else emptyList()
        return data.sessions.delete(id, deleteFinds).also { if (it) uuids.forEach { u -> groupSync?.deleted(u) } }
    }

    override fun observeFinds(sort: FindSort) = data.finds.observeFinds(sort)
    override fun observeFind(id: Long) = data.finds.observeFind(id)
    override suspend fun findIdForUuid(uuid: String) = data.finds.idForUuid(uuid)
    override suspend fun renameFind(id: Long, name: String, note: String) { data.finds.rename(id, name, note); groupSync?.changed(id) }
    override suspend fun setFindPrivate(id: Long, isPrivate: Boolean) { data.finds.setPrivate(id, isPrivate); groupSync?.changed(id, visibilityChosen = true) }
    override suspend fun setFindVisibility(ids: Collection<Long>, visibility: app.fieldtick.data.db.FindVisibility) {
        data.finds.setVisibility(ids, visibility)
        // An explicit level: Group / Public share the find with the outing even when automatic sharing is off (section 15).
        groupSync?.changed(ids, visibilityChosen = true)
    }
    override suspend fun setFindVisibility(ids: Collection<Long>, visibility: app.fieldtick.data.db.FindVisibility, shareIds: Collection<Long>) {
        data.finds.setVisibility(ids, visibility)
        val chosen = shareIds.toSet()
        groupSync?.changed(ids.filter { it in chosen }, visibilityChosen = true)
        groupSync?.changed(ids.filter { it !in chosen }, visibilityChosen = false)
    }
    override suspend fun findsFromBeforeOuting(ids: Collection<Long>): List<Long> = groupSync?.findsFromBeforeOuting(ids).orEmpty()
    override suspend fun markFindShared(id: Long) { data.finds.markShared(id) }
    override suspend fun addPhoto(findId: Long, photo: File) = data.finds.addPhoto(findId, photo).also { if (it) groupSync?.changed(findId) }
    override suspend fun removePhoto(findId: Long, photoName: String) = data.finds.removePhoto(findId, photoName).also { if (it) groupSync?.changed(findId) }
    override suspend fun deleteFind(id: Long): Boolean {
        val uuid = data.finds.get(id)?.uuid
        return data.finds.delete(id).also { if (it && uuid != null) groupSync?.deleted(uuid) }
    }

    override fun observeVoiceNotes(findId: Long) = data.voiceNotes.observe(findId)
    override suspend fun voiceNotes(findId: Long) = data.voiceNotes.list(findId)
    override suspend fun surveyAreas(): List<app.fieldtick.export.TripArea> = data.coverage.areas().mapNotNull { a ->
        val polygon = app.fieldtick.model.coverage.PolygonCodec.decode(a.polygon) ?: return@mapNotNull null
        fun ring(r: List<app.fieldtick.model.coverage.GeoPoint>) =
            (if (r.size >= 2 && r.first() == r.last()) r.dropLast(1) else r).map { app.fieldtick.export.TripPoint(it.lat, it.lon) }
        app.fieldtick.export.TripArea(a.name, ring(polygon.outer), polygon.holes.map(::ring), circle = a.circleRadiusM != null)
    }
    override suspend fun addVoiceNote(findId: Long, audio: File, durationMs: Long) = data.voiceNotes.add(findId, audio, durationMs)
    override suspend fun renameVoiceNote(id: Long, label: String) = data.voiceNotes.rename(id, label)
    override suspend fun deleteVoiceNote(id: Long) = data.voiceNotes.delete(id)

    override fun observeRocks(sort: RockSort, onlySettled: Boolean) = data.rocks.observeRanking(sort, onlySettled)
    override fun observeRocksForFind(findId: Long) = data.rocks.observeForFind(findId)

    override fun observeSpectra() = data.spectra.observeList()
    override suspend fun sessionSpectra(sessionId: Long) = data.sessionSpectra.forSession(sessionId)
    override suspend fun spectrum(id: Long) = data.spectra.get(id)
    override suspend fun latestBackground(deviceKey: String?) = data.spectra.latestBackground(deviceKey)
    override suspend fun saveSpectrum(s: SpectrumSnapshot) = data.spectra.save(s)
    override suspend fun renameSpectrum(id: Long, name: String, note: String) = data.spectra.rename(id, name, note)
    override suspend fun deleteSpectrum(id: Long) = data.spectra.delete(id)

    // One UPDATE flips only the flag column, scoped to the spectrum's detector (storage key).
    override suspend fun setBackgroundSpectrum(id: Long): Boolean = data.spectra.setOnlyBackground(id)
}

/** The per-detector key of a stored spectrum (rows written before the driver layer: the serial). */
internal val SpectrumSnapshot.keyOrSerial: String get() = deviceKey.ifBlank { deviceSerial }
internal val app.fieldtick.data.db.SpectrumSummary.keyOrSerial: String get() = deviceKey.ifBlank { deviceSerial }

/** Makes spectrum [id] the only background of its detector (same storage key); false when it doesn't exist. */
internal suspend fun setBackgroundFlag(db: FieldTickDatabase, id: Long): Boolean = withContext(Dispatchers.IO) {
    db.spectrumDao().setOnlyBackground(id) > 0
}

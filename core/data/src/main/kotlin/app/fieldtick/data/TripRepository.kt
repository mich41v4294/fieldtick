package app.fieldtick.data

import androidx.room.withTransaction
import app.fieldtick.data.db.EventKinds
import app.fieldtick.data.db.FieldTickDatabase
import app.fieldtick.data.db.Find
import app.fieldtick.data.db.toRow
import app.fieldtick.model.SamplePoint
import app.fieldtick.data.db.Session
import app.fieldtick.data.db.SessionEvent
import app.fieldtick.data.db.SpectrumSnapshot
import app.fieldtick.data.db.UuidId
import app.fieldtick.data.db.VoiceNote
import app.fieldtick.model.AlarmLevel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Conventions shared by the trip importer and the map's layer list. */
object SharedTrips {
    /**
     * `custom_map_layers.sourceLabel` prefix of a trip imported "view only". The map lists such layers under
     * "Shared trips"; the rest of the label is the trip UUID (also the layer's dedupe key, `contentHash`).
     */
    const val LAYER_SOURCE_PREFIX = "fieldtick-trip:"

    fun layerHash(tripUuid: String) = LAYER_SOURCE_PREFIX + tripUuid
    fun isTripLayer(sourceLabel: String) = sourceLabel.startsWith(LAYER_SOURCE_PREFIX)
}

/** A session of a trip file, already mapped to its entity (origin fields set by the caller) and samples. */
class TripSessionData(val session: Session, val samples: List<SamplePoint>)

/** A find plus the trip-file UUIDs it refers to (resolved to row ids on import). */
class TripFindData(
    val find: Find,
    val sessionUuid: String?,
    val spectrumUuid: String?,
    /** Voice notes to attach (their `findId` is filled in on insert). */
    val voiceNotes: List<VoiceNote> = emptyList(),
)

/** A spectrum plus the trip-file UUIDs it belongs to. */
class TripSpectrumData(val spectrum: SpectrumSnapshot, val findUuid: String?, val sessionUuid: String?)

/** Which of the given UUIDs this database already holds. */
data class ExistingUuids(val sessions: Set<String>, val finds: Set<String>, val spectra: Set<String>)

/** What a merge did. "Skipped" rows already existed (same UUID) and were left untouched. */
data class TripImportOutcome(
    val sessionsAdded: Int,
    val sessionsSkipped: Int,
    val findsAdded: Int,
    val findsSkipped: Int,
    val spectraAdded: Int,
    val spectraSkipped: Int,
    /** Id of the first session added (earliest start), or of the first existing one when nothing was added. */
    val firstSessionId: Long?,
    val firstFindId: Long?,
    /** Photo names referenced by the finds that were added (the rest belong to skipped finds and can be deleted). */
    val usedPhotoNames: Set<String>,
    /** Voice note files referenced by the finds that were added. */
    val usedVoiceNames: Set<String> = emptySet(),
)

/**
 * Merges a shared trip into the user's records. Dedupes by the stable `uuid` columns: a session, find or
 * spectrum that already exists - including one imported from the same trip earlier, or the user's own export
 * coming back - is skipped and never overwritten, so local edits survive a re-import. The whole merge is one
 * transaction; imported rows are plain, editable rows that only carry the origin fields for the badge.
 */
class TripRepository internal constructor(
    private val db: FieldTickDatabase,
    private val sessionRepo: SessionRepository,
    private val io: CoroutineDispatcher,
) {
    private val sessionDao = db.sessionDao()
    private val sampleDao = db.sampleDao()
    private val eventDao = db.eventDao()
    private val findDao = db.findDao()
    private val spectrumDao = db.spectrumDao()

    /** UUIDs already present, for previews and to skip copying photos of finds that will be skipped. */
    suspend fun existing(sessionUuids: Collection<String>, findUuids: Collection<String>, spectrumUuids: Collection<String>): ExistingUuids =
        withContext(io) {
            ExistingUuids(
                sessions = lookup(sessionUuids) { sessionDao.idsForUuids(it) }.keys,
                finds = lookup(findUuids) { findDao.idsForUuids(it) }.keys,
                spectra = lookup(spectrumUuids) { spectrumDao.idsForUuids(it) }.keys,
            )
        }

    suspend fun import(
        tripUuid: String,
        sessions: List<TripSessionData>,
        finds: List<TripFindData>,
        spectra: List<TripSpectrumData>,
    ): TripImportOutcome {
        val added = ArrayList<Long>()
        var firstSession: Long? = null
        var firstFind: Long? = null
        var sAdded = 0; var sSkipped = 0; var fAdded = 0; var fSkipped = 0; var spAdded = 0; var spSkipped = 0
        val usedPhotos = HashSet<String>()
        val usedVoice = HashSet<String>()
        withContext(io) {
            db.withTransaction {
                val sessionIds = lookup(sessions.map { it.session.uuid } + finds.mapNotNull { it.sessionUuid } + spectra.mapNotNull { it.sessionUuid }) {
                    sessionDao.idsForUuids(it)
                }.toMutableMap()
                for (s in sessions.sortedBy { it.session.startWallMs }) {
                    val uuid = s.session.uuid
                    if (uuid in sessionIds) {
                        sSkipped++
                        continue
                    }
                    val sid = sessionDao.insert(s.session.copy(id = 0))
                    val sorted = s.samples.sortedBy { it.wallMs }
                    var i = 0
                    while (i < sorted.size) {
                        val end = minOf(i + 500, sorted.size)
                        sampleDao.insertAll(sorted.subList(i, end).map { it.copy(rowId = 0, sessionId = sid).toRow() })
                        i = end
                    }
                    eventDao.insert(
                        SessionEvent(
                            sessionId = sid,
                            wallMs = s.session.startWallMs,
                            kind = EventKinds.IMPORTED,
                            level = AlarmLevel.NONE,
                            payload = JSONObject().put("format", "fieldtick-trip").put("trip", tripUuid).toString(),
                        ),
                    )
                    sessionIds[uuid] = sid
                    added += sid
                    sAdded++
                }
                firstSession = sessions.minByOrNull { it.session.startWallMs }?.session?.uuid?.let { sessionIds[it] }

                val findIds = lookup(finds.map { it.find.uuid } + spectra.mapNotNull { it.findUuid }) { findDao.idsForUuids(it) }.toMutableMap()
                val newFinds = HashSet<String>()
                for (f in finds.sortedBy { it.find.wallMs }) {
                    val uuid = f.find.uuid
                    if (uuid in findIds) { fSkipped++; continue }
                    val id = findDao.insert(
                        f.find.copy(id = 0, sessionId = f.sessionUuid?.let { sessionIds[it] }, rockMeasurementId = null, spectrumId = null),
                    )
                    findIds[uuid] = id
                    newFinds += uuid
                    usedPhotos += f.find.photoPaths
                    for (n in f.voiceNotes) {
                        db.voiceNoteDao().insert(n.copy(id = 0, findId = id))
                        usedVoice += n.fileName
                    }
                    if (firstFind == null) firstFind = id
                    fAdded++
                }

                val spectrumIds = lookup(spectra.map { it.spectrum.uuid } + finds.mapNotNull { it.spectrumUuid }) { spectrumDao.idsForUuids(it) }.toMutableMap()
                for (sp in spectra) {
                    val uuid = sp.spectrum.uuid
                    if (uuid in spectrumIds) { spSkipped++; continue }
                    val id = spectrumDao.insert(
                        sp.spectrum.copy(
                            id = 0,
                            sessionId = sp.sessionUuid?.let { sessionIds[it] },
                            findId = sp.findUuid?.let { findIds[it] },
                            isBackground = false,
                        ),
                    )
                    spectrumIds[uuid] = id
                    spAdded++
                }
                // Link spectra to the finds this merge created (a find the user already had keeps its own links).
                for (f in finds) {
                    if (f.find.uuid !in newFinds) continue
                    val spectrumId = f.spectrumUuid?.let { spectrumIds[it] } ?: continue
                    findDao.linkSpectrum(findIds.getValue(f.find.uuid), spectrumId)
                }
            }
        }
        for (id in added) sessionRepo.recomputeStats(id)
        return TripImportOutcome(sAdded, sSkipped, fAdded, fSkipped, spAdded, spSkipped, firstSession, firstFind, usedPhotos, usedVoice)
    }

    private suspend fun lookup(uuids: Collection<String>, query: suspend (List<String>) -> List<UuidId>): Map<String, Long> {
        val out = HashMap<String, Long>()
        for (chunk in uuids.distinct().chunked(400)) for (r in query(chunk)) out[r.uuid] = r.id
        return out
    }
}

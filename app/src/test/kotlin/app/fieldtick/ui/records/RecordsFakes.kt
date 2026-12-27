package app.fieldtick.ui.records

import app.fieldtick.data.FindSort
import app.fieldtick.data.RockSort
import app.fieldtick.data.db.ChartPoint
import app.fieldtick.data.db.Find
import app.fieldtick.data.db.FindWithRock
import app.fieldtick.data.db.RockMeasurement
import app.fieldtick.data.db.SamplePoint
import app.fieldtick.data.db.Session
import app.fieldtick.data.db.SessionEvent
import app.fieldtick.data.db.SessionSummary
import app.fieldtick.data.db.withVisibility
import app.fieldtick.data.db.SpectrumSnapshot
import app.fieldtick.data.db.SpectrumSummary
import app.fieldtick.data.db.VoiceNote
import app.fieldtick.data.storage.FileStore
import app.fieldtick.engine.DeviceInfo
import app.fieldtick.engine.LinkInfo
import app.fieldtick.engine.SurveyPhase
import app.fieldtick.engine.SurveyState
import app.fieldtick.model.AppSettings
import app.fieldtick.model.LinkState
import app.fieldtick.engine.Spectrum
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import java.io.File

internal const val T0 = 1_766_400_000_000L // 2025-12-22

/** In-memory [RecordsStore] with the same semantics as the `:core:data` repositories. */
class FakeRecordsStore(private val files: FileStore) : RecordsStore {
    val settingsFlow = MutableStateFlow(AppSettings())
    val sessions = MutableStateFlow<Map<Long, Session>>(emptyMap())
    val samplesBySession = mutableMapOf<Long, List<SamplePoint>>()
    val events = MutableStateFlow<List<SessionEvent>>(emptyList())
    val finds = MutableStateFlow<Map<Long, Find>>(emptyMap())
    val rocks = MutableStateFlow<Map<Long, RockMeasurement>>(emptyMap())
    val spectra = MutableStateFlow<Map<Long, SpectrumSnapshot>>(emptyMap())
    var activeSessionId: Long? = null
    var nextId = 100L
    var chartCalls = 0
    var samplesCalls = 0

    override val settings: Flow<AppSettings> get() = settingsFlow
    override suspend fun updateSettings(transform: (AppSettings) -> AppSettings) = settingsFlow.update(transform)

    // ---- sessions ----
    override fun observeSessions(): Flow<List<SessionSummary>> = combine(sessions, finds, events) { s, f, e ->
        s.values.sortedByDescending { it.startWallMs }.map { x ->
            SessionSummary(x, f.values.count { it.sessionId == x.id }, e.count { it.sessionId == x.id })
        }
    }

    override fun observeSession(id: Long): Flow<Session?> = sessions.map { it[id] }
    override fun observeEvents(sessionId: Long): Flow<List<SessionEvent>> = events.map { l -> l.filter { it.sessionId == sessionId } }
    override fun observeSessionFinds(sessionId: Long): Flow<List<FindWithRock>> = combine(finds, rocks) { f, r ->
        f.values.filter { it.sessionId == sessionId }.sortedBy { it.wallMs }.map { FindWithRock(it, it.rockMeasurementId?.let(r::get)) }
    }

    override suspend fun samples(sessionId: Long): List<SamplePoint> { samplesCalls++; return samplesBySession[sessionId].orEmpty() }

    override suspend fun chart(sessionId: Long, fromMs: Long, toMs: Long, maxPoints: Int): List<ChartPoint> {
        chartCalls++
        return samplesBySession[sessionId].orEmpty().filter { it.wallMs in fromMs..toMs }.take(maxPoints).mapIndexed { i, p ->
            ChartPoint(i.toLong(), p.wallMs, p.cps, p.cps, p.cps, p.doseRateMicroSvH, p.doseRateMicroSvH, p.doseRateMicroSvH, 1)
        }
    }

    override suspend fun renameSession(id: Long, name: String, note: String) = sessions.update { m -> m[id]?.let { m + (id to it.copy(name = name, note = note)) } ?: m }
    override suspend fun setSessionPrivate(id: Long, isPrivate: Boolean) = sessions.update { m -> m[id]?.let { m + (id to it.copy(isPrivate = isPrivate)) } ?: m }

    override suspend fun deleteSession(id: Long, deleteFinds: Boolean): Boolean {
        if (activeSessionId == id) return false
        sessions.update { it - id }
        samplesBySession.remove(id)
        events.update { l -> l.filter { it.sessionId != id } }
        if (deleteFinds) finds.value.values.filter { it.sessionId == id }.forEach { deleteFind(it.id) }
        else finds.update { m -> m.mapValues { (_, f) -> if (f.sessionId == id) f.copy(sessionId = null) else f } }
        return true
    }

    // ---- finds ----
    override fun observeFinds(sort: FindSort): Flow<List<FindWithRock>> = combine(finds, rocks) { f, r ->
        val list = f.values.map { FindWithRock(it, it.rockMeasurementId?.let(r::get)) }
        when (sort) {
            FindSort.NEWEST -> list.sortedByDescending { it.find.wallMs }
            FindSort.PEAK_DOSE -> list.sortedByDescending { it.find.peakDoseRate }
            FindSort.RATIO -> list.sortedWith(compareBy<FindWithRock> { it.find.ratio == null }.thenByDescending { it.find.ratio ?: 0.0 })
            FindSort.SCORE -> list.sortedWith(compareBy<FindWithRock> { it.rock == null }.thenByDescending { it.rock?.score ?: 0.0 })
        }
    }

    override fun observeFind(id: Long): Flow<FindWithRock?> = combine(finds, rocks) { f, r ->
        f[id]?.let { FindWithRock(it, it.rockMeasurementId?.let(r::get)) }
    }

    private fun modify(id: Long, change: (Find) -> Find): Boolean {
        val f = finds.value[id] ?: return false
        finds.update { it + (id to change(f)) }
        return true
    }

    override suspend fun renameFind(id: Long, name: String, note: String) { modify(id) { it.copy(name = name, note = note) } }
    override suspend fun setFindPrivate(id: Long, isPrivate: Boolean) { modify(id) { it.copy(isPrivate = isPrivate) } }
    override suspend fun setFindVisibility(ids: Collection<Long>, visibility: app.fieldtick.data.db.FindVisibility) {
        ids.forEach { id -> modify(id) { it.withVisibility(visibility) } }
        explicitShares += listOf(ids.toList())
    }

    /** Finds a running group outing would count as "from before the outing" (bulk-share confirmation). */
    var olderThanOuting: Set<Long> = emptySet()
    /** Per visibility change, the ids that went to group mode as an explicit choice. */
    val explicitShares = mutableListOf<List<Long>>()
    override suspend fun findsFromBeforeOuting(ids: Collection<Long>): List<Long> = ids.filter { it in olderThanOuting }
    override suspend fun setFindVisibility(ids: Collection<Long>, visibility: app.fieldtick.data.db.FindVisibility, shareIds: Collection<Long>) {
        ids.forEach { id -> modify(id) { it.withVisibility(visibility) } }
        explicitShares += listOf(shareIds.toList())
    }
    override suspend fun markFindShared(id: Long) { modify(id) { it.copy(sharedAt = T0 + 1) } }

    override suspend fun addPhoto(findId: Long, photo: File): Boolean {
        require(photo.parentFile?.canonicalFile == files.photosDir.canonicalFile) { "Photo must live in ${files.photosDir}" }
        return modify(findId) { if (photo.name in it.photoPaths) it else it.copy(photoPaths = it.photoPaths + photo.name) }
    }

    override suspend fun removePhoto(findId: Long, photoName: String): Boolean {
        val ok = modify(findId) { it.copy(photoPaths = it.photoPaths - photoName) }
        if (ok) files.deletePhotos(listOf(photoName))
        return ok
    }

    val voiceNotes = MutableStateFlow<Map<Long, VoiceNote>>(emptyMap())
    override fun observeVoiceNotes(findId: Long): Flow<List<VoiceNote>> =
        voiceNotes.map { m -> m.values.filter { it.findId == findId }.sortedBy { it.createdAtWallMs } }
    override suspend fun voiceNotes(findId: Long): List<VoiceNote> = voiceNotes.value.values.filter { it.findId == findId }
    override suspend fun addVoiceNote(findId: Long, audio: File, durationMs: Long): VoiceNote? {
        if (findId !in finds.value) return null
        val note = VoiceNote(id = nextId++, findId = findId, fileName = audio.name, durationMs = durationMs, createdAtWallMs = T0)
        voiceNotes.update { it + (note.id to note) }
        return note
    }
    override suspend fun renameVoiceNote(id: Long, label: String): Boolean {
        val n = voiceNotes.value[id] ?: return false
        voiceNotes.update { it + (id to n.copy(label = label)) }
        return true
    }
    override suspend fun deleteVoiceNote(id: Long): Boolean {
        if (id !in voiceNotes.value) return false
        voiceNotes.update { it - id }
        return true
    }

    override suspend fun deleteFind(id: Long): Boolean {
        val f = finds.value[id] ?: return false
        finds.update { it - id }
        voiceNotes.update { m -> m.filterValues { it.findId != id } }
        rocks.update { m -> m.filterValues { it.findId != id } }
        files.deletePhotos(f.photoPaths)
        return true
    }

    // ---- rocks ----
    override fun observeRocks(sort: RockSort, onlySettled: Boolean): Flow<List<RockMeasurement>> = rocks.map { m ->
        val l = m.values.filter { !onlySettled || it.settled }
        when (sort) {
            RockSort.SCORE -> l.sortedByDescending { it.score }
            RockSort.CONTACT_DOSE -> l.sortedByDescending { it.contactMicroSvH }
            RockSort.RATIO -> l.sortedByDescending { it.ratio }
            RockSort.NEWEST -> l.sortedByDescending { it.wallMs }
        }
    }

    override fun observeRocksForFind(findId: Long): Flow<List<RockMeasurement>> =
        rocks.map { m -> m.values.filter { it.findId == findId }.sortedByDescending { it.wallMs } }

    // ---- spectra ----
    override fun observeSpectra(): Flow<List<SpectrumSummary>> = spectra.map { m ->
        m.values.sortedByDescending { it.startWallMs }.map {
            SpectrumSummary(
                it.id, it.uuid, it.sessionId, it.findId, it.startWallMs, it.endWallMs, it.realTimeS, it.liveTimeS,
                it.channels, it.totalCounts, it.deviceSerial, it.deviceModel, it.name, it.note, it.isBackground,
            )
        }
    }

    override suspend fun spectrum(id: Long): SpectrumSnapshot? = spectra.value[id]
    override suspend fun latestBackground(deviceSerial: String?): SpectrumSnapshot? =
        spectra.value.values.filter { it.isBackground && (deviceSerial == null || it.deviceSerial == deviceSerial) }.maxByOrNull { it.endWallMs }

    override suspend fun saveSpectrum(s: SpectrumSnapshot): Long {
        val id = nextId++
        spectra.update { it + (id to s.copy(id = id)) }
        return id
    }

    override suspend fun renameSpectrum(id: Long, name: String, note: String) =
        spectra.update { m -> m[id]?.let { m + (id to it.copy(name = name, note = note)) } ?: m }

    override suspend fun deleteSpectrum(id: Long): Boolean {
        if (id !in spectra.value) return false
        spectra.update { it - id }
        finds.update { m -> m.mapValues { (_, f) -> if (f.spectrumId == id) f.copy(spectrumId = null) else f } }
        return true
    }

    override suspend fun setBackgroundSpectrum(id: Long): Boolean {
        val t = spectra.value[id] ?: return false
        spectra.update { m ->
            m.mapValues { (k, s) ->
                when {
                    k == id -> s.copy(isBackground = true)
                    s.deviceSerial == t.deviceSerial && s.isBackground -> s.copy(isBackground = false)
                    else -> s
                }
            }
        }
        return true
    }

    // ---- fixtures ----
    fun addSession(s: Session, samples: List<SamplePoint> = emptyList()): Long {
        val id = if (s.id > 0) s.id else nextId++
        sessions.update { it + (id to s.copy(id = id, sampleCount = samples.size)) }
        samplesBySession[id] = samples.map { it.copy(sessionId = id) }
        return id
    }

    fun addFind(f: Find): Long {
        val id = if (f.id > 0) f.id else nextId++
        finds.update { it + (id to f.copy(id = id)) }
        return id
    }

    fun addRock(r: RockMeasurement): Long {
        val id = if (r.id > 0) r.id else nextId++
        rocks.update { it + (id to r.copy(id = id)) }
        r.findId?.let { fid -> modify(fid) { it.copy(rockMeasurementId = id) } }
        return id
    }

    fun addSpectrum(s: SpectrumSnapshot): Long {
        val id = if (s.id > 0) s.id else nextId++
        spectra.update { it + (id to s.copy(id = id)) }
        return id
    }
}

/** Scriptable detector for the spectrum screen. */
class FakeSpectrumDevice : SpectrumDevice {
    override val state = MutableStateFlow(SurveyState())
    var reads = 0
    var resets = 0
    var saved = mutableListOf<Pair<String, Boolean>>()
    val savedAccumulated = mutableListOf<Boolean>()
    var next: (accumulated: Boolean, n: Int) -> Result<Spectrum> = { _, n -> Result.success(spectrum(durationS = 10L * n, scale = n.toLong())) }

    fun connect(serial: String = "RC-110-000123") {
        state.value = SurveyState(
            phase = SurveyPhase.RUNNING,
            link = LinkInfo(state = LinkState.CONNECTED),
            device = DeviceInfo(
                serial = serial, model = "RC-110", firmware = "4.15", firmwareBuild = "1", cpsPerMicroSvH = 77.0,
                capabilities = app.fieldtick.detector.radiacode.RadiacodeConnection.CAPABILITIES,
            ),
        )
    }

    fun disconnect() {
        state.value = state.value.copy(link = state.value.link.copy(state = LinkState.RECONNECTING))
    }

    override suspend fun read(accumulated: Boolean): Result<Spectrum> { reads++; return next(accumulated, reads) }
    override suspend fun reset(): Result<Unit> { resets++; return Result.success(Unit) }
    override suspend fun saveSnapshot(name: String, isBackground: Boolean, accumulated: Boolean): Result<Long> {
        saved += name to isBackground
        savedAccumulated += accumulated
        return Result.success(999)
    }

    companion object {
        fun counts(scale: Long = 1, channels: Int = 1024): LongArray = LongArray(channels) { ch ->
            // A smooth continuum plus a "609 keV" bump so analysis has something to chew on.
            val e = 2.5 * ch
            val cont = (2000.0 / (1 + e / 120.0)).toLong()
            val peak = if (ch in 240..248) 400L else 0L
            (cont + peak) * scale
        }

        fun spectrum(durationS: Long = 60, scale: Long = 1, truncated: Boolean = false) =
            Spectrum(durationS = durationS, a0 = 0.0, a1 = 2.5, a2 = 0.0, counts = counts(scale), truncated = truncated)
    }
}

class CountingPrefs : MemoryRecordsPrefs()

fun snapshot(
    id: Long = 0,
    name: String = "Pitchblende",
    serial: String = "RC-110-000123",
    isBackground: Boolean = false,
    endWallMs: Long = T0 + 60_000,
    scale: Long = 1,
) = SpectrumSnapshot(
    id = id, startWallMs = endWallMs - 60_000, endWallMs = endWallMs, realTimeS = 60.0,
    a0 = 0.0, a1 = 2.5, a2 = 0.0, counts = FakeSpectrumDevice.counts(scale),
    deviceSerial = serial, deviceModel = "RC-110", name = name, isBackground = isBackground,
)

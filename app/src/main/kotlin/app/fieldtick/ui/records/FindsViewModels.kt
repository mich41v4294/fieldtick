package app.fieldtick.ui.records

import android.graphics.Bitmap
import androidx.lifecycle.viewModelScope
import app.fieldtick.R
import app.fieldtick.data.FindSort
import app.fieldtick.data.RockSort
import app.fieldtick.data.db.Session
import app.fieldtick.data.db.SpectrumSnapshot
import app.fieldtick.data.storage.FileStore
import app.fieldtick.map.MapFind
import app.fieldtick.model.TransportKind
import app.fieldtick.sessions.card.FindCardRequest
import app.fieldtick.sessions.card.FindCardSharing
import app.fieldtick.sessions.model.ExportTarget
import app.fieldtick.sessions.model.FindDetailUiState
import app.fieldtick.sessions.model.FindExportFormat
import app.fieldtick.sessions.model.FindOrder
import app.fieldtick.sessions.model.FindsUiState
import app.fieldtick.sessions.model.LabelRequest
import app.fieldtick.sessions.model.PhotoRef
import app.fieldtick.sessions.model.RockOrder
import app.fieldtick.sessions.model.RockRankingUiState
import app.fieldtick.sessions.model.SessionsMapper
import app.fieldtick.sessions.model.SpectrumHint
import app.fieldtick.sessions.model.VoiceNoteUi
import app.fieldtick.sessions.model.VoicePlaybackUi
import app.fieldtick.sessions.model.VoiceRecorderUi
import app.fieldtick.sessions.model.VoiceUiState
import app.fieldtick.voice.RecorderEvent
import app.fieldtick.voice.RecorderState
import app.fieldtick.voice.TranscribeException
import app.fieldtick.voice.TranscribeFailure
import app.fieldtick.voice.VoiceControls
import app.fieldtick.voice.VoiceNoteRecorder
import app.fieldtick.voice.VoiceStartError
import app.fieldtick.sessions.ui.FindDetailActions
import app.fieldtick.sessions.ui.FindsActions
import app.fieldtick.sessions.ui.RockRankingActions
import app.fieldtick.signal.spectrum.IsotopeClassifier
import app.fieldtick.signal.spectrum.IsotopeHint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.time.ZoneId

private fun FindOrder.toSort() = when (this) {
    FindOrder.NEWEST -> FindSort.NEWEST
    FindOrder.PEAK_DOSE -> FindSort.PEAK_DOSE
    FindOrder.RATIO -> FindSort.RATIO
    FindOrder.SCORE -> FindSort.SCORE
}

private fun RockOrder.toSort() = when (this) {
    RockOrder.SCORE -> RockSort.SCORE
    RockOrder.CONTACT_DOSE -> RockSort.CONTACT_DOSE
    RockOrder.RATIO -> RockSort.RATIO
    RockOrder.NEWEST -> RockSort.NEWEST
}

// =================================================================================================
// Finds leaderboard
// =================================================================================================

@OptIn(ExperimentalCoroutinesApi::class)
class FindsViewModel(
    private val store: RecordsStore,
    private val files: FileStore,
    private val prefs: RecordsPrefs,
    appScope: CoroutineScope,
    dispatchers: RecordsDispatchers = RecordsDispatchers(),
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val untitled: (Long) -> String = SessionExportJob.defaultUntitled(zone),
    private val appVersion: String = "",
) : RecordsViewModel(appScope, dispatchers), FindsActions {

    private val chains = SpectrumChains(store, dispatchers)
    override suspend fun spectrumChain(spectrumId: Long) = chains.of(spectrumId)

    private val _tripFor = MutableStateFlow<List<Long>?>(null)
    private val tripBusy = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Sessions of the selected finds whose "Share trip" options sheet is open. */
    val tripFor: StateFlow<List<Long>?> = _tripFor

    /** A bulk Group / Public change waiting for the answer to "share older finds?" ([FindsUiState.bulkShare]). */
    private class PendingBulk(val ids: List<Long>, val visibility: app.fieldtick.data.db.FindVisibility, val older: List<Long>)
    private val pendingBulk = MutableStateFlow<PendingBulk?>(null)

    override fun onSetVisibility(ids: List<Long>, visibility: app.fieldtick.data.db.FindVisibility) {
        if (ids.isEmpty()) return
        launchApp {
            // A bulk change to Group / Public during an outing would send older finds, with exact positions: ask first.
            // One find chosen on its own is an explicit choice and goes as before.
            if (ids.size > 1 && visibility != app.fieldtick.data.db.FindVisibility.PRIVATE) {
                val older = store.findsFromBeforeOuting(ids)
                if (older.isNotEmpty()) { pendingBulk.value = PendingBulk(ids, visibility, older); return@launchApp }
            }
            store.setFindVisibility(ids, visibility)
        }
    }

    override fun onBulkShareChoice(choice: app.fieldtick.sessions.model.BulkShareChoice) {
        val p = pendingBulk.value ?: return
        pendingBulk.value = null
        when (choice) {
            app.fieldtick.sessions.model.BulkShareChoice.SHARE_ALL -> launchApp { store.setFindVisibility(p.ids, p.visibility) }
            app.fieldtick.sessions.model.BulkShareChoice.ONLY_NEW -> launchApp { store.setFindVisibility(p.ids, p.visibility, shareIds = p.ids - p.older.toSet()) }
            app.fieldtick.sessions.model.BulkShareChoice.CANCEL -> Unit
        }
    }
    override fun onShareTrip(sessionIds: List<Long>) { if (sessionIds.isNotEmpty()) _tripFor.value = sessionIds }

    private val trimWalks = TrimWalks(store, dispatchers, untitled)

    /** The walks [ids] for the trip sheet's "Trim start and end" slider and map. */
    suspend fun trimWalks(ids: List<Long>): List<app.fieldtick.sessions.model.TrimWalk> = trimWalks.load(ids)
    fun dismissTrip() { _tripFor.value = null }

    fun shareTrip(ids: List<Long>, options: app.fieldtick.sessions.model.TripShareOptions) {
        _tripFor.value = null
        if (!tripBusy.compareAndSet(false, true)) return
        launchApp(R.string.rec_error_export) {
            try {
                emit(TripExportJob(store, files, dispatchers, zone, clock, untitled, appVersion).export(ids, options))
            } finally {
                tripBusy.set(false)
            }
        }
    }

    val state: StateFlow<FindsUiState> = combine(
        prefs.findOrder.flatMapLatest { order -> store.observeFindsWithSessions(order.toSort()).map { order to it } },
        store.settings,
    ) { (order, finds), settings ->
        FindsUiState(
            finds = finds.map { row ->
                SessionsMapper.find(RecordsViewModel.withRockScore(row.find), { n -> photoPath(files, n) }, row.session, settings.alarm)
            },
            order = order,
            loading = false,
            display = display(settings),
        )
    }.flowOn(dispatchers.compute)
        .combine(pendingBulk) { s, p -> if (p == null) s else s.copy(bulkShare = app.fieldtick.sessions.model.BulkSharePrompt(p.older.size, p.ids.size)) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), FindsUiState(order = prefs.findOrder.value, loading = true))

    override fun onOrderChange(order: FindOrder) = prefs.setFindOrder(order)

    override fun onMakeLabels(request: LabelRequest) {
        launchApp(R.string.rec_error_generic) { emit(LabelJobs.run(request, files, dispatchers.io)) }
    }
}

// =================================================================================================
// Rock ranking
// =================================================================================================

@OptIn(ExperimentalCoroutinesApi::class)
class RockRankingViewModel(
    private val store: RecordsStore,
    private val files: FileStore,
    private val prefs: RecordsPrefs,
    appScope: CoroutineScope,
    dispatchers: RecordsDispatchers = RecordsDispatchers(),
    saved: androidx.lifecycle.SavedStateHandle = androidx.lifecycle.SavedStateHandle(),
) : RecordsViewModel(appScope, dispatchers), RockRankingActions {

    /** Rank only standard-protocol measurements (fair comparison); default on, not persisted. */
    private val onlyStandard = kotlinx.coroutines.flow.MutableStateFlow(true)

    /** The photo catalogue (second view of the Rocks tab): its controls, entries and compare spectra. */
    private val catalogue = CatalogueSource(store, files, dispatchers, saved)

    private val ranking = combine(
        prefs.rockOrder.flatMapLatest { (order, settled) -> store.observeRocks(order.toSort(), settled).map { Triple(order, settled, it) } },
        store.observeFinds(FindSort.NEWEST).map { list -> list.associate { it.find.id to it.find } },
        store.settings,
        onlyStandard,
    ) { (order, settled, rocks), finds, settings, standard ->
        RockRankingUiState(
            rocks = rocks.map { r ->
                val f = r.findId?.let(finds::get)
                SessionsMapper.rock(
                    RecordsViewModel.rockScore(r),
                    findName = f?.name,
                    findPhoto = f?.photoPaths?.firstOrNull { FileStore.isSafeName(it) }?.let { PhotoRef(files.photoFile(it).absolutePath) },
                )
            },
            order = order,
            onlySettled = settled,
            onlyStandard = standard,
            loading = false,
            display = display(settings),
        )
    }.flowOn(dispatchers.compute)

    val state: StateFlow<RockRankingUiState> = combine(ranking, catalogue.state) { r, (view, cat) -> r.copy(view = view, catalogue = cat) }
        .stateIn(
            viewModelScope, SharingStarted.WhileSubscribed(5_000),
            RockRankingUiState(order = prefs.rockOrder.value.first, onlySettled = prefs.rockOrder.value.second, loading = true),
        )

    override fun onViewChange(view: app.fieldtick.sessions.model.RocksView) { catalogue.setView(view) }
    override fun onCatalogueControls(controls: app.fieldtick.sessions.model.CatalogueControls) { catalogue.setControls(controls) }
    override suspend fun spectrumCurve(item: app.fieldtick.sessions.model.CatalogueItem) = catalogue.spectrumCurve(item)
    override fun onMakeSheet(request: app.fieldtick.sessions.sheet.MineralSheetRequest) {
        launchApp(R.string.rec_error_generic) { emit(MineralSheetJobs.run(request, files, dispatchers.io)) }
    }

    override fun onOrderChange(order: RockOrder) = prefs.setRockOrder(order, prefs.rockOrder.value.second)
    override fun onOnlySettledChange(onlySettled: Boolean) = prefs.setRockOrder(prefs.rockOrder.value.first, onlySettled)
    override fun onOnlyStandardChange(onlyStandard: Boolean) { this.onlyStandard.value = onlyStandard }
}

// =================================================================================================
// Find detail
// =================================================================================================

@OptIn(ExperimentalCoroutinesApi::class)
class FindDetailViewModel(
    private val findId: Long,
    private val store: RecordsStore,
    private val files: FileStore,
    appScope: CoroutineScope,
    dispatchers: RecordsDispatchers = RecordsDispatchers(),
    private val zone: ZoneId = ZoneId.systemDefault(),
    /** Renders a share card (decodes the photo): `FindCardSharing.render(request, contentResolver)` in production. */
    private val renderCard: (FindCardRequest) -> Bitmap,
    /** Human-readable isotope hint ("Uranium series · medium confidence"). */
    private val hintText: (IsotopeHint) -> String? = { "${it.hint} (${it.confidence})" },
    /** Voice notes; null where the host does not offer them (the block is then hidden). */
    private val voice: VoiceControls? = null,
    /** Consent of the friend a kept find came from, for every public destination. */
    private val groupShare: GroupShareSource = NoGroupShare,
) : RecordsViewModel(appScope, dispatchers), FindDetailActions {
    private val blurOverride = MutableStateFlow<Int?>(null)
    private val findFlow = store.observeFind(findId)
    private val chains = SpectrumChains(store, dispatchers)
    override suspend fun spectrumChain(spectrumId: Long) = chains.of(spectrumId)

    private val sessionFlow = findFlow.map { it?.find?.sessionId }.distinctUntilChanged()
        .flatMapLatest { sid -> if (sid == null) flowOf<Session?>(null) else store.observeSession(sid) }

    /** Transport recorded in the session's CONNECTED event (share-card badge for dual-transport drivers). */
    private val recordedTransport = findFlow.map { it?.find?.sessionId }.distinctUntilChanged()
        .flatMapLatest { sid -> if (sid == null) flowOf<TransportKind?>(null) else store.observeEvents(sid).map { SessionsMapper.transportFromEvents(it) } }

    private val spectrumHint = findFlow.map { it?.find?.spectrumId }.distinctUntilChanged()
        .mapLatest { sid -> sid?.let { loadHint(it) } }
        .onStart { emit(null) }

    private data class Inputs(
        val find: app.fieldtick.data.db.FindWithRock?,
        val session: Session?,
        val rocks: List<app.fieldtick.data.db.RockMeasurement>,
        val settings: app.fieldtick.model.AppSettings,
    )


    val state: StateFlow<FindDetailUiState> = combine(
        combine(findFlow, sessionFlow, store.observeRocksForFind(findId), store.settings, ::Inputs),
        spectrumHint,
        blurOverride,
        recordedTransport,
    ) { i, hint, blur, transport ->
        val f = i.find
        val display = display(i.settings).let { d -> blur?.let { d.copy(defaultBlurMeters = it) } ?: d }
        val item = f?.let { SessionsMapper.find(RecordsViewModel.withRockScore(it), { n -> photoPath(files, n) }, i.session, i.settings.alarm, transport = transport) }
        FindDetailUiState(
            find = item,
            otherRocks = i.rocks.filter { it.id != f?.find?.rockMeasurementId }.map { SessionsMapper.rock(RecordsViewModel.rockScore(it), f?.find?.name) },
            spectrum = hint,
            blurMeters = display.defaultBlurMeters,
            placeName = null,
            // The DB flow has emitted: a null find now means it does not exist (deleted/stale link), not "still loading".
            loading = false,
            display = display,
        )
    }.flowOn(dispatchers.compute)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), FindDetailUiState(loading = true))

    // ---- voice notes ----------------------------------------------------------------------------

    private val transcribing = MutableStateFlow<Long?>(null)

    /**
     * Voice notes of this find with the recorder and playback state. Kept apart from [state] because the level meter
     * updates it ten times a second; the route merges it into the screen state (`state.copy(voice = it)`).
     */
    val voiceState: StateFlow<VoiceUiState?> = (
        voice?.let { v ->
            combine(store.observeVoiceNotes(findId), v.recorder, v.playback, v.microphoneBusy, transcribing) { notes, rec, play, busy, tid ->
                val mine = when (rec) {
                    is RecorderState.Recording -> rec.findId == findId
                    is RecorderState.Saving -> rec.findId == findId
                    RecorderState.Idle -> false
                }
                VoiceUiState(
                    notes = notes.map { VoiceNoteUi(it.id, it.label, it.createdAtWallMs, it.durationMs) },
                    recorder = when {
                        rec is RecorderState.Recording && mine -> VoiceRecorderUi.Recording(rec.elapsedMs, rec.level, VoiceNoteRecorder.MAX_MS)
                        rec is RecorderState.Saving && mine -> VoiceRecorderUi.Saving
                        else -> VoiceRecorderUi.Idle
                    },
                    playback = if (notes.any { it.id == play.noteId }) VoicePlaybackUi(play.noteId, play.playing, play.positionMs, play.durationMs) else VoicePlaybackUi(),
                    microphoneBusy = busy,
                    recordingElsewhere = rec !is RecorderState.Idle && !mine,
                    canTranscribe = v.canTranscribe,
                    transcribingId = tid,
                )
            }
        } ?: flowOf(null)
        ).flowOn(dispatchers.compute)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    init {
        // A recording of this find that ends (saved, too short, failed) is reported here, on the screen the user is on.
        voice?.let { v ->
            viewModelScope.launch {
                v.events.collect { e ->
                    when (e) {
                        is RecorderEvent.Saved -> if (e.findId == findId) message(if (e.limitReached) R.string.rec_voice_saved_limit else R.string.rec_voice_saved)
                        is RecorderEvent.TooShort -> if (e.findId == findId) message(R.string.rec_voice_too_short)
                        is RecorderEvent.Failed -> if (e.findId == findId) message(R.string.rec_voice_error_save)
                    }
                }
            }
        }
    }

    override fun onVoiceRecordStart() {
        val v = voice ?: return
        launchUi {
            when (v.startRecording(findId)) {
                null, VoiceStartError.BUSY -> Unit
                VoiceStartError.MICROPHONE_IN_USE -> message(R.string.rec_voice_mic_busy)
                VoiceStartError.FAILED -> message(R.string.rec_voice_error_start)
            }
        }
    }

    override fun onVoiceRecordStop() { voice?.stopRecording() }

    override fun onVoicePlay(id: Long) {
        val v = voice ?: return
        launchUi {
            val note = store.voiceNotes(findId).firstOrNull { it.id == id } ?: return@launchUi
            if (!v.play(note)) message(R.string.rec_voice_error_play)
        }
    }

    override fun onVoicePause() { voice?.pause() }
    override fun onVoiceSeek(positionMs: Long) { voice?.seek(positionMs) }

    override fun onVoiceRename(id: Long, label: String) {
        launchApp { store.renameVoiceNote(id, label) }
    }

    override fun onVoiceDelete(id: Long) {
        launchApp {
            voice?.let { if (it.playback.value.noteId == id) it.stopPlayback() }
            store.deleteVoiceNote(id)
        }
    }

    override fun onVoiceTranscribe(id: Long) {
        val v = voice ?: return
        if (!transcribing.compareAndSet(null, id)) return
        launchUi {
            try {
                val note = store.voiceNotes(findId).firstOrNull { it.id == id } ?: return@launchUi
                val result = v.transcribe(note)
                val text = result.getOrNull()
                if (text != null) {
                    // Appended below what the user already wrote; never replaces it.
                    val current = state.value.find
                    val merged = listOf(current?.note.orEmpty().trim(), text.trim()).filter { it.isNotEmpty() }.joinToString("\n")
                    store.renameFind(findId, current?.name.orEmpty(), merged)
                    message(R.string.rec_voice_transcribed)
                } else {
                    message(
                        when ((result.exceptionOrNull() as? TranscribeException)?.reason) {
                            TranscribeFailure.NO_SPEECH -> R.string.rec_voice_no_speech
                            TranscribeFailure.LANGUAGE_UNAVAILABLE -> R.string.rec_voice_language
                            else -> R.string.rec_voice_error_transcribe
                        },
                    )
                }
            } finally {
                transcribing.value = null
            }
        }
    }

    override fun onCleared() {
        // Leaving the screen ends what it started: a running take is kept, playback stops.
        voice?.let { v ->
            val rec = v.recorder.value
            if (rec is RecorderState.Recording && rec.findId == findId) v.stopRecording()
            v.stopPlayback()
        }
        super.onCleared()
    }

    /** Map preview content: the find itself. */
    val mapFind: StateFlow<MapFind?> = state.map { s -> s.find?.takeIf { it.hasLocation }?.let(SessionDetailViewModel::mapFind) }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private suspend fun loadHint(spectrumId: Long): SpectrumHint? = withContext(dispatchers.compute) {
        val sp = store.spectrum(spectrumId) ?: return@withContext null
        val bg = if (sp.isBackground) null else sp.keyOrSerial.takeIf { it.isNotBlank() }?.let { store.latestBackground(it) }
        SpectrumHint(spectrumId, classify(sp, bg)?.let(hintText), sp.realTimeS, chain = SpectrumChains.analyse(sp, bg))
    }

    // ---- photos ---------------------------------------------------------------------------------

    /** A camera capture finished into [file] (from `FileStore.newPhotoFile`). */
    fun onPhotoCaptured(file: File, success: Boolean) {
        launchApp(R.string.rec_error_photo) {
            if (!success || !file.exists() || file.length() == 0L) {
                withContext(dispatchers.io) { file.delete() }
                return@launchApp
            }
            if (!store.addPhoto(findId, file)) {
                withContext(dispatchers.io) { file.delete() }
                message(R.string.rec_error_photo_find_gone)
            }
        }
    }

    /** A picked image: copied into the photo directory (the picker grant is temporary), then attached. */
    fun onPhotoPicked(mime: String?, open: () -> InputStream?) {
        launchApp(R.string.rec_error_photo) {
            val file = withContext(dispatchers.io) {
                val ext = when (mime?.lowercase()) {
                    "image/png" -> "png"
                    "image/webp" -> "webp"
                    "image/heic", "image/heif" -> "heic"
                    else -> "jpg"
                }
                val f = files.newPhotoFile("find", ext)
                val input = open() ?: error("cannot open the picked image")
                try {
                    input.use { i -> f.outputStream().use { o -> i.copyTo(o) } }
                } catch (e: Throwable) {
                    f.delete(); throw e
                }
                if (f.length() == 0L) { f.delete(); error("empty image") }
                f
            }
            if (!store.addPhoto(findId, file)) {
                withContext(dispatchers.io) { file.delete() }
                message(R.string.rec_error_photo_find_gone)
            }
        }
    }

    override fun onRemovePhoto(photo: PhotoRef) {
        launchApp(R.string.rec_error_photo) { store.removePhoto(findId, photo.name) }
    }

    // ---- edits ----------------------------------------------------------------------------------

    override fun onRename(name: String, note: String) { launchApp { store.renameFind(findId, name.trim(), note.trim()) } }
    override fun onSetPrivate(isPrivate: Boolean) { launchApp { store.setFindPrivate(findId, isPrivate) } }
    override fun onSetVisibility(visibility: app.fieldtick.data.db.FindVisibility) { launchApp { store.setFindVisibility(listOf(findId), visibility) } }

    override fun onMakeLabels(request: LabelRequest) {
        launchApp(R.string.rec_error_generic) { emit(LabelJobs.run(request, files, dispatchers.io)) }
    }

    override fun onBlurChange(meters: Int) {
        val m = meters.coerceAtLeast(0)
        blurOverride.value = m
        launchApp { store.updateSettings { it.copy(sharing = it.sharing.copy(blurMeters = m)) } }
    }

    override fun onDelete() {
        launchApp(R.string.rec_error_delete) {
            // No "deleted" snackbar: this screen (and its snackbar host) is popped right away.
            store.deleteFind(findId)
            emit(RecordsEffect.Back)
        }
    }

    // ---- sharing --------------------------------------------------------------------------------

    private val sharing = MutableStateFlow(false)

    /** Renders the card off the main thread, writes a PNG to the exports dir, shares it and marks the find shared. */
    override fun onShareCard(request: FindCardRequest) {
        if (!sharing.compareAndSet(false, true)) return
        launchApp(R.string.rec_error_share) {
            try {
                if (publicShareBlocked()) return@launchApp
                val file = withContext(dispatchers.compute) {
                    val bmp = renderCard(request)
                    try {
                        val title = state.value.find?.name?.ifBlank { null } ?: "find"
                        val name = FindCardSharing.fileName(title).removeSuffix(".png") + "-$findId-${System.currentTimeMillis()}.png"
                        FindCardSharing.writePng(bmp, files.newExportFile(name))
                    } finally {
                        bmp.recycle()
                    }
                }
                emit(RecordsEffect.ShareFile(file, "image/png", subject = state.value.find?.name))
                store.markFindShared(findId)
            } finally {
                sharing.value = false
            }
        }
    }

    /** True when this find was kept from a friend who has not allowed public sharing (or cannot be identified). */
    private suspend fun publicShareBlocked(): Boolean {
        val f = store.observeFind(findId).first()?.find ?: return false
        val notice = GroupShare.findNotice(groupShare, f.originTripUuid, f.originLabel, f.uuid) ?: return false
        return !notice.publicAllowed
    }

    override fun onOpenUrl(url: String) {
        // Only the Žhavá místa flow opens a URL from here, and that is a public destination.
        launchApp { if (publicShareBlocked()) return@launchApp; emit(RecordsEffect.OpenUrl(url)); store.markFindShared(findId) }
    }

    /**
     * GPX/KML of this find. A share is a publish: blurred by `SharingConfig.publishBlur` (≥ 100 m unless
     * [exactConfirmed]) without note, photo name or serial. A save keeps the user's own copy as asked.
     */
    override fun onExport(format: FindExportFormat, target: ExportTarget, blurMeters: Int, exactConfirmed: Boolean) {
        val find = state.value.find ?: return
        if (!exportingFind.compareAndSet(false, true)) return
        val publish = target == ExportTarget.SHARE
        launchApp(R.string.rec_error_export) {
          try {
            if (publish && publicShareBlocked()) return@launchApp
            val file = withContext(dispatchers.io) {
                RecordsExports.writeFind(files, format, find, blurMeters, zone, publish = publish, exactConfirmed = exactConfirmed)
            }
            when (target) {
                ExportTarget.SHARE -> {
                    emit(RecordsEffect.ShareFile(file, format.mime, subject = find.name))
                    store.markFindShared(findId)
                }
                ExportTarget.SAVE -> emit(RecordsEffect.SaveFile(file, format.mime))
            }
          } finally {
            exportingFind.value = false
          }
        }
    }

    private val exportingFind = MutableStateFlow(false)

    internal companion object {
        /** Indicative isotope hint of a stored spectrum (background-subtracted when possible). */
        fun classify(sp: SpectrumSnapshot, bg: SpectrumSnapshot?): IsotopeHint? = runCatching {
            val live = SpectrumSeriesFactory.liveTime(sp)
            if (live <= 0 || sp.counts.isEmpty()) return null
            val data = SpectrumSeriesFactory.data(sp) ?: return null
            val bgData = bg?.takeIf { it.counts.size == sp.counts.size }?.let { SpectrumSeriesFactory.data(it) }
            IsotopeClassifier.classify(bgData?.let { data.subtractBackground(it) } ?: data)
        }.getOrNull()
    }
}

package app.fieldtick.ui.live

import android.os.SystemClock
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.fieldtick.FieldTickApp
import app.fieldtick.data.db.FindVisibility
import app.fieldtick.data.db.visibility
import app.fieldtick.model.coroutines.runCatchingCancellable
import app.fieldtick.ui.records.RecordsServices
import app.fieldtick.ui.records.RecordsStore
import java.io.File
import java.io.InputStream
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the quick-capture panel shows of the find it is open for (read live from the database). */
data class QuickFind(
    val id: Long,
    val wallMs: Long,
    /** Stored name; blank while the user has not named it (the panel then shows the default name). */
    val name: String,
    val photos: Int,
    val visibility: FindVisibility,
    /** Peak dose rate captured with the find, µSv/h. */
    val peakDoseRate: Double,
)

/** The panel's state: the find plus what the panel itself knows (its number, whether Undo is still on offer, voice notes saved). */
data class QuickCaptureUi(
    val find: QuickFind,
    /** The 1-based find number of the recording when it was marked ("Find #3 saved"). */
    val number: Int,
    val voiceNotes: Int,
    val undoAvailable: Boolean,
)

/** One-shot results the Live screen turns into snackbars. */
sealed interface QuickCaptureEvent {
    data object Undone : QuickCaptureEvent
    data object UndoFailed : QuickCaptureEvent
    /** [reason] is for debug logs only: it can contain an internal path and is never shown. */
    data class PhotoFailed(val reason: String?) : QuickCaptureEvent
    data object PhotoFindGone : QuickCaptureEvent
}

/** The snackbar text of [e]: a string resource and its format arguments (never a hard-coded English word). */
internal fun quickCaptureEventMessage(e: QuickCaptureEvent): Pair<Int, List<String>> = when (e) {
    QuickCaptureEvent.Undone -> app.fieldtick.R.string.ft_live_find_undone to emptyList()
    QuickCaptureEvent.UndoFailed -> app.fieldtick.R.string.ft_live_find_undo_failed to emptyList()
    is QuickCaptureEvent.PhotoFailed -> app.fieldtick.R.string.ft_live_photo_failed to emptyList()
    QuickCaptureEvent.PhotoFindGone -> app.fieldtick.R.string.rec_error_photo_find_gone to emptyList()
}

/** What the panel needs from storage (the Records store in the app; a fake in tests). */
interface QuickCapturePorts {
    fun observeFind(id: Long): Flow<QuickFind?>
    fun observeVoiceNotes(id: Long): Flow<Int>

    /** Sets the name and keeps the find's own note (watch, earbud and rock finds already carry one). */
    suspend fun rename(id: Long, name: String)

    /** One explicit visibility choice for one find (Records store: also tells the group). */
    suspend fun setVisibility(id: Long, visibility: FindVisibility)
    suspend fun addPhoto(id: Long, photo: File): Boolean

    /** Deletes a find just marked (the engine also fixes its survey counters). */
    suspend fun undo(id: Long): Boolean

    /** The panel for [id] closed (or switched to another find), after its last edit was saved: the group may get it now. */
    fun panelClosed(id: Long) {}
}

/**
 * State of the quick-capture panel on Live: open for one find at a time, every edit saved at once (the name after a
 * short pause, so a group is not told about every keystroke), Undo for [undoWindowMs] after marking. The find id and
 * mark time live in [savedState], so rotation and process death bring the panel back for the same find (it closes
 * when that find no longer exists).
 *
 * [writeScope] runs the saves, so one made just as the screen goes away still completes.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class QuickCaptureViewModel(
    private val savedState: SavedStateHandle,
    private val ports: QuickCapturePorts,
    private val writeScope: CoroutineScope,
    /** Monotonic clock in ms (survives a process restart, not a reboot). */
    private val nowMs: () -> Long = SystemClock::elapsedRealtime,
    private val newPhotoFile: (extension: String) -> File = { error("no photo store") },
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val nameDebounceMs: Long = NAME_DEBOUNCE_MS,
) : ViewModel() {

    private val findId = savedState.getStateFlow(KEY_ID, NONE)
    private val markedAt = savedState.getStateFlow(KEY_MARKED_AT, 0L)
    private val number = savedState.getStateFlow(KEY_NUMBER, 0)
    private val undoWindow = MutableStateFlow(UNDO_WINDOW_MS)
    private val _events = Channel<QuickCaptureEvent>(Channel.BUFFERED)
    val events: Flow<QuickCaptureEvent> = _events.receiveAsFlow()

    /** The name typed but not saved yet, with the find it belongs to. */
    private var pending: Pair<Long, String>? = null
    private var pendingJob: Job? = null

    private val undoAvailable: Flow<Boolean> = combine(findId, markedAt, undoWindow, ::Triple).flatMapLatest { (id, at, window) ->
        flow {
            val left = at + window - nowMs()
            if (id == NONE || left <= 0) {
                emit(false)
            } else {
                emit(true)
                delay(left)
                emit(false)
            }
        }
    }.distinctUntilChanged()

    /** Null while the panel is closed. */
    val ui: StateFlow<QuickCaptureUi?> = findId.flatMapLatest { id ->
        if (id == NONE) {
            flowOf(null)
        } else {
            combine(ports.observeFind(id), ports.observeVoiceNotes(id), undoAvailable, number) { find, voice, undo, n ->
                find?.let { QuickCaptureUi(it, n, voice, undo) }
            }.onEach { if (it == null) closeNow(id) }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** The id the panel is open for (also when nothing collects [ui] yet). */
    val openFindId: Long? get() = findId.value.takeIf { it != NONE }

    /** The Undo window, stretched by the accessibility timeout setting by the host. */
    fun setUndoWindow(ms: Long) { undoWindow.value = ms.coerceAtLeast(UNDO_WINDOW_MS) }

    /** A find was marked on Live: open (or switch) the panel to it. Saves the name typed for the find shown before. */
    fun open(id: Long, findNumber: Int) {
        val before = findId.value
        if (before != id) closed(before, flush())
        savedState[KEY_ID] = id
        savedState[KEY_NUMBER] = findNumber
        savedState[KEY_MARKED_AT] = nowMs()
    }

    /** Done / Back: saves what was typed and closes. */
    fun close() {
        closed(findId.value, flush())
        savedState[KEY_ID] = NONE
    }

    /** Tells the group side the panel for [id] is done once [saving] (the last name) is written. */
    private fun closed(id: Long, saving: Job?) {
        if (id == NONE) return
        writeScope.launch {
            saving?.join()
            runCatching { ports.panelClosed(id) }
        }
    }

    private fun closeNow(id: Long) {
        // The find is gone (deleted elsewhere): nothing to save, nothing to show.
        if (findId.value == id) {
            if (pending?.first == id) { pending = null; pendingJob?.cancel() }
            savedState[KEY_ID] = NONE
        }
    }

    /** Typing in the name field: saved after a short pause, at once when the panel closes, switches or is left. */
    fun onNameChange(text: String) {
        val id = findId.value.takeIf { it != NONE } ?: return
        pending = id to text
        pendingJob?.cancel()
        pendingJob = viewModelScope.launch {
            delay(nameDebounceMs)
            flush()
        }
    }

    /** Writes the name typed so far, now. */
    fun flush(): Job? {
        val (id, text) = pending ?: return null
        pending = null
        pendingJob?.cancel()
        return writeScope.launch { runCatchingCancellable { ports.rename(id, text.trim()) } }
    }

    /**
     * Who can see the find. A single find is an explicit choice (the "share older finds?" question is only asked when
     * several finds change at once), so this writes straight away; the Records store tells the group.
     */
    fun onSetVisibility(visibility: FindVisibility) {
        val id = findId.value.takeIf { it != NONE } ?: return
        writeScope.launch { runCatchingCancellable { ports.setVisibility(id, visibility) } }
    }

    /** Undo (delete the find) while [QuickCaptureUi.undoAvailable]; closes the panel. */
    fun undo() {
        val id = findId.value.takeIf { it != NONE } ?: return
        if (nowMs() >= markedAt.value + undoWindow.value) return
        pending = null
        pendingJob?.cancel()
        savedState[KEY_ID] = NONE
        writeScope.launch {
            val ok = runCatchingCancellable { ports.undo(id) }.getOrDefault(false)
            _events.trySend(if (ok) QuickCaptureEvent.Undone else QuickCaptureEvent.UndoFailed)
        }
    }

    /** A camera capture for [forFind] finished into [file] (the find asked for it, whichever find the panel shows now). */
    fun onPhotoCaptured(forFind: Long, file: File, success: Boolean) {
        writeScope.launch {
            if (!success || !withContext(io) { file.exists() && file.length() > 0L }) {
                withContext(io) { file.delete() }
                return@launch
            }
            attach(forFind, file)
        }
    }

    /** A picked image: copied into the photo directory (the picker grant is temporary), then attached to [forFind]. */
    fun onPhotoPicked(forFind: Long, mime: String?, open: () -> InputStream?) {
        writeScope.launch {
            val file = runCatchingCancellable {
                withContext(io) {
                    val ext = when (mime?.lowercase()) {
                        "image/png" -> "png"
                        "image/webp" -> "webp"
                        "image/heic", "image/heif" -> "heic"
                        else -> "jpg"
                    }
                    val f = newPhotoFile(ext)
                    val input = open() ?: error("cannot open the picked image")
                    try {
                        input.use { i -> f.outputStream().use { o -> i.copyTo(o) } }
                    } catch (e: Throwable) {
                        f.delete(); throw e
                    }
                    if (f.length() == 0L) { f.delete(); error("empty image") }
                    f
                }
            }.getOrElse { _events.trySend(QuickCaptureEvent.PhotoFailed(it.message)); return@launch }
            attach(forFind, file)
        }
    }

    private suspend fun attach(id: Long, file: File) {
        val ok = runCatchingCancellable { ports.addPhoto(id, file) }.getOrElse {
            withContext(io) { file.delete() }
            _events.trySend(QuickCaptureEvent.PhotoFailed(it.message)); return
        }
        if (!ok) {
            withContext(io) { file.delete() }
            _events.trySend(QuickCaptureEvent.PhotoFindGone)
        }
    }

    override fun onCleared() {
        flush()
        super.onCleared()
    }

    companion object {
        const val UNDO_WINDOW_MS = 10_000L
        const val NAME_DEBOUNCE_MS = 500L
        private const val NONE = -1L
        private const val KEY_ID = "quickCapture.findId"
        private const val KEY_MARKED_AT = "quickCapture.markedAt"
        private const val KEY_NUMBER = "quickCapture.number"

        fun factory(app: FieldTickApp): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val deps = RecordsServices.get(app)
                QuickCaptureViewModel(
                    savedState = createSavedStateHandle(),
                    ports = RecordsQuickCapturePorts(deps.store, undo = { app.graph.commands.undoFind(it) }, panelClosed = { app.graph.groupFeedSink.release(it) }),
                    writeScope = app.graph.appScope,
                    newPhotoFile = { ext -> deps.files.newPhotoFile("find", ext) },
                )
            }
        }
    }
}

/** [QuickCapturePorts] over the Records store, so the group hears about every change like an edit on the find screen. */
internal class RecordsQuickCapturePorts(
    private val store: RecordsStore,
    private val undo: suspend (Long) -> Boolean,
    /** Ends the group's hold on the find's first send (see GroupFeedSink.release). */
    private val panelClosed: (Long) -> Unit = {},
) : QuickCapturePorts {
    override fun observeFind(id: Long): Flow<QuickFind?> = store.observeFind(id).map { row ->
        row?.find?.let { QuickFind(it.id, it.wallMs, it.name, it.photoPaths.size, it.visibility, it.peakDoseRate) }
    }

    override fun observeVoiceNotes(id: Long): Flow<Int> = store.observeVoiceNotes(id).map { it.size }

    override suspend fun rename(id: Long, name: String) {
        val note = store.observeFind(id).first()?.find?.note ?: return
        store.renameFind(id, name, note)
    }

    override suspend fun setVisibility(id: Long, visibility: FindVisibility) = store.setFindVisibility(listOf(id), visibility)
    override suspend fun addPhoto(id: Long, photo: File) = store.addPhoto(id, photo)
    override suspend fun undo(id: Long) = undo.invoke(id)
    override fun panelClosed(id: Long) = panelClosed.invoke(id)
}

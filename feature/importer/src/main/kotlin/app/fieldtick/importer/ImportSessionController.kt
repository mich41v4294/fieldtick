package app.fieldtick.importer

import android.content.ContentResolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Pure coordinator for staging, sniffing, previewing, updating options, and importing one or more
 * shared files with per-item error isolation. Easily driven from a ViewModel or directly in tests.
 */
class ImportSessionController(
    private val ingestion: SafeIngestion,
    private val registry: ImportRegistry,
    private val strings: ImportStrings,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val _state = MutableStateFlow(ImportHubUiState())
    val state: StateFlow<ImportHubUiState> = _state.asStateFlow()

    /**
     * Inspection and import runs are serialised: a second share arriving while a big first file is still being copied
     * (or imported) waits for it instead of overwriting its queue and deleting staged files under a running handler.
     */
    private val runLock = Mutex()

    /** Bumped by [clearAndCleanup]: a running loop that sees a newer epoch stops and does not write state. */
    @Volatile private var epoch = 0

    /** Staged files whose cleanup was requested while a run was active (deleted when the run ends). */
    private val deferredCleanup = ConcurrentLinkedQueue<StagedImportFile>()

    private fun cleanupStaged(items: List<ImportQueueItem>) {
        for (item in items) item.staged?.let { runCatching { ingestion.cleanup(it) } }
    }

    private suspend fun <T> serialised(block: suspend () -> T): T = runLock.withLock {
        try {
            block()
        } finally {
            while (true) deferredCleanup.poll()?.let { runCatching { ingestion.cleanup(it) } } ?: break
        }
    }

    /** Ingests and inspects incoming URIs from an Android Intent. Never fails the whole batch on one bad item. */
    suspend fun inspectUris(resolver: ContentResolver, incoming: List<IncomingImportUri>) {
        if (incoming.isEmpty()) return
        serialised { inspectUrisLocked(resolver, incoming) }
    }

    private suspend fun inspectUrisLocked(resolver: ContentResolver, incoming: List<IncomingImportUri>) {
        val myEpoch = epoch
        cleanupStaged(_state.value.items) // the previous queue is replaced: drop its staged copies
        // Another app decides how many URIs it sends: take a bounded batch and tell the user about the rest.
        val uris = incoming.take(ImportSizeCaps.MAX_FILES_PER_SHARE)
        val skipped = incoming.size - uris.size
        val placeholders = uris.mapIndexed { idx, inc ->
            ImportQueueItem(
                id = "uri-${idx}-${UUID.randomUUID().toString().take(8)}",
                displayName = inc.uri.lastPathSegment.orEmpty(),
                status = ImportItemStatus.Inspecting,
            )
        }
        _state.update { it.copy(items = placeholders, isInspecting = true, finished = false, progressFraction = null, skippedOverLimit = skipped) }

        val updated = ArrayList<ImportQueueItem>(placeholders.size)
        for ((idx, inc) in uris.withIndex()) {
            val base = placeholders[idx]
            val item = withContext(io) {
                inspectOne(base.id, base.displayName) {
                    ingestion.copyFromUri(resolver, inc.uri, inc.declaredMime)
                }
            }
            if (epoch != myEpoch) { // cleared while this file was being copied: it is in nobody's queue
                cleanupStaged(listOf(item))
                return
            }
            updated += item
            _state.update { st ->
                st.copy(
                    items = st.items.map { if (it.id == base.id) item else it },
                    progressFraction = (idx + 1).toFloat() / uris.size.toFloat(),
                )
            }
        }
        _state.update { it.copy(items = updated, isInspecting = false, progressFraction = null) }
    }

    /** Ingests and inspects already-staged files (useful for tests or in-app pickers). */
    suspend fun inspectFiles(stagedList: List<StagedImportFile>) {
        if (stagedList.isEmpty()) return
        serialised { inspectFilesLocked(stagedList) }
    }

    private suspend fun inspectFilesLocked(stagedList: List<StagedImportFile>) {
        val myEpoch = epoch
        val placeholders = stagedList.map {
            ImportQueueItem(id = it.id, displayName = it.displayName, staged = it, status = ImportItemStatus.Inspecting)
        }
        _state.update { it.copy(items = placeholders, isInspecting = true, finished = false, progressFraction = null) }

        val updated = ArrayList<ImportQueueItem>(stagedList.size)
        for ((idx, staged) in stagedList.withIndex()) {
            val item = withContext(io) {
                inspectOne(staged.id) { staged }
            }
            if (epoch != myEpoch) {
                cleanupStaged(listOf(item))
                return
            }
            updated += item
            _state.update { st ->
                st.copy(
                    items = st.items.map { if (it.id == staged.id) item else it },
                    progressFraction = (idx + 1).toFloat() / stagedList.size.toFloat(),
                )
            }
        }
        _state.update { it.copy(items = updated, isInspecting = false, progressFraction = null) }
    }

    private suspend fun inspectOne(id: String, fallbackName: String = "", acquire: () -> StagedImportFile): ImportQueueItem {
        var staged: StagedImportFile? = null
        var handlerId: String? = null
        var kind = ImportKind.UNKNOWN
        return try {
            staged = acquire()
            val match = registry.resolve(staged)
            handlerId = match.handler.id
            kind = match.handler.kind
            val preview = match.handler.preview(staged)
            val initialOptions = when (preview) {
                is ImportPreview.Image -> ImportOptions(
                    stripImageExif = preview.stripExifDefault,
                    newFindName = preview.fileName.substringBeforeLast('.'),
                )
                is ImportPreview.AppSettings -> ImportOptions(
                    selectedAppSettingsSections = preview.sectionsPresent.ifEmpty { ImportOptions.APP_SETTINGS_SECTIONS },
                )
                is ImportPreview.Spectrum -> ImportOptions(
                    importSpectrumBackground = preview.hasBackground,
                    markSpectrumAsBackground = preview.backgroundOnly,
                )
                else -> ImportOptions()
            }
            ImportQueueItem(
                id = id,
                displayName = staged.displayName,
                staged = staged,
                handlerId = handlerId,
                kind = kind,
                preview = preview,
                options = initialOptions,
                status = ImportItemStatus.Ready,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: ImportException) {
            val sec = e.code == ImportErrorCode.UNSAFE_ZIP_PATH ||
                e.code == ImportErrorCode.ZIP_BOMB ||
                e.code == ImportErrorCode.XML_ENTITY_FORBIDDEN
            ImportQueueItem(
                id = id,
                displayName = staged?.displayName ?: fallbackName,
                staged = staged,
                handlerId = handlerId,
                kind = kind,
                status = ImportItemStatus.Failed(
                    reason = e.message,
                    errorCode = e.code,
                    securityViolation = sec,
                ),
            )
        } catch (e: OutOfMemoryError) {
            ImportQueueItem(
                id = id,
                displayName = staged?.displayName ?: fallbackName,
                staged = staged,
                handlerId = handlerId,
                kind = kind,
                status = ImportItemStatus.Failed(
                    reason = strings.get(R.string.imp_msg_inspect_oom),
                    errorCode = ImportErrorCode.OUT_OF_MEMORY,
                ),
            )
        } catch (e: Exception) {
            ImportQueueItem(
                id = id,
                displayName = staged?.displayName ?: fallbackName,
                staged = staged,
                handlerId = handlerId,
                kind = kind,
                status = ImportItemStatus.Failed(
                    reason = (e as? ImportException)?.message ?: strings.get(R.string.imp_msg_inspect_failed),
                    errorCode = ImportErrorCode.CORRUPT_FILE,
                ),
            )
        }
    }

    /** Updates per-item user options (e.g. EXIF strip toggle, find picker, section selection). */
    fun updateOptions(itemId: String, transform: (ImportOptions) -> ImportOptions) {
        _state.update { st ->
            st.copy(
                items = st.items.map { item ->
                    if (item.id == itemId) item.copy(options = transform(item.options)) else item
                },
            )
        }
    }

    /** Imports every ready, allowed item sequentially with progress and per-item error isolation. */
    suspend fun importAllReady() = serialised { importAllReadyLocked() }

    private suspend fun importAllReadyLocked() {
        val myEpoch = epoch
        val snapshot = _state.value.items
        val targets = snapshot.filter { it.canImport }
        if (targets.isEmpty()) return

        _state.update { it.copy(isImporting = true, progressFraction = 0f) }
        val handlersById = registry.all().associateBy { it.id }

        for ((idx, item) in targets.withIndex()) {
            if (epoch != myEpoch) return // cleared: stop before touching a file that is about to be deleted
            _state.update { st ->
                st.items.map {
                    if (it.id != item.id) it else it.copy(
                        status = ImportItemStatus.Importing,
                        // The preview keeps its summary layer (metadata only, but still state) alive.
                        // Drop it while importing so the BLOB bytes the handler reads do not peak on
                        // top of it; the handler reuses the small summary captured during preview
                        // instead of re-parsing, and the Importing card does not render the preview.
                        preview = null,
                    )
                }.let { st.copy(items = it) }
            }
            val resultStatus = withContext(io) {
                val staged = item.staged
                val handler = item.handlerId?.let { handlersById[it] }
                if (staged == null || handler == null) {
                    ImportItemStatus.Failed(strings.get(R.string.imp_msg_no_handler), ImportErrorCode.UNSUPPORTED_FORMAT)
                } else {
                    try {
                        when (val r = handler.import(staged, item.options)) {
                            is ImportResult.Success -> ImportItemStatus.Done(r)
                            is ImportResult.Failure -> ImportItemStatus.Failed(
                                reason = r.reason,
                                securityViolation = r.securityViolation,
                            )
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: OutOfMemoryError) {
                        ImportItemStatus.Failed(
                            reason = strings.get(R.string.imp_msg_import_oom),
                            errorCode = ImportErrorCode.OUT_OF_MEMORY,
                        )
                    } catch (e: Exception) {
                        ImportItemStatus.Failed((e as? ImportException)?.message ?: strings.get(R.string.imp_msg_import_failed), ImportErrorCode.CORRUPT_FILE)
                    }
                }
            }
            if (epoch != myEpoch) return
            _state.update { st ->
                st.copy(
                    items = st.items.map { if (it.id == item.id) it.copy(status = resultStatus) else it },
                    progressFraction = (idx + 1).toFloat() / targets.size.toFloat(),
                )
            }
        }
        if (epoch == myEpoch) _state.update { it.copy(isImporting = false, finished = true, progressFraction = 1f) }
    }

    /** Cleans up all staged cache files and resets the queue. */
    fun clearAndCleanup() {
        epoch++
        val current = _state.value.items
        if (runLock.isLocked) {
            // A handler may be reading these files right now: delete them when the run has stopped.
            current.forEach { item -> item.staged?.let { deferredCleanup.add(it) } }
        } else {
            cleanupStaged(current)
        }
        _state.value = ImportHubUiState()
    }
}

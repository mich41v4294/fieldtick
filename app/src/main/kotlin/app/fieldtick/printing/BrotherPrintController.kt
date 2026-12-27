package app.fieldtick.printing

import app.fieldtick.brother.BitImage
import app.fieldtick.brother.BrotherException
import app.fieldtick.brother.BrotherFailure
import app.fieldtick.brother.BrotherMedia
import app.fieldtick.brother.BrotherMedias
import app.fieldtick.brother.BrotherModel
import app.fieldtick.brother.BrotherPrinterClient
import app.fieldtick.brother.LinkKind
import app.fieldtick.brother.LoadedMedia
import app.fieldtick.brother.PrintOptions
import app.fieldtick.brother.PrinterLink
import app.fieldtick.brother.RasterPage
import app.fieldtick.prefs.UiPrefsStore
import app.fieldtick.qr.label.BrotherLabelRenderer
import app.fieldtick.qr.label.LabelContent
import app.fieldtick.sessions.model.BrotherBatchOptions
import app.fieldtick.sessions.model.BrotherJobUi
import app.fieldtick.sessions.model.BrotherPrinterUi
import app.fieldtick.sessions.model.LabelPrintPort
import app.fieldtick.sessions.model.PrinterReadiness
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Prints sample labels on the user's Brother printers and remembers what the label sheet shows. One batch at a time:
 * every label is its own job (so each is cut, and a failure leaves exactly the labels done so far), with progress in
 * [job]. A failed batch waits for the user: retry, skip the label, switch to the stock that is loaded, or stop.
 * Only ever talks to printers the user configured, only when asked to.
 */
class BrotherPrintController(
    private val store: BrotherPrinterStore,
    private val links: BrotherLinks,
    private val prefs: UiPrefsStore,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /** Rasterises one label for a printer and stock (the exact bitmap shown in the preview). Swapped in tests. */
    private val rasterize: (BrotherModel, BrotherMedia, LabelContent, Boolean) -> BitImage = { model, media, label, rotate ->
        BrotherLabelRenderer.render(model, media, label, rotate).head
    },
    /** Opens a link; swapped in tests. */
    private val openLink: (BrotherPrinter) -> PrinterLink = links::open,
    /** Pause after a label sent to a printer that does not confirm completion, so the next job does not overlap it. */
    private val unconfirmedPauseMs: Long = 2_500,
    /** Where "Add a printer" goes; supplied lazily so the navigation host can register it without building this class. */
    private val openPrintersHandler: () -> (() -> Unit)? = { null },
) : LabelPrintPort {

    private val readiness = MutableStateFlow<Map<String, PrinterReadiness>>(emptyMap())

    override val printers: StateFlow<List<BrotherPrinterUi>> = combine(store.printers, store.defaultId, readiness) { list, def, ready ->
        list.map { p ->
            BrotherPrinterUi(
                id = p.id, name = p.name, model = p.model, link = p.link, address = p.address, defaultMediaId = p.defaultMediaId,
                readiness = ready[p.id] ?: PrinterReadiness.Unknown, rotate180 = p.rotate180, isDefault = p.id == def || (def == null && list.size == 1),
            )
        }.sortedByDescending { it.isDefault }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    private val _job = MutableStateFlow<BrotherJobUi>(BrotherJobUi.Idle)
    override val job: StateFlow<BrotherJobUi> = _job

    override val fieldsMask: StateFlow<Int> = prefs.prefs.map { it.labelFieldsMask }
        .stateIn(scope, SharingStarted.Eagerly, app.fieldtick.model.SettingsRegistry.UiDefaults.LABEL_FIELDS_MASK)

    override fun setFieldsMask(mask: Int) {
        scope.launch { prefs.update { it.copy(labelFieldsMask = mask) } }
    }

    override fun openPrinters() { openPrintersHandler()?.invoke() }

    override fun requiredPermissions(printerId: String): List<String> = store.get(printerId)?.let(links::missingPermissions).orEmpty()

    // ---- status ----

    override fun refreshStatus(printerId: String) {
        val printer = store.get(printerId) ?: return
        if (busy()) return
        if (readiness.value[printerId] == PrinterReadiness.Checking) return
        // Without the permission there is nothing to ask: show why, do not try.
        links.missingPermissions(printer).takeIf { it.isNotEmpty() }?.let {
            val kind = if (printer.link == LinkKind.WIFI_TCP) app.fieldtick.brother.PermissionKind.LOCAL_NETWORK else app.fieldtick.brother.PermissionKind.BLUETOOTH
            setReadiness(printerId, PrinterReadiness.Unreachable(BrotherFailure.PermissionDenied(kind)))
            return
        }
        setReadiness(printerId, PrinterReadiness.Checking)
        scope.launch(io) {
            setReadiness(printerId, queryReadiness(printer))
        }
    }

    internal fun queryReadiness(printer: BrotherPrinter): PrinterReadiness = try {
        val status = client(printer).queryStatus()
        when {
            status == null -> if (printer.link == LinkKind.BLUETOOTH_SPP) PrinterReadiness.Unreachable(BrotherFailure.NoStatus) else PrinterReadiness.NoStatus
            else -> {
                val loaded = status.loadedMedia(printer.model)
                PrinterReadiness.Ready(
                    loaded = (loaded as? LoadedMedia.Known)?.media,
                    loadedWidthMm = if (loaded is LoadedMedia.Unknown) loaded.widthMm else status.mediaWidthMm.takeIf { loaded !is LoadedMedia.None } ?: 0,
                    errors = status.errors - app.fieldtick.brother.BrotherError.PRINTER_IN_USE,
                    batteryPercent = status.batteryPercent,
                )
            }
        }
    } catch (e: BrotherException) {
        PrinterReadiness.Unreachable(e.failure)
    } catch (e: Exception) {
        // Anything else (a stack or OEM Bluetooth quirk) must not crash the app from the app scope, nor leave the
        // printer stuck on "Checking" (which also refuses every later refresh).
        PrinterReadiness.Unreachable(BrotherFailure.Unreachable(e.message ?: e.javaClass.simpleName))
    }

    // Atomic read-modify-write: status checks of different printers finish on different IO threads at the same time.
    private fun setReadiness(id: String, r: PrinterReadiness) {
        readiness.update { it + (id to r) }
    }

    // ---- batch printing ----

    private class Batch(val printer: BrotherPrinter, var media: BrotherMedia, val labels: List<LabelContent>, val options: BrotherBatchOptions, var next: Int = 0, var unconfirmed: Boolean = false)

    // All batch control goes through [lock]: a double tap, a permission callback next to a tap or a second "Try again"
    // must never start a second batch (two sockets to one printer, interleaved bytes, duplicated or skipped labels).
    private val lock = Any()
    private var batch: Batch? = null
    private var runJob: Job? = null
    @Volatile private var activeLink: PrinterLink? = null
    @Volatile private var stopped = false

    private fun busy() = runJob?.isActive == true || _job.value is BrotherJobUi.Running

    override fun print(printerId: String, mediaId: String, labels: List<LabelContent>, options: BrotherBatchOptions) {
        synchronized(lock) {
            val printer = store.get(printerId) ?: return
            val media = BrotherMedias.byId(mediaId)?.takeIf { it.isSupportedBy(printer.model) } ?: return
            if (labels.isEmpty() || busy()) return
            batch = Batch(printer, media, labels, options)
            start()
        }
    }

    override fun resume(mediaId: String?) {
        synchronized(lock) {
            val b = batch ?: return
            if (busy()) return
            mediaId?.let { id -> BrotherMedias.byId(id)?.takeIf { it.isSupportedBy(b.printer.model) }?.let { b.media = it } }
            start()
        }
    }

    override fun skipFailed() {
        synchronized(lock) {
            val b = batch ?: return
            if (busy()) return
            b.next++
            start()
        }
    }

    override fun cancel() {
        synchronized(lock) {
            stopped = true
            runJob?.cancel()
            runCatching { activeLink?.close() }
            batch = null
            if (_job.value is BrotherJobUi.Running) _job.value = BrotherJobUi.Idle
        }
    }

    override fun clearJob() {
        synchronized(lock) {
            if (!busy()) {
                _job.value = BrotherJobUi.Idle
                batch = null
            }
        }
    }

    /** Must hold [lock]. Marks the job as running *before* the worker starts, so a second request is refused at once. */
    private fun start() {
        val b = batch ?: return
        stopped = false
        if (b.next >= b.labels.size) {
            _job.value = BrotherJobUi.Finished(b.printer.name, b.labels.size, b.unconfirmed)
            batch = null
            return
        }
        val first = b.labels[b.next]
        _job.value = BrotherJobUi.Running(b.printer.name, b.next, b.labels.size, first.name.ifBlank { first.labelId })
        runJob = scope.launch(io) { run(b) }
    }

    private suspend fun run(b: Batch) {
        // A status check of this printer may still be on the wire: let it finish, never two sockets at once.
        kotlinx.coroutines.withTimeoutOrNull(STATUS_WAIT_MS) { while (readiness.value[b.printer.id] == PrinterReadiness.Checking) delay(100) }
        val client = client(b.printer)
        val pt = b.printer.model.family.isPt
        while (b.next < b.labels.size) {
            currentCoroutineContext().ensureActive()
            // A chain job holds up to CHAIN_CHUNK labels (one job, no extra leader between them); a failure resumes at the
            // start of the failed chunk. One by one = a job per label.
            val n = if (b.options.chain) minOf(CHAIN_CHUNK, b.labels.size - b.next) else 1
            val chunk = b.labels.subList(b.next, b.next + n)
            val label = chunk.first()
            val title = label.name.ifBlank { label.labelId }
            _job.value = BrotherJobUi.Running(b.printer.name, b.next, b.labels.size, title)
            val options = PrintOptions(
                autoCut = true, cutAtEnd = true, halfCut = b.options.halfCut && b.printer.model.halfCut,
                // Cut at the end only: QL cuts every n-th page (n = the chunk), PT cuts never between pages (the last page feeds and cuts).
                cutEvery = if (n > 1 && b.options.cutAtEndOnly) (if (pt) 0 else n) else 1,
            )
            try {
                val pages = chunk.map { RasterPage(rasterize(b.printer.model, b.media, it, b.printer.rotate180)) }
                val result = client.print(b.media, pages, options)
                if (!result.confirmed) {
                    b.unconfirmed = true
                    if (b.next + n < b.labels.size) delay(unconfirmedPauseMs)
                }
                b.next += n
            } catch (e: CancellationException) {
                throw e
            } catch (e: BrotherException) {
                if (stopped) return
                _job.value = BrotherJobUi.Failed(b.printer.name, b.next, b.labels.size, title, e.failure, suggestion(e.failure, b.printer.model))
                return
            } catch (e: Exception) {
                if (stopped) return
                _job.value = BrotherJobUi.Failed(b.printer.name, b.next, b.labels.size, title, BrotherFailure.InvalidJob(e.message ?: e.javaClass.simpleName), null)
                return
            }
        }
        _job.value = BrotherJobUi.Finished(b.printer.name, b.labels.size, b.unconfirmed)
        batch = null
        // What is loaded may have changed (the roll ran out, etc.): look again next time the sheet asks.
        readiness.update { it - b.printer.id }
    }

    private companion object {
        const val STATUS_WAIT_MS = 5_000L

        /** Labels per chain job: long enough to save leader paper, short enough that a failure repeats little. */
        const val CHAIN_CHUNK = 10
    }

    private fun suggestion(f: BrotherFailure, model: BrotherModel): BrotherMedia? =
        ((f as? BrotherFailure.WrongMedia)?.loaded as? LoadedMedia.Known)?.media?.takeIf { it.isSupportedBy(model) }

    private fun client(printer: BrotherPrinter) = BrotherPrinterClient(
        printer.model,
        open = { openLink(printer).also { activeLink = it } },
        requireStatus = printer.link == LinkKind.BLUETOOTH_SPP,
    )
}

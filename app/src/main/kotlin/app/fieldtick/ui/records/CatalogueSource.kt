package app.fieldtick.ui.records

import app.fieldtick.data.FindSort
import app.fieldtick.data.RockSort
import app.fieldtick.data.storage.FileStore
import app.fieldtick.sessions.model.Catalogue
import app.fieldtick.sessions.model.CatalogueControls
import app.fieldtick.sessions.model.CatalogueItem
import app.fieldtick.sessions.model.CatalogueUiState
import app.fieldtick.sessions.model.RocksView
import app.fieldtick.sessions.model.SessionsMapper
import app.fieldtick.sessions.model.SpectrumCurve
import app.fieldtick.sessions.sheet.MineralSheetPdf
import app.fieldtick.sessions.sheet.MineralSheetRequest
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.withContext

/**
 * The data side of the rock catalogue (the photo grid of the Rocks tab): which view is showing, the sort / group /
 * filter controls, and the catalogue entries built from finds, their rock measurements and their walks. The entries
 * are only built while the catalogue view is open (a collection of thousands is not mapped for nothing), on the
 * compute dispatcher; filtering and sorting then happen in the UI with the pure functions of [Catalogue].
 *
 * Privacy: the catalogue reads only the user's own finds table. Finds of other group members live in the outing
 * archive until the user keeps them; a kept find carries its origin ([CatalogueItem.fromOthers]) and never prints
 * coordinates.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class CatalogueSource(
    private val store: RecordsStore,
    private val files: FileStore,
    private val dispatchers: RecordsDispatchers,
) {
    val view = MutableStateFlow(RocksView.RANKING)
    val controls = MutableStateFlow(CatalogueControls())

    private val items: Flow<List<CatalogueItem>> = combine(
        store.observeFinds(FindSort.NEWEST),
        store.observeRocks(RockSort.NEWEST, false),
        store.observeSessions(),
        store.settings,
    ) { finds, rocks, sessions, settings ->
        val sessionById = sessions.associate { it.session.id to it.session }
        val findItems = finds.map { row ->
            SessionsMapper.find(RecordsViewModel.withRockScore(row), { n -> RecordsViewModel.photoPath(files, n) }, sessionById[row.find.sessionId], settings.alarm)
        }
        val unlinked = rocks.filter { it.findId == null }.map { SessionsMapper.rock(RecordsViewModel.rockScore(it)) }
        Catalogue.items(findItems, unlinked) { id -> id?.let { sessionById[it]?.name }?.trim().orEmpty() }
    }.flowOn(dispatchers.compute)

    /** The catalogue entries while the catalogue view is open; null while they load; empty when it is closed. */
    private val gated: Flow<List<CatalogueItem>?> = view.map { it == RocksView.CATALOGUE }.distinctUntilChanged().flatMapLatest { on ->
        if (on) items.map<List<CatalogueItem>, List<CatalogueItem>?> { it }.onStart { emit(null) } else flowOf(emptyList())
    }

    /** The current view and the catalogue state. */
    val state: Flow<Pair<RocksView, CatalogueUiState>> = combine(view, controls, gated) { v, c, list ->
        v to CatalogueUiState(items = list.orEmpty(), controls = c, loading = list == null)
    }

    /**
     * The normalised spectrum of a catalogue entry's find for the compare overlay, the detector's latest background
     * subtracted when there is one (like the isotope analysis). Null without a stored spectrum or an energy scale.
     */
    suspend fun spectrumCurve(item: CatalogueItem): SpectrumCurve? = withContext(dispatchers.compute) {
        val sid = item.find.spectrumId ?: return@withContext null
        val sp = store.spectrum(sid) ?: return@withContext null
        val data = SpectrumSeriesFactory.data(sp) ?: return@withContext null
        val bg = if (sp.isBackground) null else sp.keyOrSerial.takeIf { it.isNotBlank() }?.let { store.latestBackground(it) }
        val bgData = bg?.takeIf { it.counts.size == sp.counts.size }?.let { SpectrumSeriesFactory.data(it) }
        val net = runCatching { bgData?.let { data.subtractBackground(it) } }.getOrNull() ?: data
        Catalogue.spectrumCurve(net)
    }
}

/**
 * Turns a [MineralSheetRequest] into a PDF in the export cache and the effect that hands it to the user (print dialog,
 * save-as, share sheet). Runs off the main thread; nothing leaves the phone until the user picks a target.
 */
internal object MineralSheetJobs {
    const val PDF_NAME = "fieldtick-mineral-sheet.pdf"
    const val PDF_MIME = "application/pdf"

    suspend fun run(request: MineralSheetRequest, files: FileStore, io: CoroutineDispatcher): RecordsEffect = withContext(io) {
        require(request.cards.isNotEmpty()) { "no cards" }
        val file = files.newExportFile(PDF_NAME)
        val pages = file.outputStream().use { MineralSheetPdf.writePdf(request.format, request.cards, it) }
        when (request.output) {
            app.fieldtick.sessions.model.LabelOutputKind.PRINT -> RecordsEffect.PrintFile(file, request.format, pages, request.jobName)
            app.fieldtick.sessions.model.LabelOutputKind.SAVE_PDF -> RecordsEffect.SaveFile(file, PDF_MIME, PDF_NAME)
            else -> RecordsEffect.ShareFile(file, PDF_MIME)
        }
    }
}

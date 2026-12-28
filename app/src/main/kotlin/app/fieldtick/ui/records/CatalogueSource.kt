package app.fieldtick.ui.records

import androidx.lifecycle.SavedStateHandle
import app.fieldtick.data.FindSort
import app.fieldtick.data.RockSort
import app.fieldtick.data.storage.FileStore
import app.fieldtick.sessions.model.Catalogue
import app.fieldtick.sessions.model.CatalogueChain
import app.fieldtick.sessions.model.CatalogueControls
import app.fieldtick.sessions.model.CatalogueFilter
import app.fieldtick.sessions.model.CatalogueGroup
import app.fieldtick.sessions.model.CatalogueSort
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
    private val saved: SavedStateHandle = SavedStateHandle(),
) {
    // The view and the controls survive process death (the compare selection in the screen is saved too, and would
    // otherwise be cleared against an empty, gated-off catalogue).
    val view = MutableStateFlow(restoreView())
    val controls = MutableStateFlow(restoreControls())

    fun setView(next: RocksView) {
        view.value = next
        saved[KEY_VIEW] = next.name
    }

    fun setControls(next: CatalogueControls) {
        controls.value = next
        saved[KEY_SORT] = next.sort.name
        saved[KEY_GROUP] = next.group.name
        saved[KEY_QUERY] = next.filter.query
        saved[KEY_CHAINS] = ArrayList(next.filter.chains.map { it.name })
        saved[KEY_SITE] = next.filter.site
        saved[KEY_PHOTO] = next.filter.withPhotoOnly
        saved[KEY_SIGNIFICANT] = next.filter.significantOnly
    }

    private fun restoreView(): RocksView =
        saved.get<String>(KEY_VIEW)?.let { n -> RocksView.entries.firstOrNull { it.name == n } } ?: RocksView.RANKING

    private fun restoreControls(): CatalogueControls {
        val d = CatalogueControls()
        return CatalogueControls(
            filter = CatalogueFilter(
                query = saved.get<String>(KEY_QUERY).orEmpty(),
                chains = saved.get<ArrayList<String>>(KEY_CHAINS).orEmpty().mapNotNull { n -> CatalogueChain.entries.firstOrNull { it.name == n } }.toSet(),
                site = saved.get<String>(KEY_SITE),
                withPhotoOnly = saved.get<Boolean>(KEY_PHOTO) ?: false,
                significantOnly = saved.get<Boolean>(KEY_SIGNIFICANT) ?: false,
            ),
            sort = saved.get<String>(KEY_SORT)?.let { n -> CatalogueSort.entries.firstOrNull { it.name == n } } ?: d.sort,
            group = saved.get<String>(KEY_GROUP)?.let { n -> CatalogueGroup.entries.firstOrNull { it.name == n } } ?: d.group,
        )
    }

    private val items: Flow<List<CatalogueItem>> = combine(
        store.observeFinds(FindSort.NEWEST),
        store.observeRocks(RockSort.NEWEST, false),
        store.observeSessions(),
        // Only the alarm settings matter here: a settings edit elsewhere must not re-map every find.
        store.settings.map { it.alarm }.distinctUntilChanged(),
    ) { finds, rocks, sessions, alarm ->
        val sessionById = sessions.associate { it.session.id to it.session }
        val findItems = finds.map { row ->
            SessionsMapper.find(RecordsViewModel.withRockScore(row), { n -> RecordsViewModel.photoPath(files, n) }, sessionById[row.find.sessionId], alarm)
        }
        val unlinked = rocks.filter { it.findId == null }.map { SessionsMapper.rock(RecordsViewModel.rockScore(it)) }
        Catalogue.items(findItems, unlinked) { id -> id?.let { sessionById[it]?.name }?.trim().orEmpty() }
    }.flowOn(dispatchers.compute)

    private companion object {
        const val KEY_VIEW = "catalogue.view"
        const val KEY_SORT = "catalogue.sort"
        const val KEY_GROUP = "catalogue.group"
        const val KEY_QUERY = "catalogue.query"
        const val KEY_CHAINS = "catalogue.chains"
        const val KEY_SITE = "catalogue.site"
        const val KEY_PHOTO = "catalogue.photo"
        const val KEY_SIGNIFICANT = "catalogue.significant"
    }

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

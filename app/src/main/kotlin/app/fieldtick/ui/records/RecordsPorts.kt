package app.fieldtick.ui.records

import app.fieldtick.prefs.SharedPreferencesKeyValueStore
import app.fieldtick.prefs.PrefsFiles
import app.fieldtick.prefs.KeyValueStore
import android.content.Context
import androidx.annotation.StringRes
import app.fieldtick.engine.SurveyCommands
import app.fieldtick.engine.SurveyState
import app.fieldtick.engine.Spectrum
import app.fieldtick.signal.spectrum.KuthGeometry
import app.fieldtick.signal.spectrum.Series
import app.fieldtick.sessions.model.FindOrder
import app.fieldtick.sessions.model.RockOrder
import app.fieldtick.spectrum.SpectrumSource
import app.fieldtick.spectrum.SpectrumUiState
import app.fieldtick.spectrum.SpectrumViewOptions
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File

/** The detector side of the spectrum screen (a slice of `SurveyCommands` + `SurveyState`). */
interface SpectrumDevice {
    val state: StateFlow<SurveyState>
    suspend fun read(accumulated: Boolean): Result<Spectrum>
    suspend fun reset(): Result<Unit>
    /** Reads the since-reset (or [accumulated]) spectrum from the detector and stores it (engine command). */
    suspend fun saveSnapshot(name: String, isBackground: Boolean, accumulated: Boolean): Result<Long>
}

/** [SpectrumDevice] over the survey engine. */
class EngineSpectrumDevice(
    override val state: StateFlow<SurveyState>,
    private val commands: SurveyCommands,
) : SpectrumDevice {
    override suspend fun read(accumulated: Boolean) = commands.readSpectrum(accumulated)
    override suspend fun reset() = commands.resetSpectrum()
    override suspend fun saveSnapshot(name: String, isBackground: Boolean, accumulated: Boolean) =
        commands.saveSpectrumSnapshot(name, isBackground, accumulated)
}

/** One-shot things a records ViewModel asks its route to do (needs an Activity / UI). */
sealed interface RecordsEffect {
    /** A snackbar. [args] are formatted into the string. */
    data class Message(@param:StringRes val res: Int, val args: List<String> = emptyList()) : RecordsEffect

    /** `ACTION_SEND` of a file in `FileStore.exportsDir` / `photosDir` (granted through the FileProvider). */
    data class ShareFile(val file: File, val mime: String, val subject: String? = null, val text: String? = null) : RecordsEffect

    /** `ACTION_SEND_MULTIPLE` of several files (all of the same [mime]), e.g. label images. */
    data class ShareFiles(val files: List<File>, val mime: String) : RecordsEffect

    /** Android print dialog for a finished label PDF; [format] sets the media size the dialog offers. */
    data class PrintFile(val file: File, val format: app.fieldtick.qr.label.LabelFormat, val pages: Int, val jobName: String? = null) : RecordsEffect

    /** Storage Access Framework "save as": the route asks for a destination and copies [file] there. */
    data class SaveFile(val file: File, val mime: String, val suggestedName: String = file.name) : RecordsEffect

    data class OpenUrl(val url: String) : RecordsEffect
    data class CopyText(val label: String, val text: String) : RecordsEffect

    /** Leave the screen (after a delete). */
    data object Back : RecordsEffect
}

/** Small persisted UI choices of the records screens (survive navigation and process death). */
interface RecordsPrefs {
    val spectrum: StateFlow<SpectrumPrefs>
    fun updateSpectrum(transform: (SpectrumPrefs) -> SpectrumPrefs)
    val findOrder: StateFlow<FindOrder>
    fun setFindOrder(order: FindOrder)
    val rockOrder: StateFlow<Pair<RockOrder, Boolean>>
    fun setRockOrder(order: RockOrder, onlySettled: Boolean)
}

data class SpectrumPrefs(
    val view: SpectrumViewOptions = SpectrumViewOptions(),
    val source: SpectrumSource = SpectrumSource.ACCUMULATED,
    val autoRefreshS: Int = 10,
    /** Snapshot id shown as the compare overlay (shared by the list and the spectrum screen). */
    val compareId: Long? = null,
    /** K/U/Th reference samples, one per line ([app.fieldtick.signal.spectrum.KuthReference.encode]); empty = none. */
    val kuthReferences: String = "",
    val kuthGeometry: KuthGeometry = KuthGeometry.GROUND_2PI,
)

/** In-memory [RecordsPrefs] (tests, previews). */
open class MemoryRecordsPrefs(initial: SpectrumPrefs = SpectrumPrefs()) : RecordsPrefs {
    private val _spectrum = MutableStateFlow(initial)
    private val _findOrder = MutableStateFlow(FindOrder.NEWEST)
    private val _rockOrder = MutableStateFlow(RockOrder.SCORE to false)
    override val spectrum: StateFlow<SpectrumPrefs> = _spectrum.asStateFlow()
    override val findOrder: StateFlow<FindOrder> = _findOrder.asStateFlow()
    override val rockOrder: StateFlow<Pair<RockOrder, Boolean>> = _rockOrder.asStateFlow()

    override fun updateSpectrum(transform: (SpectrumPrefs) -> SpectrumPrefs) {
        _spectrum.update { transform(it) }
        persistSpectrum(_spectrum.value)
    }

    override fun setFindOrder(order: FindOrder) { _findOrder.value = order; persistFindOrder(order) }
    override fun setRockOrder(order: RockOrder, onlySettled: Boolean) {
        _rockOrder.value = order to onlySettled
        persistRockOrder(order, onlySettled)
    }

    protected open fun persistSpectrum(p: SpectrumPrefs) = Unit
    protected open fun persistFindOrder(o: FindOrder) = Unit
    protected open fun persistRockOrder(o: RockOrder, onlySettled: Boolean) = Unit

    protected fun restore(spectrum: SpectrumPrefs, findOrder: FindOrder, rockOrder: RockOrder, onlySettled: Boolean) {
        _spectrum.value = spectrum
        _findOrder.value = findOrder
        _rockOrder.value = rockOrder to onlySettled
    }
}

/** [RecordsPrefs] in a small SharedPreferences file (`records_ui`). */
class SharedRecordsPrefs(private val sp: KeyValueStore) : MemoryRecordsPrefs() {
    constructor(context: Context) : this(SharedPreferencesKeyValueStore.open(context, PrefsFiles.RECORDS_UI))

    init {
        val d = SpectrumViewOptions()
        val view = SpectrumViewOptions(
            yScale = enumOr(sp.getString("sp.yScale", null), d.yScale),
            yUnit = enumOr(sp.getString("sp.yUnit", null), d.yUnit),
            smooth = sp.getBoolean("sp.smooth", d.smooth),
            showBackground = sp.getBoolean("sp.showBackground", d.showBackground),
            subtractBackground = sp.getBoolean("sp.subtract", d.subtractBackground),
            showCompare = sp.getBoolean("sp.showCompare", d.showCompare),
            markers = if (sp.contains("sp.markers")) {
                sp.getStringSet("sp.markers").mapNotNullTo(LinkedHashSet()) { n -> Series.entries.firstOrNull { it.name == n } }
            } else {
                d.markers
            },
            showPeaks = sp.getBoolean("sp.showPeaks", d.showPeaks),
            showRois = sp.getBoolean("sp.showRois", d.showRois),
        )
        val refresh = sp.getInt("sp.autoRefresh", 10).takeIf { it == 0 || it in SpectrumUiState.AutoRefreshChoices } ?: 10
        restore(
            SpectrumPrefs(
                view = view,
                source = enumOr(sp.getString("sp.source", null), SpectrumSource.ACCUMULATED),
                autoRefreshS = refresh,
                compareId = sp.getLong("sp.compare", -1L).takeIf { it > 0 },
                kuthReferences = sp.getString("sp.kuthRefs", null).orEmpty(),
                kuthGeometry = enumOr(sp.getString("sp.kuthGeo", null), KuthGeometry.GROUND_2PI),
            ),
            enumOr(sp.getString("finds.order", null), FindOrder.NEWEST),
            enumOr(sp.getString("rocks.order", null), RockOrder.SCORE),
            sp.getBoolean("rocks.onlySettled", false),
        )
    }

    override fun persistSpectrum(p: SpectrumPrefs) {
        sp.edit {
            putString("sp.yScale", p.view.yScale.name)
            putString("sp.yUnit", p.view.yUnit.name)
            putBoolean("sp.smooth", p.view.smooth)
            putBoolean("sp.showBackground", p.view.showBackground)
            putBoolean("sp.subtract", p.view.subtractBackground)
            putBoolean("sp.showCompare", p.view.showCompare)
            putStringSet("sp.markers", p.view.markers.mapTo(HashSet()) { it.name })
            putBoolean("sp.showPeaks", p.view.showPeaks)
            putBoolean("sp.showRois", p.view.showRois)
            putString("sp.source", p.source.name)
            putInt("sp.autoRefresh", p.autoRefreshS)
            putLong("sp.compare", p.compareId ?: -1L)
            putString("sp.kuthRefs", p.kuthReferences)
            putString("sp.kuthGeo", p.kuthGeometry.name)
        }
    }

    override fun persistFindOrder(o: FindOrder) { sp.edit { putString("finds.order", o.name) } }
    override fun persistRockOrder(o: RockOrder, onlySettled: Boolean) {
        sp.edit {
            putString("rocks.order", o.name)
            putBoolean("rocks.onlySettled", onlySettled)
        }
    }
}

private inline fun <reified E : Enum<E>> enumOr(name: String?, default: E): E =
    name?.let { n -> enumValues<E>().firstOrNull { it.name == n } } ?: default

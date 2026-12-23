package app.fieldtick.ui.detectorinfo

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.fieldtick.FieldTickApp
import app.fieldtick.HandOffCoordinator
import app.fieldtick.HandOffState
import app.fieldtick.detector.Capability
import app.fieldtick.detector.DetectorCommand
import app.fieldtick.detector.DetectorDiagnostics
import app.fieldtick.detector.RestoreReport
import app.fieldtick.detectorinfo.DetectorInfoUiState
import app.fieldtick.detectorinfo.HandOffChange
import app.fieldtick.detectorinfo.HandOffReview
import app.fieldtick.detectorinfo.OfficialAppLauncher
import app.fieldtick.engine.SurveyCommands
import app.fieldtick.engine.SurveyState
import app.fieldtick.model.LinkState
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

/** The vendor-app hand-off as the Detector details screen needs it (production: [HandOffCoordinator]). */
interface HandOffPort {
    val state: StateFlow<HandOffState>
    suspend fun begin(): Result<File>
    /** The user is done in the vendor app: reconnect and compare. */
    fun checkNow()
    suspend fun restore(includeCalibration: Boolean): Result<RestoreReport>
    fun dismiss()
}

fun HandOffCoordinator.asPort(): HandOffPort = object : HandOffPort {
    override val state get() = this@asPort.state
    override suspend fun begin() = this@asPort.begin()
    override fun checkNow() = this@asPort.checkNow()
    override suspend fun restore(includeCalibration: Boolean) = this@asPort.restore(includeCalibration)
    override fun dismiss() = this@asPort.dismiss()
}

/** One-shot effects for [DetectorInfoRoute]. */
sealed interface DetectorInfoEffect {
    /** Released: open the vendor app (or its store page). */
    data class OpenVendorApp(val path: app.fieldtick.detector.FirmwareUpdatePath.VendorApp) : DetectorInfoEffect
    data class Message(val text: String) : DetectorInfoEffect
}

private data class Local(
    val diagnostics: DetectorDiagnostics? = null,
    val loading: Boolean = false,
    val error: String? = null,
    val experimental: Boolean = false,
    val registerQuery: String = "",
    val exportIncludesSerials: Boolean = false,
)

/** The hand-off coordinator's state as the screen's review card. */
internal fun HandOffState.toReview(): HandOffReview? = if (!active && lastRestore == null) null else HandOffReview(
    pending = pending,
    checking = checking,
    firmwareBefore = firmwareBefore,
    firmwareAfter = firmwareAfter,
    changes = changes?.map { HandOffChange(it.key, it.before, it.after, it.restorable, it.calibration) },
    restoring = restoring,
    restoredCount = lastRestore?.written,
    restoreFailures = lastRestore?.problems?.map { "${it.key}: ${it.message ?: it.status.name.lowercase()}" }.orEmpty(),
    error = error,
)

/**
 * "Detector details": runs [DetectorCommand.ReadDiagnostics] through the survey (capability-gated), exposes the
 * firmware card's hand-off to the vendor app and, on return, the settings diff with one-tap restore.
 */
class DetectorInfoViewModel(
    private val survey: StateFlow<SurveyState>,
    private val commands: SurveyCommands,
    private val handOff: HandOffPort,
    private val officialAppInstalled: (String) -> Boolean,
) : ViewModel() {
    private val local = MutableStateFlow(Local())
    private val effects = Channel<DetectorInfoEffect>(Channel.BUFFERED)
    val effect: Flow<DetectorInfoEffect> = effects.receiveAsFlow()

    val state: StateFlow<DetectorInfoUiState> = combine(survey, local, handOff.state) { s, l, h ->
        val connected = connected(s)
        val pkg = (l.diagnostics?.firmware?.updatePath as? app.fieldtick.detector.FirmwareUpdatePath.VendorApp)?.androidPackage
        DetectorInfoUiState(
            diagnostics = l.diagnostics,
            loading = l.loading,
            connected = connected,
            error = l.error,
            experimental = l.experimental,
            experimentalAvailable = s.device?.has(Capability.EXPERIMENTAL_READS) == true,
            registerQuery = l.registerQuery,
            officialAppInstalled = pkg?.let(officialAppInstalled) ?: false,
            exportIncludesSerials = l.exportIncludesSerials,
            handOff = h.toReview(),
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DetectorInfoUiState(loading = true))

    init {
        // Read once per connected detector (and again after a reconnect, e.g. back from the vendor app).
        viewModelScope.launch {
            survey.map { s -> if (connected(s)) s.device?.storageKey else null }.distinctUntilChanged().collect { key ->
                if (key != null) refresh() else local.update { it.copy(loading = false) }
            }
        }
    }

    private fun connected(s: SurveyState) =
        s.isRunning && s.link.state == LinkState.CONNECTED && s.device?.has(Capability.DIAGNOSTICS) == true

    fun refresh() {
        if (!connected(survey.value) || local.value.loading && local.value.diagnostics != null) return
        local.update { it.copy(loading = true, error = null) }
        viewModelScope.launch {
            val r = commands.executeDetector(DetectorCommand.ReadDiagnostics(local.value.experimental))
            local.update { l ->
                r.fold({ l.copy(diagnostics = it, loading = false) }, { e -> l.copy(loading = false, error = e.message ?: e.javaClass.simpleName) })
            }
        }
    }

    fun setExperimental(on: Boolean) {
        local.update { it.copy(experimental = on) }
        refresh()
    }

    fun setRegisterQuery(q: String) = local.update { it.copy(registerQuery = q) }

    fun setExportIncludesSerials(on: Boolean) = local.update { it.copy(exportIncludesSerials = on) }

    /** Settings snapshot → stored → detector released (no auto-reconnect) → open the vendor app. */
    fun handOffToVendorApp(path: app.fieldtick.detector.FirmwareUpdatePath.VendorApp) {
        viewModelScope.launch {
            val r = handOff.begin()
            if (r.isFailure) {
                // Without a snapshot there is nothing to compare later, but the vendor app still needs the detector.
                commands.releaseDetector()
                effects.send(DetectorInfoEffect.Message("Settings snapshot failed: ${r.exceptionOrNull()?.message}"))
            }
            effects.send(DetectorInfoEffect.OpenVendorApp(path))
        }
    }

    fun restore(includeCalibration: Boolean) {
        viewModelScope.launch {
            handOff.restore(includeCalibration)
            refresh()
        }
    }

    fun dismissHandOff() = handOff.dismiss()

    fun checkAfterHandOff() = handOff.checkNow()

    companion object {
        fun factory(app: FieldTickApp): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val g = app.graph
                DetectorInfoViewModel(
                    survey = g.state,
                    commands = g.commands,
                    handOff = g.handOff.asPort(),
                    officialAppInstalled = { pkg -> OfficialAppLauncher.isInstalled(app, pkg) },
                )
            }
        }
    }
}

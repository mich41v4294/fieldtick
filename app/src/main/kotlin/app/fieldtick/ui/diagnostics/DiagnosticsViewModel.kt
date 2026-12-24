package app.fieldtick.ui.diagnostics

import android.net.Uri
import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.fieldtick.FieldTickApp
import app.fieldtick.R
import app.fieldtick.engine.SurveyCommands
import app.fieldtick.engine.SurveyState
import app.fieldtick.session.Target
import app.fieldtick.settings.CaptureFile
import app.fieldtick.settings.DiagnosticsUiState
import app.fieldtick.settings.IntegrationsDiagnosticsUi
import app.fieldtick.ui.integrations.toDiagnosticsUi
import app.fieldtick.ui.connect.AppDetectorMemory
import app.fieldtick.ui.connect.DetectorMemory
import app.fieldtick.ui.connect.TextResolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** One-shot effects the route performs (they need an activity). */
sealed interface DiagnosticsEvent {
    data class Message(val text: String) : DiagnosticsEvent
    data class Share(val uri: Uri, val mimeType: String, val title: String) : DiagnosticsEvent
}

/**
 * Diagnostics: the session log (parsed into levelled lines), record counters, packet rate, raw captures, debug
 * bundle and the developer switches. All file work runs in [DiagnosticsFiles] (IO dispatcher).
 */
class DiagnosticsViewModel(
    private val survey: StateFlow<SurveyState>,
    private val commands: SurveyCommands,
    private val prefs: UiPrefsAccess,
    private val files: DiagnosticsFiles,
    private val memory: DetectorMemory,
    private val clearSessionLog: () -> Unit,
    private val text: TextResolver,
    private val elapsedMs: () -> Long = SystemClock::elapsedRealtime,
    private val wallMs: () -> Long = System::currentTimeMillis,
    tickMs: Long = 1_000,
    private val integrationStatus: Flow<IntegrationsDiagnosticsUi?> = kotlinx.coroutines.flow.flowOf(null),
) : ViewModel() {

    private val captures = MutableStateFlow<List<CaptureFile>>(emptyList())
    private val exporting = MutableStateFlow(false)
    private val meter = PacketRateMeter()
    private val events = Channel<DiagnosticsEvent>(Channel.BUFFERED)
    val effects: Flow<DiagnosticsEvent> = events.receiveAsFlow()

    private val ticker = flow {
        while (true) {
            emit(Unit)
            delay(tickMs)
        }
    }

    private val logLines = survey.map { it.log }.distinctUntilChanged().map { lines ->
        DiagnosticsLogic.parse(lines, wallMs()).map { line ->
            AudioDiagnosticMessages.localize(line.message, text)?.let { localized -> line.copy(message = localized) } ?: line
        }
    }

    private val rate = combine(survey.map { DiagnosticsLogic.realTimeCount(it) }, ticker) { count, _ -> meter.update(elapsedMs(), count) }
        .distinctUntilChanged()

    val state: StateFlow<DiagnosticsUiState> = combine(
        combine(logLines, survey.map { it.device?.recordCounts.orEmpty() }.distinctUntilChanged(), rate) { l, c, r -> Triple(l, c, r) },
        captures,
        prefs.prefs,
        exporting,
        integrationStatus,
    ) { (log, counts, pps), caps, p, exp, integ ->
        DiagnosticsUiState(
            log = log,
            recordCounts = counts,
            captures = caps,
            capturing = p.rawCapture,
            simulatorEnabled = p.simulatorEnabled,
            developerMode = p.developerMode,
            exportingBundle = exp,
            packetsPerSecond = pps,
            integrationStatus = integ,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DiagnosticsUiState())

    init {
        refreshCaptures()
    }

    private fun message(id: Int, vararg args: Any) { events.trySend(DiagnosticsEvent.Message(text.get(id, *args))) }

    private fun failed(e: Throwable) =
        message(R.string.ft_setup_failed, e.message?.takeIf { it.isNotBlank() } ?: text.get(R.string.ft_setup_error_unknown))

    /** Runs [block], reporting failures as a snackbar (cancellation propagates). */
    private fun launchSafely(block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed(e)
            }
        }
    }

    fun refreshCaptures() = launchSafely { captures.value = files.listCaptures() }

    /** After the route copied the text to the clipboard (Android 13+ shows its own confirmation). */
    fun onLogCopied(showMessage: Boolean) { if (showMessage) message(R.string.ft_setup_diag_copied) }

    fun clearLog() {
        clearSessionLog()
        message(R.string.ft_setup_diag_cleared)
    }

    /** Log text as copied for a bug report: identifiers hashed, positions removed (see [DebugRedactor]). */
    fun redactForSharing(text: String): String = runCatching { files.redactor().text(text) }.getOrDefault("")

    fun shareCapture(name: String) = launchSafely {
        val uri = files.shareUri(name)
        events.trySend(DiagnosticsEvent.Share(uri, "text/plain", text.get(R.string.ft_setup_diag_share_capture)))
    }

    fun exportCapture(name: String, target: Uri) = launchSafely {
        files.copyTo(name, target)
        message(R.string.ft_setup_diag_capture_exported)
    }

    fun deleteCapture(name: String) = launchSafely {
        if (files.delete(name)) message(R.string.ft_setup_diag_capture_deleted)
        captures.value = files.listCaptures()
    }

    fun setCapture(enabled: Boolean) = launchSafely { prefs.update { it.copy(rawCapture = enabled) } }

    fun setDeveloperMode(enabled: Boolean) = launchSafely { prefs.update { it.copy(developerMode = enabled) } }

    /** Turning the simulator off also stops a simulator survey and forgets it as the remembered target. */
    fun setSimulator(enabled: Boolean) = launchSafely {
        prefs.update { it.copy(simulatorEnabled = enabled) }
        if (!enabled) {
            val s = survey.value
            val wasRunning = s.isRunning && s.target == Target.Simulator
            if (wasRunning) commands.stop()
            if (memory.savedTarget() == Target.Simulator) memory.clearSimulator()
            if (wasRunning) message(R.string.ft_setup_diag_sim_stopped)
        }
    }

    /** A PII-redacted bug-report ZIP: log, safe state summary, device registers and allow-listed settings. */
    fun exportBundle() {
        if (exporting.value) return
        exporting.value = true
        viewModelScope.launch {
            try {
                val s = survey.value
                val p = prefs.prefs.first()
                val r = files.redactor()
                val settingsJson = runCatching { r.settings(files.settingsSnapshot()) }.getOrElse { "{\"error\":\"settings unavailable\"}" }
                val texts = linkedMapOf(
                    "README.txt" to "FieldTick bug report\n\n" + r.text(files.appInfo()) + "\n" + PRIVACY_NOTE,
                    "log.txt" to r.text(s.log.joinToString("\n")),
                    "state.txt" to DiagnosticsLogic.stateDump(s, r),
                    "device.txt" to r.text(deviceText(s, r)),
                    "settings.json" to settingsJson,
                    "ui_prefs.txt" to r.text(p.toString()),
                )
                val uri = files.writeBundle(texts)
                message(R.string.ft_setup_diag_bundle_ready)
                events.trySend(DiagnosticsEvent.Share(uri, "application/zip", text.get(R.string.ft_setup_diag_share_bundle)))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed(e)
            } finally {
                exporting.value = false
            }
        }
    }

    private fun deviceText(s: SurveyState, r: DebugRedactor): String = buildString {
        appendLine("target=${DiagnosticsLogic.target(s.target, r)}")
        val d = s.device
        if (d == null) {
            appendLine("no detector info")
        } else {
            appendLine("driver=${d.driverId} vendor=${d.vendor} simulated=${d.simulated} doseRateDerived=${d.doseRateDerived}")
            appendLine("model=${d.model} serial=${r.serial(d.serial)} firmware=${d.firmware} (${d.firmwareBuild})")
            appendLine("capabilities=${d.capabilities?.supported?.sorted()?.joinToString(",")}")
            appendLine("cpsPerMicroSvH=${d.cpsPerMicroSvH} configSource=${d.configSource}")
            appendLine("battery=${d.batteryPct} charging=${d.charging} temperatureC=${d.temperatureC} deviceDoseMicroSv=${d.deviceDoseMicroSv}")
            appendLine("incompleteBuffers=${d.incompleteBuffers}")
            appendLine("recordCounts=${d.recordCounts}")
            val r = d.alarmRegisters
            if (r == null) {
                appendLine("registers: not read")
            } else {
                val a = r.settings
                appendLine("soundSources=${a?.soundSources} vibrationSources=${a?.vibrationSources}")
                appendLine("soundOn=${a?.soundOn} vibrationOn=${a?.vibrationOn}")
                appendLine("doseRateLevels=${a?.doseRateLevelsMicroSvH} µSv/h")
                appendLine("backupAlarmsWritten=${r.backupAlarmsWritten} error=${r.error}")
            }
        }
        appendLine("link=${s.link.copy(lastError = s.link.lastError?.let(r::text))}")
    }

    companion object {
        /** What the bundle leaves out (README.txt); the UI text says the same in en/cs/sk. */
        const val PRIVACY_NOTE: String =
            "Privacy: no locations, altitudes, notes, names, photos, email addresses or phone numbers. " +
                "Raw captures are omitted. Detector serials, Bluetooth addresses, network hosts and watch ids " +
                "are replaced by salted hashes (the same within this install). Settings are limited to a " +
                "non-personal allow-list. App and hardware versions are included for reproduction.\n"

        fun factory(app: FieldTickApp): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val g = app.graph
                DiagnosticsViewModel(
                    survey = g.state,
                    commands = g.commands,
                    prefs = g.uiPrefs.access(),
                    files = AppDiagnosticsFiles(app),
                    memory = AppDetectorMemory(app),
                    clearSessionLog = { g.session.clearLog() },
                    text = TextResolver.of(app.resources),
                    integrationStatus = g.integrations.status.map { it.toDiagnosticsUi() },
                )
            }
        }
    }
}

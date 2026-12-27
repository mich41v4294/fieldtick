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
import app.fieldtick.crash.CrashReportsAccess
import app.fieldtick.crash.NoCrashReports
import app.fieldtick.crash.WatchCrashFetch
import app.fieldtick.model.crash.CrashScrubber
import app.fieldtick.model.crash.CrashRecord
import app.fieldtick.settings.CaptureFile
import app.fieldtick.settings.CrashReportUi
import app.fieldtick.settings.DiagnosticsUiState
import app.fieldtick.settings.IntegrationsDiagnosticsUi
import app.fieldtick.ui.integrations.toDiagnosticsUi
import app.fieldtick.ui.connect.AppDetectorMemory
import app.fieldtick.ui.connect.DetectorMemory
import app.fieldtick.ui.connect.TextResolver
import app.fieldtick.feedback.GitHubReportFlow
import app.fieldtick.feedback.GitHubReportState
import app.fieldtick.feedback.issueFacts
import app.fieldtick.feedback.saveZipToDownloads
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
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
    private val crash: CrashReportsAccess = NoCrashReports,
    githubFlow: ((CoroutineScope) -> GitHubReportFlow)? = null,
) : ViewModel() {
    private val github: GitHubReportFlow? = githubFlow?.invoke(viewModelScope)
    private val githubIdle = MutableStateFlow<GitHubReportState>(GitHubReportState.Idle)
    /** Progress of Report on GitHub (save the ZIP, then the prefilled form); the route shows the dialog. */
    val githubState: StateFlow<GitHubReportState> = github?.state ?: githubIdle

    /** Saves the bug-report ZIP to Downloads, then offers the prefilled GitHub bug form. */
    fun reportOnGitHub() { github?.start() }

    fun dismissGitHub() { github?.dismiss() }

    private val captures = MutableStateFlow<List<CaptureFile>>(emptyList())
    private val exporting = MutableStateFlow(false)
    private val sharingCrash = MutableStateFlow(false)
    private val crashList = MutableStateFlow<List<CrashRecord>>(emptyList())
    /** Crash records on the connected watch (fetched when Diagnostics opens); empty when none or unreachable. */
    private val watchCrashList = MutableStateFlow<List<CrashReportUi>>(emptyList())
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
        combine(integrationStatus, crashList, sharingCrash, watchCrashList) { integ, crashes, sharing, watch ->
            CrashPart(integ, crashes, sharing, watch)
        },
    ) { (log, counts, pps), caps, p, exp, part ->
        val (integ, crashes, sharingCrashes, watchCrashes) = part
        DiagnosticsUiState(
            log = log,
            recordCounts = counts,
            captures = caps,
            capturing = p.rawCapture,
            simulatorEnabled = p.simulatorEnabled,
            simulatorHotspots = p.simulatorHotspots,
            developerMode = p.developerMode,
            experimentalDetectors = p.experimentalDetectors,
            exportingBundle = exp,
            packetsPerSecond = pps,
            integrationStatus = integ,
            crashReports = (crashes.map { CrashReportUi(it.name, it.timeMs, it.kind, it.summary) } + watchCrashes)
                .sortedByDescending { it.timeMs },
            crashPromptEnabled = p.crashPrompt,
            sharingCrashReports = sharingCrashes,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DiagnosticsUiState())

    init {
        refreshCaptures()
        refreshCrashReports()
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

    fun setSimulatorHotspots(enabled: Boolean) = launchSafely { prefs.update { it.copy(simulatorHotspots = enabled) } }

    fun setDeveloperMode(enabled: Boolean) = launchSafely { prefs.update { it.copy(developerMode = enabled) } }

    fun setExperimentalDetectors(enabled: Boolean) = launchSafely { prefs.update { it.copy(experimentalDetectors = enabled) } }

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

    /** A PII-redacted bug-report ZIP: log, safe state summary, device registers, allow-listed settings, crash records. */
    fun exportBundle() {
        if (exporting.value) return
        exporting.value = true
        viewModelScope.launch {
            try {
                val uri = BugReport.write(survey.value, prefs.prefs.first(), files, crash)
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

    /** Stored crash reports, shared as part of a bug report ZIP (the user picks the destination in the share sheet). */
    fun shareCrashReports() {
        if (sharingCrash.value) return
        sharingCrash.value = true
        viewModelScope.launch {
            try {
                val uri = BugReport.write(survey.value, prefs.prefs.first(), files, crash)
                crash.markSeen()
                events.trySend(DiagnosticsEvent.Share(uri, "application/zip", text.get(R.string.ft_crash_share_title)))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed(e)
            } finally {
                sharingCrash.value = false
            }
        }
    }

    fun deleteCrashReports() = launchSafely {
        crash.deleteAll()
        crashList.value = crash.list()
        // The watch is asked too (it may be out of range: then its records stay until the next Delete all).
        val watchHad = watchCrashList.value.isNotEmpty()
        if (watchHad) {
            if (crash.deleteWatchCrashes()) {
                watchCrashList.value = emptyList()
                message(R.string.ft_crash_deleted)
            } else {
                message(R.string.ft_crash_deleted_watch_failed)
            }
        } else {
            message(R.string.ft_crash_deleted)
        }
    }

    fun setCrashPrompt(enabled: Boolean) = launchSafely { prefs.update { it.copy(crashPrompt = enabled) } }

    fun refreshCrashReports() {
        launchSafely {
            crash.prepare()
            crashList.value = crash.list()
        }
        // The watch answers within about 3 s; the phone's own records are already on screen by then.
        launchSafely {
            watchCrashList.value = when (val f = crash.watchCrashes()) {
                WatchCrashFetch.Unreachable -> emptyList()
                is WatchCrashFetch.Reply -> f.report.records.map {
                    CrashReportUi(it.name, it.timeMs, it.kind, CrashScrubber.message(it.text.lineSequence().firstOrNull().orEmpty().removePrefix("summary="), 200), fromWatch = true)
                }
            }
        }
    }

    private data class CrashPart(
        val integ: IntegrationsDiagnosticsUi?,
        val crashes: List<CrashRecord>,
        val sharing: Boolean,
        val watch: List<CrashReportUi>,
    )

    companion object {
        /** What the bundle leaves out (README.txt); the UI text says the same in en/cs/sk. */
        const val PRIVACY_NOTE: String =
            "Privacy: no locations, altitudes, notes, names, photos, email addresses or phone numbers. " +
                "Raw captures are omitted. Detector serials, Bluetooth addresses, network hosts and watch ids " +
                "are replaced by salted hashes (the same within this install). Settings are limited to a " +
                "non-personal allow-list. App and hardware versions are included for reproduction. " +
                "If the app crashed, crashes.txt holds the stored crash records (stack traces, no personal data).\n"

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
                    crash = app.crashReports,
                    githubFlow = { scope ->
                        val files = AppDiagnosticsFiles(app)
                        val prefs = g.uiPrefs.access()
                        GitHubReportFlow(
                            scope,
                            buildZip = { BugReport.write(g.state.value, prefs.prefs.first(), files, app.crashReports) },
                            saveZip = { zip -> saveZipToDownloads(app, zip) },
                            facts = { issueFacts(app, g.state.value) },
                        )
                    },
                )
            }
        }
    }
}

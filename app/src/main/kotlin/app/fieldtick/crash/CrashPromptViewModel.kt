package app.fieldtick.crash

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.fieldtick.FieldTickApp
import app.fieldtick.model.coroutines.runCatchingCancellable
import app.fieldtick.model.crash.CrashPrompt
import app.fieldtick.ui.diagnostics.AppDiagnosticsFiles
import app.fieldtick.ui.diagnostics.BugReport
import app.fieldtick.ui.diagnostics.UiPrefsAccess
import app.fieldtick.ui.diagnostics.access
import app.fieldtick.feedback.GitHubReportFlow
import app.fieldtick.feedback.GitHubReportState
import app.fieldtick.feedback.issueFacts
import app.fieldtick.feedback.saveZipToDownloads
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

data class CrashPromptState(val visible: Boolean = false, val busy: Boolean = false, val failed: Boolean = false)

/**
 * The "FieldTick closed unexpectedly last time" prompt. It appears at most once per launch, only for crash records
 * the user has not been told about, and never when "Don't ask again" is set. Nothing is sent anywhere: Report on GitHub
 * saves the bug-report ZIP and offers the prefilled issue form; Share builds the ZIP and opens the system share sheet.
 */
class CrashPromptViewModel(
    private val reports: CrashReportsAccess,
    private val prefs: UiPrefsAccess,
    /** Builds the "Report on GitHub" flow (save the ZIP, then open the prefilled bug form); null in tests that skip it. */
    githubFlow: ((CoroutineScope) -> GitHubReportFlow)? = null,
    private val buildReport: suspend () -> Uri,
) : ViewModel() {
    private val github: GitHubReportFlow? = githubFlow?.invoke(viewModelScope)
    private val idle = MutableStateFlow<GitHubReportState>(GitHubReportState.Idle)
    /** Progress of Report on GitHub; the host shows its dialog even after the card is gone. */
    val githubState: StateFlow<GitHubReportState> = github?.state ?: idle

    private val _state = MutableStateFlow(CrashPromptState())
    val state: StateFlow<CrashPromptState> = _state

    private val shareEvents = Channel<Uri>(Channel.BUFFERED)
    /** The ZIP to hand to the share sheet. */
    val shares: Flow<Uri> = shareEvents.receiveAsFlow()

    init {
        viewModelScope.launch {
            try {
                reports.prepare()
                val enabled = prefs.prefs.first().crashPrompt
                if (CrashPrompt.shouldShow(reports.unseenCount(), dontAskAgain = !enabled, shownThisProcess = reports.promptShown)) {
                    reports.promptShown = true
                    _state.value = CrashPromptState(visible = true)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Never let reporting trouble disturb the app.
            }
        }
    }

    fun share() {
        if (_state.value.busy) return
        _state.value = CrashPromptState(visible = true, busy = true)
        viewModelScope.launch {
            try {
                val uri = buildReport()
                reports.markSeen()
                shareEvents.trySend(uri)
                _state.value = CrashPromptState()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _state.value = CrashPromptState(visible = true, failed = true)
            }
        }
    }

    /** Primary action: save the bug-report ZIP, then offer the prefilled GitHub form. */
    fun reportOnGitHub() {
        val flow = github ?: return
        _state.value = CrashPromptState()
        viewModelScope.launch { runCatchingCancellable { reports.markSeen() } }
        flow.start()
    }

    fun dismissGitHub() { github?.dismiss() }

    fun notNow() = dismiss(disable = false)

    fun dontAskAgain() = dismiss(disable = true)

    private fun dismiss(disable: Boolean) {
        _state.value = CrashPromptState()
        viewModelScope.launch {
            runCatching {
                reports.markSeen()
                if (disable) prefs.update { it.copy(crashPrompt = false) }
                // Declining the prompt makes the one-time "Report it on GitHub" tip in Settings eligible.
                else prefs.update { it.copy(appStarts = maxOf(it.appStarts, 3)) }
            }
        }
    }

    companion object {
        fun factory(app: FieldTickApp): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val g = app.graph
                val files = AppDiagnosticsFiles(app)
                val prefs = g.uiPrefs.access()
                val build: suspend () -> Uri = { BugReport.write(g.state.value, prefs.prefs.first(), files, app.crashReports) }
                CrashPromptViewModel(
                    app.crashReports, prefs,
                    githubFlow = { scope ->
                        GitHubReportFlow(
                            scope, build, { zip -> saveZipToDownloads(app, zip) },
                            { issueFacts(app, g.state.value, summary = "FieldTick closed unexpectedly (crash report).") },
                            title = "FieldTick closed unexpectedly",
                        )
                    },
                    buildReport = build,
                )
            }
        }
    }
}

@file:OptIn(ExperimentalMaterial3Api::class)

package app.fieldtick.ui.detectoradd

import app.fieldtick.designsystem.FtAlertDialog
import app.fieldtick.designsystem.FtSnackbarHost
import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.fieldtick.R
import app.fieldtick.app
import app.fieldtick.crash.shareZip
import app.fieldtick.feedback.GitHubReportDialog
import app.fieldtick.feedback.GitHubReportFlow
import app.fieldtick.feedback.GitHubReportState
import app.fieldtick.feedback.issueFacts
import app.fieldtick.feedback.openBugForm
import app.fieldtick.feedback.openInBrowser
import app.fieldtick.feedback.saveZipToDownloads
import app.fieldtick.model.feedback.GitHubIssues
import app.fieldtick.model.feedback.IssueKind
import app.fieldtick.ui.connect.rememberBluetoothGate
import app.fieldtick.ui.device.showGateMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.fieldtick.designsystem.FtDialogConfirmButton
import app.fieldtick.designsystem.FtDialogDismissButton

/** Hosts "Request support for a detector": Android permissions, GitHub hand-off, clipboard, share and navigation effects. */
@Composable
fun DetectorRequestRoute(
    onBack: () -> Unit,
    onOpenConnect: () -> Unit = {},
) {
    val context = LocalContext.current
    val resources = androidx.compose.ui.platform.LocalResources.current
    val vm: DetectorRequestViewModel = viewModel(factory = DetectorRequestViewModel.factory(context.app))
    val state by vm.state.collectAsStateWithLifecycle()
    val currentState by rememberUpdatedState(state)
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val back by rememberUpdatedState(onBack)
    val openConnect by rememberUpdatedState(onOpenConnect)
    val noBrowser = stringResource(R.string.ft_gh_no_browser)
    val noApp = stringResource(R.string.ft_setup_no_app)
    val copied = stringResource(R.string.dreq_summary_copied)
    val shareTitle = stringResource(R.string.dreq_share_title)
    val unknown = stringResource(R.string.dreq_unknown)
    val gate = rememberBluetoothGate { message -> scope.launch { showGateMessage(snackbar, context, message) } }
    
    var showLeave by remember { mutableStateOf(false) }
    // The GitHub hand-off in progress: the current capture, or a request that was saved for later.
    var flow by remember { mutableStateOf<GitHubReportFlow?>(null) }
    var flowSaved by remember { mutableStateOf<SavedRequest?>(null) }
    val flowState by (flow?.state ?: remember { kotlinx.coroutines.flow.MutableStateFlow<GitHubReportState>(GitHubReportState.Idle) })
        .collectAsStateWithLifecycle()

    fun leave() {
        vm.startOver()
        back()
    }

    fun requestBack() {
        if (!vm.back()) {
            if (DetectorRequestLogic.needsLeaveConfirmation(currentState)) showLeave = true else leave()
        }
    }

    fun requestCancel() {
        if (DetectorRequestLogic.needsLeaveConfirmation(currentState)) showLeave = true else leave()
    }

    LaunchedEffect(vm) {
        vm.effects.collect { event ->
            when (event) {
                is DetectorRequestEvent.Message -> launch { snackbar.showSnackbar(event.text) }
                DetectorRequestEvent.OpenConnect -> { vm.startOver(); back(); openConnect() }
                DetectorRequestEvent.OpenBugForm -> {
                    val st = currentState
                    val model = st.precheck.let { (it as? SupportCheckResult.Supported)?.entry?.displayName }.orEmpty()
                    if (!context.openBugForm("Detector $model does not work".trim(), "Supported detector $model is not working.".trim())) {
                        launch { snackbar.showSnackbar(noBrowser) }
                    }
                }
            }
        }
    }

    fun githubFlow(written: WrittenCapture) = GitHubReportFlow(
        scope = scope,
        buildZip = { written.uri },
        saveZip = { saveZipToDownloads(context, it) },
        facts = { DetectorRequestReport.facts(issueFacts(context, null), currentState) },
        kind = IssueKind.DETECTOR,
    )

    val actions = remember(vm, gate) {
        object : DetectorRequestActions {
            override fun onTransport(t: RequestTransport) = vm.setTransport(t)
            override fun onQuery(q: String) = vm.setQuery(q)
            override fun onConsent(on: Boolean) = vm.setConsent(on)
            override fun onContinueAnyway() = vm.continueAnyway()
            override fun onConnectSupported() = vm.connectSupported()
            override fun onEnableExperimental() = vm.enableExperimental()
            override fun onBugForSupported() = vm.requestBugForm()
            override fun onContinue() {
                val st = currentState
                val t = st.transport
                // The scan needs Bluetooth permission and an enabled adapter; ask before the discovery starts.
                if (st.step == RequestStep.START && (t == RequestTransport.BLE || t == RequestTransport.SPP || t == RequestTransport.NOT_SURE)) {
                    gate.run(requireAdapter = true) { vm.continueFlow() }
                } else vm.continueFlow()
            }
            override fun onRescan() {
                val t = currentState.transport
                if (t == RequestTransport.BLE || t == RequestTransport.SPP || t == RequestTransport.NOT_SURE) gate.run(requireAdapter = true) { vm.rescan() } else vm.rescan()
            }
            override fun onPick(c: RequestCandidate) = vm.pick(c)
            override fun onDismissKnown() = vm.dismissKnown()
            override fun onKnownDifferent() = vm.knownIsDifferent()
            override fun onSkipListening() = vm.skipListening()
            override fun onRetryCapture() = vm.retryCapture()
            override fun onMark(action: GuidedAction?, note: String) = vm.addMarker(action, note)
            override fun onToggleGroup(g: CaptureGroup) = vm.toggleGroup(g)
            override fun onNote(s: String) = vm.setNote(s)
            override fun onRetryZip() = vm.retryZip()
            override fun onReportOnGitHub() {
                val w = currentState.written ?: return
                flowSaved = null
                flow = githubFlow(w).also { it.start() }
            }
            override fun onShare() {
                val w = currentState.written ?: return
                if (context.shareZip(w.uri, shareTitle)) vm.markReported() else scope.launch { snackbar.showSnackbar(noApp) }
            }
            override fun onCopySummary() {
                val st = currentState
                val f = DetectorRequestReport.facts(issueFacts(context, null), st)
                fun clean(v: String) = GitHubIssues.sanitise(v).ifBlank { unknown }
                val text = resources.getString(
                    R.string.dreq_summary_text,
                    clean(f.detectorModel), clean(f.detectorFirmware), clean(f.transportOption), clean(f.capabilities), clean(f.appVersion),
                )
                val clip = context.getSystemService(ClipboardManager::class.java)
                clip?.setPrimaryClip(ClipData.newPlainText(resources.getString(R.string.dreq_title), text))
                scope.launch { snackbar.showSnackbar(copied) }
            }
            override fun onSaveLater() = vm.saveForLater()
            override fun onSearchDupes() {
                val st = currentState
                val url = GitHubIssues.searchUrl(DetectorRequestLogic.displayModel(st.facts, st.selected, st.query))
                if (!context.openInBrowser(url)) scope.launch { snackbar.showSnackbar(noBrowser) }
            }
            override fun onSendSaved(r: SavedRequest) {
                flowSaved = r
                flow = GitHubReportFlow(
                    scope = scope,
                    buildZip = {
                        withContext(Dispatchers.IO) {
                            val files = context.app.graph.dataAsync().files
                            val copy = files.newExportFile(r.zipName)
                            r.file.copyTo(copy, overwrite = true)
                            files.uriFor(copy)
                        }
                    },
                    saveZip = { saveZipToDownloads(context, it) },
                    facts = { DetectorRequestReport.facts(issueFacts(context, null), r) },
                    kind = IssueKind.DETECTOR,
                ).also { it.start() }
            }
            override fun onDeleteSaved(id: String) = vm.deleteSaved(id)
            override fun onOpenMyIssues() {
                if (!context.openInBrowser(GitHubIssues.myIssuesUrl())) scope.launch { snackbar.showSnackbar(noBrowser) }
            }
            override fun onOpenIssue() {
                if (!context.openInBrowser(GitHubIssues.newIssueUrl(IssueKind.DETECTOR))) scope.launch { snackbar.showSnackbar(noBrowser) }
            }
            override fun onAnother() = vm.startOver()
            override fun onDone() = leave()
            override fun onCancel() = requestCancel()
        }
    }

    BackHandler(onBack = ::requestBack)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.dreq_title)) },
                navigationIcon = {
                    IconButton(onClick = ::requestBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.ft_setup_back))
                    }
                },
            )
        },
        snackbarHost = { FtSnackbarHost(snackbar) },
    ) { padding ->
        Box(Modifier.padding(padding).consumeWindowInsets(padding).fillMaxSize()) {
            DetectorRequestScreen(state, actions)
        }
    }

    GitHubReportDialog(
        state = flowState,
        detectorRequest = true,
        onDismiss = { flow?.dismiss() },
        onNoBrowser = { scope.launch { snackbar.showSnackbar(noBrowser) } },
        onOpened = {
            flowSaved?.let { vm.savedRequestSent(it.id) } ?: vm.markReported()
            flowSaved = null
            flow?.dismiss()
        },
    )

    if (showLeave) {
        FtAlertDialog(
            onDismissRequest = { showLeave = false },
            title = { Text(stringResource(R.string.dreq_leave_title)) },
            text = { Text(stringResource(R.string.dreq_leave_body)) },
            confirmButton = { FtDialogConfirmButton(onClick = { showLeave = false; leave() }, destructive = true) { Text(stringResource(R.string.dreq_leave_discard)) } },
            dismissButton = { FtDialogDismissButton(onClick = { showLeave = false }) { Text(stringResource(R.string.dreq_leave_keep)) } },
        )
    }
}

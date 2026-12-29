@file:OptIn(ExperimentalMaterial3Api::class)

package app.fieldtick.ui.diagnostics

import app.fieldtick.designsystem.FtSnackbarHost
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.fieldtick.R
import app.fieldtick.app
import app.fieldtick.session.Target
import app.fieldtick.settings.DiagnosticsActions
import app.fieldtick.settings.ui.DiagnosticsScreen
import app.fieldtick.ui.connect.rememberBluetoothGate
import app.fieldtick.ui.connect.rememberCompanionLinker
import app.fieldtick.ui.connect.startActivitySafely
import app.fieldtick.ui.debug.DebugActions
import app.fieldtick.ui.debug.DebugScreen
import app.fieldtick.ui.device.showGateMessage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Diagnostics (log, record counts, captures, debug bundle, developer switches). CONTRACT. */
/** Developer alarm test: the simulator's count rate is multiplied by this for this many seconds. */
private const val SPIKE_FACTOR = 50.0
private const val SPIKE_SECONDS = 30.0

@Composable
fun DiagnosticsRoute(
    onBack: () -> Unit,
    onOpenDebug: () -> Unit,
    onOpenDetectorDetails: () -> Unit = {},
    onOpenDetectorRequest: () -> Unit = {},
) {
    val context = LocalContext.current
    val vm: DiagnosticsViewModel = viewModel(factory = DiagnosticsViewModel.factory(context.app))
    val state by vm.state.collectAsStateWithLifecycle()
    val survey by context.app.graph.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val back by rememberUpdatedState(onBack)
    val detectorRequest by rememberUpdatedState(onOpenDetectorRequest)
    var exportName by rememberSaveable { mutableStateOf<String?>(null) }
    val noApp = stringResource(R.string.ft_setup_no_app)
    val noBrowser = stringResource(R.string.ft_gh_no_browser)
    val linkLossStarted = stringResource(R.string.ft_setup_diag_link_loss_started)
    val linkLossNone = stringResource(R.string.ft_setup_diag_link_loss_none)
    // Simulator fault tools (link loss, dose spike) are for debug builds only.
    val debuggable = (context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
    val spikeStarted = stringResource(R.string.ft_setup_diag_spike_started)
    val scope = androidx.compose.runtime.rememberCoroutineScope()

    val createDocument = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val name = exportName
        exportName = null
        if (uri != null && name != null) vm.exportCapture(name, uri)
    }

    LaunchedEffect(vm) {
        vm.effects.collect { e ->
            when (e) {
                is DiagnosticsEvent.Message -> launch { snackbar.showSnackbar(e.text) }
                is DiagnosticsEvent.Share -> {
                    val send = Intent(Intent.ACTION_SEND)
                        .setType(e.mimeType)
                        .putExtra(Intent.EXTRA_STREAM, e.uri)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    // ClipData carries the read grant through the chooser to the picked app.
                    send.clipData = ClipData.newRawUri(e.title, e.uri)
                    val chooser = app.fieldtick.ui.share.ShareChooser.create(context, send, e.title)
                    if (!context.startActivitySafely(chooser)) launch { snackbar.showSnackbar(noApp) }
                }
            }
        }
    }
    LifecycleResumeEffect(vm) {
        vm.refreshCaptures()
        onPauseOrDispose { }
    }

    var showBtDebug by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    if (showBtDebug) {
        BluetoothDebugDialog(
            onDismiss = { showBtDebug = false },
            onContinue = { showBtDebug = false; vm.exportBundle() },
        )
    }
    val actions = remember(vm) {
        object : DiagnosticsActions {
            override fun onBack() = back()
            override fun onCopyLog(text: String) {
                val cm = context.getSystemService(ClipboardManager::class.java)
                // Usually pasted into a bug report: same redaction as the debug bundle (serial, MAC, positions).
                cm?.setPrimaryClip(ClipData.newPlainText("FieldTick log", vm.redactForSharing(text)))
                // Android 13+ confirms clipboard writes itself.
                vm.onLogCopied(showMessage = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU)
            }
            override fun onClearLog() = vm.clearLog()
            override fun onShareCapture(name: String) = vm.shareCapture(name)
            override fun onExportCapture(name: String) {
                exportName = name
                runCatching { createDocument.launch(name) }.onFailure { exportName = null }
            }
            override fun onDeleteCapture(name: String) = vm.deleteCapture(name)
            override fun onCaptureChange(enabled: Boolean) = vm.setCapture(enabled)
            override fun onExportDebugBundle() {
                // A Bluetooth LE detector dropped: first offer the guide to the system Bluetooth logs.
                if (BluetoothDebugPrompt.offerBeforeExport(context.app.graph.state.value.link)) showBtDebug = true else vm.exportBundle()
            }
            override fun onSimulatorChange(enabled: Boolean) = vm.setSimulator(enabled)
            override fun onDeveloperModeChange(enabled: Boolean) = vm.setDeveloperMode(enabled)
            override fun onSimulatorHotspotsChange(enabled: Boolean) = vm.setSimulatorHotspots(enabled)
            override fun onSimulateLinkLoss() {
                val g = context.app.graph
                if (!g.session.setSimulatorSilent(true)) {
                    scope.launch { snackbar.showSnackbar(linkLossNone) }
                    return
                }
                scope.launch { snackbar.showSnackbar(linkLossStarted) }
                g.appScope.launch {
                    delay(20_000)
                    g.session.setSimulatorSilent(false)
                }
            }
            override fun onSimulateDoseSpike() {
                if (!context.app.graph.session.injectSimulatorSpike(SPIKE_FACTOR, SPIKE_SECONDS)) {
                    scope.launch { snackbar.showSnackbar(linkLossNone) }
                    return
                }
                scope.launch { snackbar.showSnackbar(spikeStarted) }
            }
            override fun onExperimentalDetectorsChange(enabled: Boolean) = vm.setExperimentalDetectors(enabled)
            override fun onReportOnGitHub() = vm.reportOnGitHub()
            override fun onShareCrashReports() = vm.shareCrashReports()
            override fun onDeleteCrashReports() = vm.deleteCrashReports()
            override fun onCrashPromptChange(enabled: Boolean) = vm.setCrashPrompt(enabled)
            override fun onCrashNow() {
                // Developer tool: an uncaught exception on the main thread, handled by the crash recorder like any other.
                Handler(Looper.getMainLooper()).post { throw IllegalStateException("Test crash from Diagnostics > Developer options") }
            }
        }
    }

    val github by vm.githubState.collectAsStateWithLifecycle()
    app.fieldtick.feedback.GitHubReportDialog(
        github,
        onDismiss = vm::dismissGitHub,
        onNoBrowser = { scope.launch { snackbar.showSnackbar(noBrowser) } },
    )

    // The floating buttons slide away while the list is scrolled down and come back when it is scrolled up, so they
    // never sit on top of the rows being read.
    var fabsShown by rememberSaveable { mutableStateOf(true) }
    val hideOnScroll = remember {
        object : androidx.compose.ui.input.nestedscroll.NestedScrollConnection {
            override fun onPostScroll(
                consumed: androidx.compose.ui.geometry.Offset,
                available: androidx.compose.ui.geometry.Offset,
                source: androidx.compose.ui.input.nestedscroll.NestedScrollSource,
            ): androidx.compose.ui.geometry.Offset {
                if (consumed.y < -1f) fabsShown = false else if (consumed.y > 1f) fabsShown = true
                return androidx.compose.ui.geometry.Offset.Zero
            }
        }
    }
    Box(Modifier.fillMaxSize().nestedScroll(hideOnScroll)) {
        // Reserve the FAB column below the list. Measured, not assumed: at large font scales the extended FABs grow
        // taller than 56 dp and would otherwise cover the last rows of text.
        var fabColumnPx by remember { mutableIntStateOf(0) }
        val fabColumnDp = with(androidx.compose.ui.platform.LocalDensity.current) { fabColumnPx.toDp() }
        val fabCount = (if (survey.device?.has(app.fieldtick.detector.Capability.DIAGNOSTICS) == true) 1 else 0) +
            1 + (if (state.developerMode) 1 else 0)
        DiagnosticsScreen(
            state.copy(debugBuild = debuggable), actions,
            bottomContentPadding = maxOf(fabColumnDp, (68 * fabCount + 16).dp),
        )
        Column(
            Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(16.dp),
            horizontalAlignment = Alignment.End,
        ) {
            FtSnackbarHost(snackbar)
            androidx.compose.animation.AnimatedVisibility(
                visible = fabsShown,
                enter = androidx.compose.animation.slideInVertically { it } + androidx.compose.animation.fadeIn(),
                exit = androidx.compose.animation.slideOutVertically { it } + androidx.compose.animation.fadeOut(),
            ) {
                Column(Modifier.onSizeChanged { fabColumnPx = it.height }, horizontalAlignment = Alignment.End) {
                    if (survey.device?.has(app.fieldtick.detector.Capability.DIAGNOSTICS) == true) {
                        DiagFab(
                            onClick = onOpenDetectorDetails,
                            icon = Icons.Rounded.Memory,
                            label = stringResource(app.fieldtick.settings.R.string.device_details),
                            modifier = Modifier.padding(bottom = 12.dp).semantics { testTag = "open_detector_details" },
                        )
                    }
                    // Visible for everyone (also in the Play build), not only in developer mode.
                    DiagFab(
                        onClick = { detectorRequest() },
                        icon = Icons.Rounded.Add,
                        label = stringResource(R.string.dreq_title),
                        modifier = Modifier.padding(bottom = 12.dp).semantics { testTag = "open_detector_request" },
                    )
                    if (state.developerMode) {
                        DiagFab(
                            onClick = onOpenDebug,
                            icon = Icons.Rounded.BugReport,
                            label = stringResource(R.string.ft_setup_diag_debug_screen),
                            modifier = Modifier.semantics { testTag = "open_debug" },
                        )
                    }
                }
            }
        }
    }
}

/**
 * Extended FAB with a label; at large font scales it collapses to an icon-only FAB (the label becomes the content
 * description) so three stacked, tall buttons do not cover the text underneath while the page scrolls.
 */
@Composable
private fun DiagFab(onClick: () -> Unit, icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, modifier: Modifier) {
    if (androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.3f) {
        androidx.compose.material3.FloatingActionButton(onClick = onClick, modifier = modifier) { Icon(icon, label) }
    } else {
        ExtendedFloatingActionButton(onClick = onClick, icon = { Icon(icon, null) }, text = { Text(label) }, modifier = modifier)
    }
}

/** Developer debug screen over the raw survey state. CONTRACT. */
@Composable
fun DebugRoute(onBack: () -> Unit) {
    val context = LocalContext.current
    val vm: DebugViewModel = viewModel(factory = DebugViewModel.factory(context.app))
    val state by vm.survey.collectAsStateWithLifecycle()
    val scan by vm.scan.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val gate = rememberBluetoothGate { msg -> scope.launch { showGateMessage(snackbar, context, msg) } }
    val linker = rememberCompanionLinker()

    LaunchedEffect(vm) { vm.messages.collect { snackbar.showSnackbar(it) } }
    LifecycleResumeEffect(vm) { onPauseOrDispose { vm.scan.stop() } }

    val found = remember(scan.devices) { scan.devices.map { app.fieldtick.ble.FoundDevice(it.address, it.name, it.rssiDbm ?: 0) } }
    val actions = remember(vm, gate, linker) {
        DebugActions(
            onScan = { gate.run { vm.scan.start() } },
            onPick = { d ->
                vm.scan.stop()
                gate.run(startsSurvey = true) {
                    linker.associateThenConnect(Target.Ble(d.address, d.name)) { t -> vm.startSurvey(t) }
                }
            },
            onSimulator = { gate.run(simulator = true, startsSurvey = true) { vm.startSurvey(Target.Simulator) } },
            onDisconnect = { vm.commands.releaseDetector() },
            onPingWatch = vm::pingWatch,
            onLocator = { vm.commands.locatorBeep() },
            onReadSpectrum = vm::readSpectrum,
            onCaptureBackground = { vm.commands.captureBackground() },
            onAcknowledge = { vm.commands.acknowledgeAlarms() },
            onAnnounce = { vm.commands.announceNow() },
            onToggleMute = { vm.commands.toggleMute() },
            onMarkFind = vm::markFind,
            onRock = vm::toggleRock,
            onToggleRecording = vm::toggleRecording,
            onEnableAudio = { vm.commands.enableAudio() },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.ft_setup_debug_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.ft_setup_back))
                    }
                },
            )
        },
        snackbarHost = { FtSnackbarHost(snackbar) },
    ) { pad ->
        Box(Modifier.padding(pad).consumeWindowInsets(pad)) {
            DebugScreen(state = state, scanning = scan.scanning, found = found, actions = actions, groupPower = context.app.graph.groupPower)
        }
    }
}

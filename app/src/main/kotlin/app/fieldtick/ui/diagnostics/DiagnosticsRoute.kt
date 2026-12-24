@file:OptIn(ExperimentalMaterial3Api::class)

package app.fieldtick.ui.diagnostics

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import app.fieldtick.ui.connect.BatteryExemption
import app.fieldtick.ui.connect.rememberBluetoothGate
import app.fieldtick.ui.connect.rememberCompanionLinker
import app.fieldtick.ui.connect.startActivitySafely
import app.fieldtick.ui.debug.DebugActions
import app.fieldtick.ui.debug.DebugScreen
import app.fieldtick.ui.device.showGateMessage
import kotlinx.coroutines.launch

/** Diagnostics (log, record counts, captures, debug bundle, developer switches). CONTRACT. */
@Composable
fun DiagnosticsRoute(
    onBack: () -> Unit,
    onOpenDebug: () -> Unit,
    onOpenDetectorDetails: () -> Unit = {},
    onOpenDetectorGuide: () -> Unit = {},
) {
    val context = LocalContext.current
    val vm: DiagnosticsViewModel = viewModel(factory = DiagnosticsViewModel.factory(context.app))
    val state by vm.state.collectAsStateWithLifecycle()
    val survey by context.app.graph.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val back by rememberUpdatedState(onBack)
    val detectorGuide by rememberUpdatedState(onOpenDetectorGuide)
    var exportName by rememberSaveable { mutableStateOf<String?>(null) }
    val noApp = stringResource(R.string.ft_setup_no_app)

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
                    val chooser = Intent.createChooser(send, e.title).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    if (!context.startActivitySafely(chooser)) launch { snackbar.showSnackbar(noApp) }
                }
            }
        }
    }
    LifecycleResumeEffect(vm) {
        vm.refreshCaptures()
        onPauseOrDispose { }
    }

    val actions = remember(vm) {
        object : DiagnosticsActions {
            override fun onBack() = back()
            override fun onCopyLog(text: String) {
                val cm = context.getSystemService(ClipboardManager::class.java)
                // Usually pasted into a bug report: same redaction as the debug bundle (serial, MAC, positions).
                cm?.setPrimaryClip(ClipData.newPlainText("FieldTick log", vm.redactForSharing(text)))
                // Android 13+ confirms clipboard writes itself.
                vm.onLogCopied(showMessage = Build.VERSION.SDK_INT < 33)
            }
            override fun onClearLog() = vm.clearLog()
            override fun onShareCapture(name: String) = vm.shareCapture(name)
            override fun onExportCapture(name: String) {
                exportName = name
                runCatching { createDocument.launch(name) }.onFailure { exportName = null }
            }
            override fun onDeleteCapture(name: String) = vm.deleteCapture(name)
            override fun onCaptureChange(enabled: Boolean) = vm.setCapture(enabled)
            override fun onExportDebugBundle() = vm.exportBundle()
            override fun onSimulatorChange(enabled: Boolean) = vm.setSimulator(enabled)
            override fun onDeveloperModeChange(enabled: Boolean) = vm.setDeveloperMode(enabled)
        }
    }

    Box(Modifier.fillMaxSize()) {
        DiagnosticsScreen(state, actions)
        Column(
            Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(16.dp),
            horizontalAlignment = Alignment.End,
        ) {
            SnackbarHost(snackbar)
            if (survey.device?.has(app.fieldtick.detector.Capability.DIAGNOSTICS) == true) {
                ExtendedFloatingActionButton(
                    onClick = onOpenDetectorDetails,
                    icon = { Icon(Icons.Outlined.Memory, null) },
                    text = { Text(stringResource(app.fieldtick.settings.R.string.device_details)) },
                    modifier = Modifier.padding(bottom = 12.dp).semantics { testTag = "open_detector_details" },
                )
            }
            if (state.developerMode) {
                ExtendedFloatingActionButton(
                    onClick = { detectorGuide() },
                    icon = { Icon(Icons.Outlined.Add, null) },
                    text = { Text(stringResource(R.string.guide_title)) },
                    modifier = Modifier.padding(bottom = 12.dp).semantics { testTag = "open_detector_guide" },
                )
                ExtendedFloatingActionButton(
                    onClick = onOpenDebug,
                    icon = { Icon(Icons.Outlined.BugReport, null) },
                    text = { Text(stringResource(R.string.ft_setup_diag_debug_screen)) },
                    modifier = Modifier.semantics { testTag = "open_debug" },
                )
            }
        }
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
                gate.run {
                    linker.associateThenConnect(Target.Ble(d.address, d.name)) { t ->
                        vm.commands.start(t)
                        BatteryExemption.requestOnce(context)
                    }
                }
            },
            onSimulator = { gate.run(requireAdapter = false) { vm.commands.start(Target.Simulator) } },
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
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.ft_setup_back))
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { pad ->
        Box(Modifier.padding(pad).consumeWindowInsets(pad)) {
            DebugScreen(state = state, scanning = scan.scanning, found = found, actions = actions)
        }
    }
}

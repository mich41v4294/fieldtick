@file:OptIn(ExperimentalMaterial3Api::class)

package app.fieldtick.ui.detectoradd

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.fieldtick.R
import app.fieldtick.app
import app.fieldtick.session.Target
import app.fieldtick.ui.connect.BatteryExemption
import app.fieldtick.ui.connect.SurveyPermissions
import app.fieldtick.ui.connect.rememberBluetoothGate
import app.fieldtick.ui.connect.rememberCompanionLinker
import app.fieldtick.ui.connect.startActivitySafely
import app.fieldtick.ui.device.showGateMessage
import kotlinx.coroutines.launch

/** Hosts the guided flow and the Android-only permission/pairing/share effects. */
@Composable
fun DetectorGuideRoute(
    onBack: () -> Unit,
    onOpenConnectionSetup: () -> Unit = {},
) {
    val context = LocalContext.current
    val shareSubject = stringResource(R.string.guide_share_subject)
    val noAppMessage = stringResource(R.string.ft_setup_no_app)
    val vm: DetectorGuideViewModel = viewModel(factory = DetectorGuideViewModel.factory(context.app))
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val back by rememberUpdatedState(onBack)
    val openSetup by rememberUpdatedState(onOpenConnectionSetup)
    val gate = rememberBluetoothGate { message ->
        scope.launch { showGateMessage(snackbar, context, message) }
    }
    val linker = rememberCompanionLinker()
    var pendingAudio by remember { mutableStateOf<Target.Audio?>(null) }
    lateinit var startTarget: (Target) -> Unit
    val microphone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val target = pendingAudio ?: return@rememberLauncherForActivityResult
        pendingAudio = null
        // Even a denial starts the normal session error path, which explains the missing permission in Diagnostics.
        if (granted) startTarget(target) else vm.connect(target)
    }

    startTarget = startTarget@{ target ->
        if (target is Target.Audio && !SurveyPermissions.granted(context, Manifest.permission.RECORD_AUDIO)) {
            pendingAudio = target
            microphone.launch(Manifest.permission.RECORD_AUDIO)
            return@startTarget
        }
        gate.run(requireAdapter = target is Target.Ble || target is Target.Spp) {
            when (target) {
                is Target.Ble -> linker.associateThenConnect(target) { vm.connect(it) }
                is Target.Spp -> linker.associateClassicThenConnect(target) { vm.connect(it) }
                else -> vm.connect(target)
            }
            BatteryExemption.requestOnce(context)
        }
    }

    LaunchedEffect(vm, shareSubject, noAppMessage) {
        vm.effects.collect { event ->
            when (event) {
                is DetectorGuideUiEvent.Message -> launch { snackbar.showSnackbar(event.text) }
                is DetectorGuideUiEvent.Share -> {
                    val send = DetectorGuideShare.sendIntent(
                        event.report.uri,
                        event.report.fileName,
                        shareSubject,
                    )
                    val chooser = DetectorGuideShare.chooser(send, event.title)
                    if (!context.startActivitySafely(chooser)) {
                        launch { snackbar.showSnackbar(noAppMessage) }
                    }
                }
            }
        }
    }

    val actions = remember(vm, gate, linker) {
        object : DetectorGuideActions {
            override fun onSelectDriver(key: String) = vm.selectDriver(key)
            override fun onSelectManual() = vm.selectManual()
            override fun onManualChange(config: DetectorGuideManualConfig) = vm.updateManual(config)
            override fun onOpenConnectionSetup() = openSetup()
            override fun onConnectManual() {
                vm.manualTarget()?.let { startTarget(it) }
            }
            override fun onContinueObservations() = vm.continueToObservations()
            override fun onShowActions() = vm.showActions()
            override fun onBeginAction(kind: DetectorGuideActionKind, title: String, instruction: String) =
                vm.beginAction(kind, title, instruction)
            override fun onNoteChange(id: String, note: String) = vm.updateActionNote(id, note)
            override fun onFinishAction(note: String) = vm.finishActiveAction(note)
            override fun onSkipAction() = vm.skipActiveAction()
            override fun onCaptureSettings() = vm.captureSettings()
            override fun onCreateReport() = vm.createReport()
            override fun onShareReport() = vm.shareLastReport()
            override fun onRestart() = vm.restart()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.guide_title)) },
                navigationIcon = {
                    IconButton(onClick = back) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.ft_setup_back),
                        )
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Box(Modifier.padding(padding).consumeWindowInsets(padding).fillMaxSize()) {
            DetectorGuideScreen(state, actions)
        }
    }
}

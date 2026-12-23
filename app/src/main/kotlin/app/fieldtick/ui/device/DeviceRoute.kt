package app.fieldtick.ui.device

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.fieldtick.R
import app.fieldtick.app
import app.fieldtick.session.Target
import app.fieldtick.settings.DeviceActions
import app.fieldtick.settings.ui.DeviceScreen
import app.fieldtick.ui.connect.BatteryExemption
import app.fieldtick.ui.connect.GateMessage
import app.fieldtick.ui.connect.SurveyPermissions
import app.fieldtick.ui.connect.rememberBluetoothGate
import app.fieldtick.ui.connect.rememberCompanionLinker
import kotlinx.coroutines.launch

/** Detector screen (identity, controls, scan & pair). CONTRACT with the navigation graph. */
@Composable
fun DeviceRoute(onBack: () -> Unit, onOpenDiagnostics: () -> Unit, onOpenDetectorDetails: () -> Unit = {}) {
    val context = LocalContext.current
    val vm: DeviceViewModel = viewModel(factory = DeviceViewModel.factory(context.app))
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val back by rememberUpdatedState(onBack)
    val diagnostics by rememberUpdatedState(onOpenDiagnostics)
    val details by rememberUpdatedState(onOpenDetectorDetails)

    val gate = rememberBluetoothGate { msg ->
        if (msg != GateMessage.NoLocation) vm.cancelConnect()
        scope.launch { showGateMessage(snackbar, context, msg) }
    }
    val linker = rememberCompanionLinker()

    LaunchedEffect(vm) { vm.messages.collect { snackbar.showSnackbar(it) } }
    LifecycleResumeEffect(vm) {
        vm.refreshSaved()
        vm.refreshCompanion()
        onPauseOrDispose { vm.stopScan() }
    }

    val actions = remember(vm, gate, linker) {
        object : DeviceActions {
            override fun onBack() = back()
            override fun onLocator() = vm.locator()
            override fun onSyncTime() = vm.syncTime()
            override fun onResetDose() = vm.resetDose()
            override fun onResetSpectrum() = vm.resetSpectrum()
            override fun onReadDeviceSettings() = vm.readSettings()
            override fun onBrightnessChange(level: Int) = vm.setBrightness(level)
            override fun onDisplayOffChange(seconds: Int) = vm.setDisplayOff(seconds)
            override fun onDeviceSoundChange(on: Boolean) = vm.setSound(on)
            override fun onDeviceVibrationChange(on: Boolean) = vm.setVibration(on)
            override fun onApplyAlarmsOnlyMasks() = vm.applyAlarmsOnly()
            override fun onRelease() = vm.release()
            override fun onReconnect() = gate.run(requireAdapter = !state.simulated) { vm.reconnect(); BatteryExemption.requestOnce(context) }
            override fun onForget() = vm.forget()
            override fun onStartScan() = gate.run { vm.startScan() }
            override fun onStopScan() = vm.stopScan()
            override fun onConnect(address: String) {
                val target = vm.prepareConnect(address)
                gate.run {
                    linker.associateThenConnect(target) { t ->
                        vm.connect(t)
                        BatteryExemption.requestOnce(context)
                    }
                }
            }
            override fun onUseSimulator() = gate.run(requireAdapter = false) { vm.connect(Target.Simulator) }
            override fun onAssociateCompanion() {
                val t = vm.associationTarget() ?: return
                gate.run { linker.associate(t.address, t.name) { ok -> vm.onAssociationResult(ok) } }
            }
            override fun onOpenDiagnostics() = diagnostics()
            override fun onOpenDetectorDetails() = details()
        }
    }

    Box(Modifier.fillMaxSize()) {
        DeviceScreen(state, actions)
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding())
    }
}

/** Snackbar for a permission-gate problem, with "Settings" when only the system settings can fix it. */
internal suspend fun showGateMessage(snackbar: SnackbarHostState, context: android.content.Context, msg: GateMessage) {
    val res = snackbar.showSnackbar(
        message = context.getString(msg.text),
        actionLabel = if (msg.opensSettings) context.getString(R.string.ft_setup_action_settings) else null,
        withDismissAction = msg.opensSettings,
    )
    if (res == SnackbarResult.ActionPerformed) SurveyPermissions.openAppSettings(context)
}

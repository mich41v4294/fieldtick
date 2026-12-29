package app.fieldtick.ui.device

import app.fieldtick.designsystem.FtSnackbarHost
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.fieldtick.R
import app.fieldtick.app
import app.fieldtick.session.Target
import app.fieldtick.settings.DeviceActions
import app.fieldtick.settings.DeviceAlarmQuantity
import app.fieldtick.settings.DeviceCountUnitUi
import app.fieldtick.settings.DeviceDoseUnitUi
import app.fieldtick.settings.DeviceOrientationUi
import app.fieldtick.settings.logic.DeviceSignal
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import app.fieldtick.settings.ui.DeviceScreen
import app.fieldtick.ui.connect.GateMessage
import app.fieldtick.ui.connect.SurveyPermissions
import app.fieldtick.ui.connect.rememberBluetoothGate
import app.fieldtick.ui.connect.rememberCompanionLinker
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import app.fieldtick.model.ValueDisplay

/** Detector screen (identity, controls, scan & pair). CONTRACT with the navigation graph. */
@Composable
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
fun DeviceRoute(
    onBack: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onOpenDetectorDetails: () -> Unit = {},
    onOpenDetectorRequest: () -> Unit = {},
    onOpenCheckSource: () -> Unit = {},
) {
    val context = LocalContext.current
    val vm: DeviceViewModel = viewModel(factory = DeviceViewModel.factory(context.app))
    val state by vm.state.collectAsStateWithLifecycle()
    // App-wide setting shown on this screen: read and written straight through the settings store.
    val valueDisplay by remember(context) { context.app.graph.settings.map { it.display.valueDisplay } }
        .collectAsStateWithLifecycle(ValueDisplay.SMOOTHED)
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val back by rememberUpdatedState(onBack)
    val diagnostics by rememberUpdatedState(onOpenDiagnostics)
    val details by rememberUpdatedState(onOpenDetectorDetails)
    val detectorRequest by rememberUpdatedState(onOpenDetectorRequest)
    val checkSource by rememberUpdatedState(onOpenCheckSource)

    val gate = rememberBluetoothGate { msg ->
        if (msg != GateMessage.NoLocation) vm.cancelConnect()
        scope.launch { showGateMessage(snackbar, context, msg) }
    }
    val linker = rememberCompanionLinker()

    LaunchedEffect(vm) { vm.messages.collect { snackbar.showSnackbar(it) } }

    // Settings backup: save through the SAF picker (local, Drive, Nextcloud …); restore from a picked file.
    var pendingExport by remember { mutableStateOf<SettingsExport?>(null) }
    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val export = pendingExport
        pendingExport = null
        if (uri == null || export == null) return@rememberLauncherForActivityResult
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.openOutputStream(uri)?.use { it.write(export.json.toByteArray()) } ?: error("can't open the file") }
            }
            vm.onExportSaved(r.isSuccess, r.exceptionOrNull()?.message)
        }
    }
    val openLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val text = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.openInputStream(uri)?.use { it.readBytes().take(MAX_SETTINGS_FILE).toByteArray().toString(Charsets.UTF_8) } }.getOrNull()
            }
            vm.previewRestore(text.orEmpty(), uri.lastPathSegment ?: "")
        }
    }
    LaunchedEffect(vm) {
        vm.exports.collect { e ->
            pendingExport = e
            saveLauncher.launch(e.fileName)
        }
    }
    // Consume detector-settings snapshots handed off from the Share / Open-With Import Hub.
    val pendingSettings by context.app.graph.pendingDetectorSettings.collectAsStateWithLifecycle()
    LaunchedEffect(pendingSettings, state?.link, state?.features?.backup) {
        val pending = pendingSettings ?: return@LaunchedEffect
        val current = state ?: return@LaunchedEffect
        if (current.link == app.fieldtick.model.LinkState.CONNECTED && current.features.backup) {
            context.app.graph.pendingDetectorSettings.value = null
            vm.previewRestore(pending.first, pending.second)
        }
    }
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
            override fun onReconnect() = gate.run(requireAdapter = state?.simulated != true, simulator = state?.simulated == true, startsSurvey = true) { vm.reconnect() }
            override fun onForget() = vm.forget()
            override fun onStartScan() = gate.run { vm.startScan() }
            override fun onStopScan() = vm.stopScan()
            override fun onConnect(address: String) {
                val target = vm.prepareConnect(address)
                gate.run(startsSurvey = true) {
                    linker.associateThenConnect(target) { t -> vm.connect(t) }
                }
            }
            override fun onUseSimulator() = gate.run(simulator = true, startsSurvey = true) { vm.connect(Target.Simulator) }
            override fun onAssociateCompanion() {
                val t = vm.associationTarget() ?: return
                gate.run { linker.associate(t.address, t.name) { ok -> vm.onAssociationResult(ok) } }
            }
            override fun onOpenDiagnostics() = diagnostics()
            override fun onOpenDetectorDetails() = details()
            override fun onOpenCheckSource() = checkSource()
            override fun onValueDisplayChange(value: ValueDisplay) {
                scope.launch { context.app.graph.updateSettings { it.copy(display = it.display.copy(valueDisplay = value)) } }
            }
            override fun onOpenDetectorRequest() = detectorRequest()

            override fun onDisplayPowerChange(on: Boolean) = vm.setScreenOn(on)
            override fun onBacklightChange(on: Boolean) = vm.setBacklight(on)
            override fun onOrientationChange(orientation: DeviceOrientationUi) = vm.setOrientation(orientation)
            override fun onDeviceSignalsChange(sound: Set<DeviceSignal>?, vibration: Set<DeviceSignal>?) = vm.setSignals(sound, vibration)
            override fun onDeviceAlarmLevelChange(quantity: DeviceAlarmQuantity, level: Int, value: Double) = vm.setAlarmLevel(quantity, level, value)
            override fun onDeviceDoseUnitChange(unit: DeviceDoseUnitUi) = vm.setDoseUnit(unit)
            override fun onDeviceCountUnitChange(unit: DeviceCountUnitUi) = vm.setCountUnit(unit)
            override fun onDeviceLanguageChange(language: String) = vm.setLanguage(language)
            override fun onPowerOff() = vm.powerOff()
            override fun onExportDeviceSettings() = vm.exportSettings()
            override fun onImportDeviceSettings() = openLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
            override fun onConfirmRestore(includeCalibration: Boolean) = vm.confirmRestore(includeCalibration)
            override fun onDismissRestore() = vm.dismissRestore()
            override fun onDismissRestoreResult() = vm.dismissRestoreResult()
            override fun onWriteRegister(address: Long, value: Long) = vm.writeRegister(address, value)
        }
    }

    Box(Modifier.fillMaxSize()) {
        val current = state
        if (current != null) {
            DeviceScreen(current.copy(valueDisplay = valueDisplay), actions)
        } else {
            // The remembered detector is still being read: hold a neutral loading state. Rendering DeviceScreen
            // with the empty state would flash the pairing card for a paired detector during the page animation.
            val loadingLabel = stringResource(R.string.ft_dev_screen_loading)
            Box(Modifier.fillMaxSize().semantics { contentDescription = loadingLabel }, contentAlignment = Alignment.Center) {
                LoadingIndicator(Modifier.size(40.dp))
            }
        }
        FtSnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding())
    }
}

/** Settings files are small; anything bigger isn't one. */
private const val MAX_SETTINGS_FILE = 256 * 1024

/** Snackbar for a permission-gate problem, with "Settings" when only the system settings can fix it. */
internal suspend fun showGateMessage(snackbar: SnackbarHostState, context: android.content.Context, msg: GateMessage) {
    val res = snackbar.showSnackbar(
        message = context.getString(msg.text),
        actionLabel = if (msg.opensSettings) context.getString(R.string.ft_setup_action_settings) else null,
        withDismissAction = msg.opensSettings,
    )
    if (res == SnackbarResult.ActionPerformed) SurveyPermissions.openAppSettings(context)
}

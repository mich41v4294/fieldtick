@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.ui.connect

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.BluetoothSearching
import androidx.compose.material.icons.rounded.BatteryAlert
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.BluetoothConnected
import androidx.compose.material.icons.rounded.Cable
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.SignalCellularAlt
import androidx.compose.material.icons.rounded.SignalCellularAlt1Bar
import androidx.compose.material.icons.rounded.SignalCellularAlt2Bar
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.UsbOff
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.fieldtick.R
import app.fieldtick.app
import app.fieldtick.audiopulse.InputMode
import app.fieldtick.audiopulse.android.InputKind
import app.fieldtick.designsystem.FtTone
import app.fieldtick.designsystem.ftToneColors
import app.fieldtick.designsystem.ExperimentalBadge
import app.fieldtick.feedback.openBugForm
import app.fieldtick.designsystem.LocalGloveMode
import app.fieldtick.designsystem.LocalSunlightMode
import app.fieldtick.detector.linegeiger.GeigerTube
import app.fieldtick.detector.linegeiger.LineGeigerPreset
import app.fieldtick.detector.linegeiger.SavedLineGeigerConfig
import app.fieldtick.linegeiger.ui.LineGeigerConfigActions
import app.fieldtick.linegeiger.ui.LineGeigerConfigScreen
import app.fieldtick.model.LinkState
import app.fieldtick.session.LinkProblem
import app.fieldtick.session.Target
import app.fieldtick.session.isSimulated
import app.fieldtick.settings.FoundDetector
import app.fieldtick.settings.components.ShapeIcon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.fieldtick.designsystem.FtDialogConfirmButton
import app.fieldtick.designsystem.FtDialogDismissButton
import app.fieldtick.designsystem.FtTonalButton

/**
 * "Connect a detector" multi-transport sheet shared by the Live screen's Connect button and shell.
 * Tabs (each 1 tap): Bluetooth (BLE + Classic SPP), USB, Network (NSD/mDNS + manual), Audio input, Simulator.
 * CONTRACT with the navigation graph: [rememberConnectFlow] + [ConnectFlowHost] + [ConnectFlow.open].
 */
@Stable
class ConnectFlow {
    var visible by mutableStateOf(false)
        internal set

    fun open() { visible = true }
    fun close() { visible = false }
}

@Composable
fun rememberConnectFlow(): ConnectFlow = androidx.compose.runtime.saveable.rememberSaveable(
    saver = androidx.compose.runtime.saveable.Saver(save = { it.visible }, restore = { v -> ConnectFlow().apply { visible = v } }),
) { ConnectFlow() }

/** Renders the flow's sheet/dialogs while [ConnectFlow.visible]. Place once in the shell. */
@Composable
fun ConnectFlowHost(
    flow: ConnectFlow,
    onOpenAudioSetup: () -> Unit = {},
    /** "Request support for a detector": the host closes the sheet and opens the flow. */
    onRequestDetectorSupport: () -> Unit = {},
) {
    if (!flow.visible) return
    val context = LocalContext.current
    val vm: ConnectFlowViewModel = viewModel(factory = ConnectFlowViewModel.factory(context.app))
    val state by vm.state.collectAsStateWithLifecycle()
    val lineGeigerVm: LineGeigerConfigViewModel = viewModel(factory = LineGeigerConfigViewModel.factory(context.app))
    val lineGeigerState by lineGeigerVm.state.collectAsStateWithLifecycle()
    var showLineGeigerConfig by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var gateMessage by remember { mutableStateOf<GateMessage?>(null) }
    var btGranted by remember { mutableStateOf(SurveyPermissions.bluetoothGranted(context)) }
    var micGranted by remember { mutableStateOf(SurveyPermissions.granted(context, Manifest.permission.RECORD_AUDIO)) }
    var micDeniedForever by remember { mutableStateOf(false) }

    val gate = rememberBluetoothGate { msg ->
        if (msg != GateMessage.NoLocation) vm.cancelConnect()
        gateMessage = msg
        btGranted = SurveyPermissions.bluetoothGranted(context)
    }

    val permissionGate = app.fieldtick.ui.permissions.rememberPermissionGate()

    val localNetLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        vm.refreshNetworkPermission()
    }

    var showExperimentalHelp by remember { mutableStateOf(false) }
    val linker = rememberCompanionLinker()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()

    val importLineGeiger = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val json = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
                }.getOrNull().orEmpty()
            }
            lineGeigerVm.importJson(json)
        }
    }
    LaunchedEffect(lineGeigerVm) {
        lineGeigerVm.exportRequests.collect { json ->
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "application/json"
                putExtra(Intent.EXTRA_TEXT, json)
                putExtra(Intent.EXTRA_SUBJECT, "FieldTick detector config")
            }
            context.startActivitySafely(app.fieldtick.ui.share.ShareChooser.create(context, send))
        }
    }
    LaunchedEffect(lineGeigerVm) {
        lineGeigerVm.messages.collect { message -> Toast.makeText(context, message, Toast.LENGTH_LONG).show() }
    }

    fun dismiss() {
        showLineGeigerConfig = false
        vm.onClose()
        scope.launch { sheetState.hide() }.invokeOnCompletion { flow.close() }
    }

    fun connected(t: Target) {
        vm.connect(t)
        dismiss()
    }

    fun searchBt() {
        gateMessage = null
        gate.run {
            btGranted = true
            vm.startScan()
        }
    }

    // Microphone: explained just in time (sheet), then the system dialog; a permanent denial offers the settings page.
    fun requestMic() {
        permissionGate.ask(app.fieldtick.ui.permissions.JitFeature.MICROPHONE) { out ->
            micGranted = out.has(app.fieldtick.ui.permissions.JitFeature.MICROPHONE)
            micDeniedForever = app.fieldtick.ui.permissions.JitFeature.MICROPHONE in out.blocked
        }
    }

    fun requestLocalNetwork() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN) {
            val perm = Manifest.permission.ACCESS_LOCAL_NETWORK
            if (SurveyPermissions.permanentlyDenied(context.findActivity(), perm)) {
                SurveyPermissions.openAppSettings(context)
            } else {
                SurveyPermissions.markAsked(listOf(perm))
                localNetLauncher.launch(perm)
            }
        } else {
            vm.startNetworkDiscovery()
        }
    }

    // Never request any permission automatically on open — only load passive lists and start BLE scan if already granted.
    LaunchedEffect(Unit) {
        vm.onOpen()
        if (SurveyPermissions.bluetoothGranted(context)) vm.startScan()
    }
    LifecycleResumeEffect(Unit) {
        btGranted = SurveyPermissions.bluetoothGranted(context)
        micGranted = SurveyPermissions.granted(context, Manifest.permission.RECORD_AUDIO)
        vm.refreshNetworkPermission()
        vm.reloadAudioConfig()
        onPauseOrDispose { }
    }

    ModalBottomSheet(
        onDismissRequest = { showLineGeigerConfig = false; vm.onClose(); flow.close() },
        sheetState = sheetState,
        // Landscape phones: the drag handle row would waste scarce height.
        dragHandle = if (LocalConfiguration.current.screenHeightDp < 480) null else {
            { BottomSheetDefaults.DragHandle() }
        },
        modifier = Modifier.semantics { testTag = "connect_sheet" },
    ) {
        if (showLineGeigerConfig) {
            val actions = object : LineGeigerConfigActions {
                override fun back() { showLineGeigerConfig = false }
                override fun setDisplayName(value: String) = lineGeigerVm.setDisplayName(value)
                override fun selectPreset(preset: LineGeigerPreset) = lineGeigerVm.selectPreset(preset)
                override fun setCustomRegex(value: String) = lineGeigerVm.setCustomRegex(value)
                override fun selectTube(tube: GeigerTube) = lineGeigerVm.selectTube(tube)
                override fun setCustomCpmPerMicroSvH(value: Double) = lineGeigerVm.setCustomCpmPerMicroSvH(value)
                override fun setBaudRate(value: Int) = lineGeigerVm.setBaudRate(value)
                override fun setInitCommand(value: String) = lineGeigerVm.setInitCommand(value)
                override fun setPollCommand(value: String) = lineGeigerVm.setPollCommand(value)
                override fun setPollIntervalMs(value: Long) = lineGeigerVm.setPollIntervalMs(value)
                override fun setSampleLine(value: String) = lineGeigerVm.setSampleLine(value)
                override fun usePresetSample() = lineGeigerVm.usePresetSample()
                override fun save() = lineGeigerVm.save()
                override fun loadSaved(entry: SavedLineGeigerConfig) = lineGeigerVm.loadSaved(entry)
                override fun deleteSaved(id: String) = lineGeigerVm.deleteSaved(id)
                override fun exportJson() = lineGeigerVm.exportJson()
                override fun importJson() {
                    importLineGeiger.launch(arrayOf("application/json", "text/plain", "*/*"))
                }
            }
            LineGeigerConfigScreen(state = lineGeigerState, actions = actions)
        } else {
            androidx.compose.runtime.CompositionLocalProvider(LocalExperimentalHelp provides { showExperimentalHelp = true }) {
            ConnectSheetContent(
                state = state,
            bluetoothGranted = btGranted,
            micGranted = micGranted,
            micDeniedForever = micDeniedForever,
            gateMessage = gateMessage,
            actions = ConnectSheetActions(
                onSelectTab = vm::selectTab,
                onAllowBluetooth = { searchBt() },
                onOpenSettings = { SurveyPermissions.openAppSettings(context) },
                onOpenBluetoothSettings = { context.startActivitySafely(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) },
                onSearchBluetooth = { searchBt() },
                onStopBluetooth = vm::stopScan,
                onReconnect = { t ->
                    when (t) {
                        is Target.Audio -> if (micGranted) gate.runFor(t) { connected(t) } else requestMic()
                        else -> gate.runFor(t) { connected(t) }
                    }
                },
                onPickBle = { d ->
                    val t = vm.prepareConnect(d.address)
                    gate.run(startsSurvey = true) { linker.associateThenConnect(t) { connected(it) } }
                },
                onPickSpp = vm::connectSpp,
                onManualBleAddressChange = vm::updateManualBleAddress,
                onPickLineGeigerBle = vm::connectLineGeigerBle,
                onOpenLineGeiger = {
                    vm.stopScan()
                    showLineGeigerConfig = true
                },
                onPickUsb = vm::onUsbDeviceClick,
                onUsbDisambigPick = vm::onUsbDisambiguationPick,
                onUsbDisambigDismiss = vm::dismissUsbDisambiguation,
                onAllowNetwork = { requestLocalNetwork() },
                onStartNetworkSearch = vm::startNetworkDiscovery,
                onStopNetworkSearch = vm::stopNetworkDiscovery,
                onLaunchNetworkPicker = vm::startNetworkDiscovery,
                onPickNetworkDevice = vm::connectNetworkDevice,
                onManualHostChange = vm::updateManualHost,
                onManualPortChange = vm::updateManualPort,
                onManualProtocolChange = vm::updateManualProtocol,
                onManualDriverChange = vm::updateManualDriver,
                onSubmitManualNetwork = vm::submitManualNetwork,
                onAllowMic = { requestMic() },
                onStartAudio = { item ->
                    if (micGranted) vm.targetForAudio(item).let { t -> gate.runFor(t) { connected(t) } } else requestMic()
                },
                onOpenAudioSetup = onOpenAudioSetup,
                onSimulator = { id -> Target.simulatorFor(id).let { t -> gate.runFor(t) { connected(t) } } },
                onRetryProblem = {
                    val t = state.runningTarget
                    if (t != null) gate.runFor(t) { connected(t) } else context.app.graph.session.kick()
                },
                onDone = { dismiss() },
                onRequestDetectorSupport = onRequestDetectorSupport,
                onReportDetectorBug = {
                    context.openBugForm("Detector not found by Bluetooth scan", "A supported detector is not found by the Bluetooth scan.")
                },
            ),
            )
            }
        }
    }
    if (showExperimentalHelp) {
        ExperimentalHelpDialog(
            onRequest = { showExperimentalHelp = false; onRequestDetectorSupport() },
            onBug = {
                showExperimentalHelp = false
                context.openBugForm("Experimental detector does not work", "An experimental detector is not working.")
            },
            onClose = { showExperimentalHelp = false },
        )
    }
}

internal data class ConnectSheetActions(
    val onSelectTab: (ConnectTab) -> Unit = {},
    val onAllowBluetooth: () -> Unit = {},
    val onOpenSettings: () -> Unit = {},
    val onOpenBluetoothSettings: () -> Unit = {},
    val onSearchBluetooth: () -> Unit = {},
    val onStopBluetooth: () -> Unit = {},
    val onReconnect: (Target) -> Unit = {},
    val onPickBle: (FoundDetector) -> Unit = {},
    val onPickSpp: (SppEndpointItem) -> Unit = {},
    val onManualBleAddressChange: (String) -> Unit = {},
    val onPickLineGeigerBle: (String, SavedLineGeigerConfig, String) -> Unit = { _, _, _ -> },
    val onOpenLineGeiger: () -> Unit = {},
    val onPickUsb: (UsbEndpointItem) -> Unit = {},
    val onUsbDisambigPick: (String) -> Unit = {},
    val onUsbDisambigDismiss: () -> Unit = {},
    val onAllowNetwork: () -> Unit = {},
    val onStartNetworkSearch: () -> Unit = {},
    val onStopNetworkSearch: () -> Unit = {},
    val onLaunchNetworkPicker: () -> Unit = {},
    val onPickNetworkDevice: (LanEndpointItem) -> Unit = {},
    val onManualHostChange: (String) -> Unit = {},
    val onManualPortChange: (String) -> Unit = {},
    val onManualProtocolChange: (LanProtocol) -> Unit = {},
    val onManualDriverChange: (String) -> Unit = {},
    val onSubmitManualNetwork: () -> Unit = {},
    val onAllowMic: () -> Unit = {},
    val onStartAudio: (AudioEndpointItem) -> Unit = {},
    val onOpenAudioSetup: () -> Unit = {},
    val onSimulator: (String) -> Unit = {},
    val onRetryProblem: () -> Unit = {},
    val onDone: () -> Unit = {},
    val onRequestDetectorSupport: () -> Unit = {},
    val onReportDetectorBug: () -> Unit = {},
)

@Composable
internal fun ConnectSheetContent(
    state: ConnectUiState,
    bluetoothGranted: Boolean,
    micGranted: Boolean = false,
    micDeniedForever: Boolean = false,
    gateMessage: GateMessage? = null,
    actions: ConnectSheetActions = ConnectSheetActions(),
) {
    val cs = MaterialTheme.colorScheme
    val glove = LocalGloveMode.current
    val sunlight = LocalSunlightMode.current
    val busy = state.scan.connectingAddress != null

    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(horizontal = 20.dp)
            .padding(bottom = 24.dp),
    ) {
        // ---- Header ----
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                if ((state.selectedTab == ConnectTab.BLUETOOTH && state.scan.scanning) ||
                    (state.selectedTab == ConnectTab.NETWORK && state.networkScanning)
                ) {
                    LoadingIndicator(Modifier.size(48.dp))
                } else {
                    ShapeIcon(
                        icon = tabIcon(state.selectedTab),
                        shape = MaterialShapes.Cookie9Sided.toShape(),
                        container = cs.primaryContainer,
                        content = cs.onPrimaryContainer,
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.ft_setup_connect_title),
                    style = if (LocalConfiguration.current.screenHeightDp < 480) {
                        MaterialTheme.typography.titleMedium
                    } else {
                        MaterialTheme.typography.headlineSmall
                    },
                    modifier = Modifier.semantics { heading() },
                )
                if (LocalConfiguration.current.screenHeightDp >= 480) {
                    Text(
                        stringResource(R.string.ft_setup_connect_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                }
            }
        }

        // ---- Persistent WP-0 LinkProblem banner ----
        state.linkProblem?.let { problem ->
            Spacer(Modifier.size(12.dp))
            LinkProblemBanner(
                problem = problem,
                onOpenSettings = actions.onOpenSettings,
                onRetry = actions.onRetryProblem,
            )
        }

        // ---- Transport tabs (each reachable in 1 tap) ----
        Spacer(Modifier.size(14.dp))
        // Scrollable tabs: all five stay reachable on narrow screens / large fonts; the selected one scrolls into view.
        androidx.compose.material3.PrimaryScrollableTabRow(
            selectedTabIndex = state.selectedTab.ordinal,
            modifier = Modifier
                .fillMaxWidth()
                .semantics { testTag = "connect_tabs" },
            containerColor = androidx.compose.ui.graphics.Color.Transparent,
            edgePadding = 0.dp,
        ) {
            ConnectTab.entries.forEach { tab ->
                val isSelected = state.selectedTab == tab
                val label = stringResource(tabLabelRes(tab))
                androidx.compose.material3.Tab(
                    selected = isSelected,
                    onClick = { actions.onSelectTab(tab) },
                    text = { Text(label, maxLines = 1, fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal) },
                    icon = { Icon(tabIcon(tab), contentDescription = null, modifier = Modifier.size(20.dp)) },
                    modifier = Modifier
                        .heightIn(min = if (glove) 64.dp else 56.dp)
                        .semantics { testTag = "connect_tab_${tab.name.lowercase()}" },
                )
            }
        }

        state.noticeMessage?.let { msg ->
            Spacer(Modifier.size(12.dp))
            InfoNoticeCard(
                icon = Icons.Rounded.WarningAmber,
                title = msg,
                body = null,
                container = cs.secondaryContainer,
                content = cs.onSecondaryContainer,
            )
        }

        Spacer(Modifier.size(14.dp))
        when (state.selectedTab) {
            ConnectTab.BLUETOOTH -> BluetoothTabContent(state, bluetoothGranted, gateMessage, busy, actions)
            ConnectTab.USB -> UsbTabContent(state, actions)
            ConnectTab.NETWORK -> NetworkTabContent(state, actions)
            ConnectTab.AUDIO -> AudioTabContent(state, micGranted, micDeniedForever, actions)
            ConnectTab.SIMULATOR -> SimulatorTabContent(state, busy, actions)
        }

        // Footer of every tab: a detector the lists do not know is requested here, in one flow.
        androidx.compose.material3.OutlinedButton(
            onClick = actions.onRequestDetectorSupport,
            modifier = Modifier.fillMaxWidth().heightIn(min = if (glove) 56.dp else 48.dp).semantics { testTag = "connect_request_support" },
        ) { Text(stringResource(R.string.dreq_footer_missing)) }

        if (state.running) {
            Spacer(Modifier.size(12.dp))
            FtTonalButton(onClick = actions.onDone, modifier = Modifier.align(Alignment.End).heightIn(min = if (glove) 56.dp else 48.dp)) {
                Text(stringResource(R.string.ft_setup_ok))
            }
        }
    }

    // ---- Generic-USB disambiguation dialog ----
    state.pendingUsbDisambiguation?.let { item ->
        UsbDisambiguationDialog(
            item = item,
            choices = state.usbDisambiguationChoices,
            onPick = actions.onUsbDisambigPick,
            onDismiss = actions.onUsbDisambigDismiss,
        )
    }
}

// -------------------------------------------------------------------------------------------------
// Bluetooth tab: BLE scan + Remembered + Classic SPP paired devices
// -------------------------------------------------------------------------------------------------

@Composable
private fun BluetoothTabContent(
    state: ConnectUiState,
    bluetoothGranted: Boolean,
    gateMessage: GateMessage?,
    busy: Boolean,
    actions: ConnectSheetActions,
) {
    val cs = MaterialTheme.colorScheme
    val glove = LocalGloveMode.current
    val scan = state.scan

    if (!bluetoothGranted || gateMessage != null) {
        InfoNoticeCard(
            icon = Icons.Rounded.Bluetooth,
            title = if (gateMessage != null) stringResource(gateMessage.text) else stringResource(R.string.ft_setup_connect_permission_title),
            body = if (gateMessage == null) stringResource(R.string.ft_setup_connect_permission_body) else null,
            // A permission request is something to allow, not an error: the warning tone, not the error red.
            container = ftToneColors(FtTone.Warn).container,
            content = ftToneColors(FtTone.Warn).content,
            modifier = Modifier.semantics { testTag = "bt_permission_card" },
            action = {
                if (gateMessage?.opensSettings == true) {
                    FilledTonalButton(onClick = actions.onOpenSettings, modifier = Modifier.heightIn(min = if (glove) 56.dp else 40.dp)) {
                        Text(stringResource(R.string.ft_setup_action_settings))
                    }
                } else if (gateMessage != GateMessage.NoLocation) {
                    FilledTonalButton(onClick = actions.onAllowBluetooth, modifier = Modifier.heightIn(min = if (glove) 56.dp else 40.dp)) {
                        Text(stringResource(R.string.ft_setup_connect_grant))
                    }
                }
            },
        )
        Spacer(Modifier.size(12.dp))
    }

    state.remembered?.let { r ->
        val current = state.isCurrent(r)
        val sunlight = LocalSunlightMode.current
        Card(
            shape = MaterialTheme.shapes.extraLarge,
            colors = CardDefaults.cardColors(containerColor = cs.primaryContainer, contentColor = cs.onPrimaryContainer),
            border = if (sunlight) BorderStroke(2.dp, cs.onSurface) else null,
            modifier = Modifier.fillMaxWidth().semantics { testTag = "remembered_detector_card" },
        ) {
            // FlowRow: at large font sizes the action drops under the name instead of squeezing it into a column of broken words.
            androidx.compose.foundation.layout.FlowRow(
                Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text(stringResource(R.string.ft_setup_connect_remembered), style = MaterialTheme.typography.labelLarge)
                    Text(r.name, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        r.address + (state.rememberedRssi?.let { " · " + stringResource(R.string.ft_setup_connect_rssi, it) } ?: ""),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (current) {
                    if (state.link == LinkState.CONNECTED) {
                        Icon(Icons.Rounded.BluetoothConnected, null)
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.ft_setup_connect_connected), style = MaterialTheme.typography.labelLarge)
                    } else {
                        LoadingIndicator(Modifier.size(40.dp))
                    }
                } else {
                    Button(
                        onClick = { actions.onReconnect(r) },
                        enabled = !busy,
                        modifier = Modifier.heightIn(min = if (glove) 56.dp else 44.dp),
                    ) { Text(stringResource(R.string.ft_setup_connect_connect)) }
                }
            }
        }
        Spacer(Modifier.size(16.dp))
    }

    SectionHeader(
        title = stringResource(R.string.ft_connect_bt_ble_header),
        trailing = {
            if (scan.scanning) {
                FtTonalButton(onClick = actions.onStopBluetooth) { Text(stringResource(R.string.ft_setup_connect_stop)) }
            } else {
                FtTonalButton(onClick = actions.onSearchBluetooth, enabled = !busy) {
                    Text(stringResource(if (state.searched) R.string.ft_setup_connect_search_again else R.string.ft_setup_connect_search))
                }
            }
        },
    )
    if (scan.scanning && scan.devices.isEmpty()) {
        Text(stringResource(R.string.ft_setup_connect_scanning), style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
    }
    scan.error?.let {
        Text(it, style = MaterialTheme.typography.bodyMedium, color = cs.error)
    }
    if (!scan.scanning && state.searched && scan.devices.isEmpty() && scan.error == null) {
        Text(
            stringResource(R.string.ft_setup_connect_none),
            style = MaterialTheme.typography.bodyMedium,
            color = cs.onSurfaceVariant,
            modifier = Modifier.semantics { testTag = "bt_empty_state" },
        )
        ScanEmptyHelp(onSupported = actions.onReportDetectorBug, onNotSupported = actions.onRequestDetectorSupport)
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
        scan.devices.forEach { d ->
            val connecting = scan.connectingAddress == d.address
            SheetRow(
                icon = signalIcon(d.rssiDbm),
                title = d.name,
                subtitle = listOfNotNull(d.vendorLabel, d.address).joinToString(" · "),
                experimental = d.experimental,
                trailing = {
                    if (connecting) LoadingIndicator(Modifier.size(32.dp))
                    else d.rssiDbm?.let {
                        Text(stringResource(R.string.ft_setup_connect_rssi, it), style = MaterialTheme.typography.labelLarge, color = cs.primary)
                    }
                },
                enabled = !busy,
                onClick = { actions.onPickBle(d) },
            )
        }
    }

    Spacer(Modifier.size(16.dp))
    HorizontalDivider()
    Spacer(Modifier.size(12.dp))

    // Classic BT SPP section
    SectionHeader(
        title = stringResource(R.string.ft_connect_bt_spp_header),
        trailing = {
            FtTonalButton(onClick = actions.onOpenBluetoothSettings) {
                Text(stringResource(R.string.ft_connect_bt_settings))
            }
        },
    )
    if (state.sppDevices.isEmpty()) {
        Text(stringResource(R.string.ft_connect_bt_spp_empty), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
            state.sppDevices.forEach { dev ->
                val defaultProfile = state.lineGeigerProfiles.firstOrNull()
                SheetRow(
                    icon = Icons.Rounded.Bluetooth,
                    title = dev.name,
                    subtitle = listOfNotNull(dev.matchedDriverName, dev.address, defaultProfile?.displayName, if (dev.bonded) stringResource(R.string.ft_connect_bt_spp_bonded) else null).joinToString(" · "),
                    experimental = dev.matchedDriverExperimental,
                    trailing = { TransportBadgePill("SPP") },
                    enabled = !busy,
                    onClick = {
                        actions.onPickSpp(
                            dev.copy(
                                configId = defaultProfile?.id,
                                configJson = defaultProfile?.config?.encodeConfigJson(),
                                configDisplayName = defaultProfile?.displayName,
                            ),
                        )
                    },
                )
                if (state.lineGeigerProfiles.size > 1) {
                    state.lineGeigerProfiles.forEach { profile ->
                        SheetRow(
                            icon = Icons.Rounded.Bluetooth,
                            title = profile.displayName,
                            subtitle = listOfNotNull(dev.name, dev.address).joinToString(" · "),
                            trailing = {},
                            enabled = !busy,
                            onClick = {
                                actions.onPickSpp(
                                    dev.copy(
                                        configId = profile.id,
                                        configJson = profile.config.encodeConfigJson(),
                                        configDisplayName = profile.displayName,
                                    ),
                                )
                            },
                        )
                    }
                }
            }
        }
    }

    Spacer(Modifier.size(14.dp))
    SectionHeader(title = stringResource(app.fieldtick.linegeiger.ui.R.string.lg_title))
    // One Text-line Geiger section: configure profiles, then connect over Bluetooth LE by address.
    SheetRow(
        icon = Icons.Rounded.Bluetooth,
        title = stringResource(app.fieldtick.linegeiger.ui.R.string.lg_title),
        subtitle = stringResource(app.fieldtick.linegeiger.ui.R.string.lg_subtitle),
        trailing = { Icon(Icons.Rounded.Tune, contentDescription = null) },
        enabled = !busy,
        onClick = actions.onOpenLineGeiger,
    )
    Spacer(Modifier.size(8.dp))
    OutlinedTextField(
        value = state.manualBleAddress,
        onValueChange = actions.onManualBleAddressChange,
        label = { Text(stringResource(R.string.ft_connect_ble_mac_label)) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().semantics { testTag = "line_geiger_ble_address" },
    )
    Spacer(Modifier.size(6.dp))
    if (state.lineGeigerProfiles.isEmpty()) {
        Text(stringResource(R.string.ft_connect_lg_profile_first), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            state.lineGeigerProfiles.forEach { profile ->
                state.lineGeigerBleLinks.forEach { (profileName, profileLabel) ->
                    SheetRow(
                        icon = Icons.Rounded.Bluetooth,
                        title = profile.displayName,
                        subtitle = listOfNotNull(profileLabel, state.manualBleAddress.takeIf { it.isNotBlank() }).joinToString(" · "),
                        trailing = { TransportBadgePill("BLE") },
                        enabled = !busy && state.manualBleAddress.isNotBlank(),
                        onClick = { actions.onPickLineGeigerBle(state.manualBleAddress, profile, profileName) },
                    )
                }
            }
        }
    }

    Spacer(Modifier.size(14.dp))
    Row(verticalAlignment = Alignment.Top) {
        Icon(Icons.Rounded.Hub, null, Modifier.size(18.dp), tint = cs.onSurfaceVariant)
        Spacer(Modifier.width(8.dp))
        Text(stringResource(R.string.ft_setup_connect_cdm_note), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
    }
}

// -------------------------------------------------------------------------------------------------
// USB tab: locked banner, battery-drain notice, attached list, generic-USB disambiguation
// -------------------------------------------------------------------------------------------------

@Composable
private fun UsbTabContent(
    state: ConnectUiState,
    actions: ConnectSheetActions,
) {
    val cs = MaterialTheme.colorScheme
    if (state.usbDeviceLocked) {
        InfoNoticeCard(
            icon = Icons.Rounded.Lock,
            title = stringResource(R.string.ft_connect_usb_locked_title),
            body = stringResource(R.string.ft_connect_usb_locked_body),
            container = cs.errorContainer,
            content = cs.onErrorContainer,
            modifier = Modifier.semantics { testTag = "usb_locked_banner" },
        )
        Spacer(Modifier.size(10.dp))
    }

    InfoNoticeCard(
        icon = Icons.Rounded.BatteryAlert,
        title = stringResource(R.string.ft_connect_usb_battery_title),
        body = stringResource(R.string.ft_connect_usb_battery_body),
        container = cs.secondaryContainer,
        content = cs.onSecondaryContainer,
        modifier = Modifier.semantics { testTag = "usb_battery_notice" },
    )
    Spacer(Modifier.size(14.dp))

    SectionHeader(title = stringResource(R.string.ft_connect_usb_header))
    if (state.usbDevices.isEmpty()) {
        Text(
            stringResource(R.string.ft_connect_usb_empty),
            style = MaterialTheme.typography.bodyMedium,
            color = cs.onSurfaceVariant,
            modifier = Modifier.semantics { testTag = "usb_empty_state" },
        )
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
            state.usbDevices.forEach { dev ->
                val sub = listOfNotNull(
                    dev.matchedDriverName ?: if (dev.isAmbiguous) stringResource(R.string.ft_connect_usb_generic_badge) else null,
                    dev.vidPidLabel,
                ).joinToString(" · ")
                SheetRow(
                    icon = Icons.Rounded.Usb,
                    title = dev.displayName,
                    subtitle = sub,
                    experimental = dev.matchedDriverExperimental,
                    trailing = {
                        TransportBadgePill(if (dev.isAmbiguous) "?" else "USB")
                    },
                    enabled = !state.usbDeviceLocked,
                    onClick = { actions.onPickUsb(dev) },
                    modifier = Modifier.semantics { testTag = "usb_device_${dev.vidPidLabel}" },
                )
            }
        }
    }
    Spacer(Modifier.size(10.dp))
    Text(stringResource(R.string.ft_connect_usb_permission_hint), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
}

@Composable
private fun UsbDisambiguationDialog(
    item: UsbEndpointItem,
    choices: List<UsbDisambiguationChoice>,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val glove = LocalGloveMode.current
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.Cable, null) },
        title = { Text(stringResource(R.string.ft_connect_usb_disambig_title)) },
        modifier = Modifier.semantics { testTag = "usb_disambig_dialog" },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.ft_connect_usb_disambig_body, item.vidPidLabel), style = MaterialTheme.typography.bodyMedium)
                choices.forEach { choice ->
                    Surface(
                        shape = MaterialTheme.shapes.large,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onPick(choice.driverId) }
                            .heightIn(min = if (glove) 56.dp else 48.dp)
                            .semantics { testTag = "usb_choice_${choice.driverId}" },
                    ) {
                        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(choice.labelRes?.let { stringResource(it) } ?: choice.label, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f, fill = false))
                                if (choice.experimental) ExperimentalDriverBadge()
                            }
                            Text(choice.summaryRes?.let { stringResource(it) } ?: choice.summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            FtDialogDismissButton(onClick = onDismiss) { Text(stringResource(R.string.ft_connect_usb_cancel)) }
        },
    )
}

// -------------------------------------------------------------------------------------------------
// Network tab: API 37 ACCESS_LOCAL_NETWORK rationale, NSD picker, manual IP/port/protocol
// -------------------------------------------------------------------------------------------------

@Composable
private fun NetworkTabContent(
    state: ConnectUiState,
    actions: ConnectSheetActions,
) {
    val cs = MaterialTheme.colorScheme
    val glove = LocalGloveMode.current

    if (!state.networkPermissionGranted) {
        InfoNoticeCard(
            icon = Icons.Rounded.WifiOff,
            title = stringResource(R.string.ft_connect_net_perm_title),
            body = stringResource(R.string.ft_connect_net_perm_body),
            container = cs.errorContainer,
            content = cs.onErrorContainer,
            modifier = Modifier.semantics { testTag = "net_permission_card" },
            action = {
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = actions.onAllowNetwork, modifier = Modifier.heightIn(min = if (glove) 56.dp else 40.dp)) {
                        Text(stringResource(R.string.ft_setup_connect_grant))
                    }
                    if (state.networkPickerAvailable) {
                        OutlinedButton(onClick = actions.onLaunchNetworkPicker, modifier = Modifier.heightIn(min = if (glove) 56.dp else 40.dp)) {
                            Text(stringResource(R.string.ft_connect_net_picker))
                        }
                    }
                }
            },
        )
        Spacer(Modifier.size(12.dp))
    }

    SectionHeader(
        title = stringResource(R.string.ft_connect_net_header),
        trailing = {
            if (state.networkScanning) {
                FtTonalButton(onClick = actions.onStopNetworkSearch) { Text(stringResource(R.string.ft_setup_connect_stop)) }
            } else if (state.networkPickerAvailable) {
                FtTonalButton(onClick = actions.onLaunchNetworkPicker) { Text(stringResource(R.string.ft_connect_net_picker)) }
            } else {
                FtTonalButton(onClick = actions.onStartNetworkSearch) { Text(stringResource(R.string.ft_setup_connect_search)) }
            }
        },
    )
    if (state.networkPickerAvailable) {
        Text(stringResource(R.string.ft_connect_net_picker_note), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
        Spacer(Modifier.size(6.dp))
    }
    if (state.networkDevices.isEmpty()) {
        Text(
            stringResource(R.string.ft_connect_net_empty),
            style = MaterialTheme.typography.bodyMedium,
            color = cs.onSurfaceVariant,
            modifier = Modifier.semantics { testTag = "net_empty_state" },
        )
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
            state.networkDevices.forEach { dev ->
                SheetRow(
                    icon = Icons.Rounded.Wifi,
                    title = dev.name,
                    subtitle = listOfNotNull(dev.matchedDriverName, dev.addressLabel, dev.protocol.label).joinToString(" · "),
                    experimental = dev.matchedDriverExperimental,
                    trailing = { TransportBadgePill("LAN") },
                    enabled = true,
                    onClick = { actions.onPickNetworkDevice(dev) },
                )
            }
        }
    }

    Spacer(Modifier.size(16.dp))
    HorizontalDivider()
    Spacer(Modifier.size(12.dp))

    SectionHeader(title = stringResource(R.string.ft_connect_net_manual_header))
    Spacer(Modifier.size(6.dp))
    val driverChoices = state.networkDrivers.filter { state.manualProtocol in it.protocols }
    if (driverChoices.size > 1) {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            driverChoices.forEach { choice ->
                FilterChip(
                    selected = state.manualDriverId == choice.driverId,
                    onClick = { actions.onManualDriverChange(choice.driverId) },
                    label = {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(choice.label, maxLines = 1)
                            if (choice.experimental) ExperimentalDriverBadge()
                        }
                    },
                )
            }
        }
        Spacer(Modifier.size(8.dp))
    }
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        LanProtocol.entries.forEachIndexed { idx, proto ->
            SegmentedButton(
                selected = state.manualProtocol == proto,
                onClick = { actions.onManualProtocolChange(proto) },
                shape = SegmentedButtonDefaults.itemShape(idx, LanProtocol.entries.size),
                label = { Text(proto.label) },
                modifier = Modifier.heightIn(min = if (glove) 56.dp else 44.dp),
            )
        }
    }
    Spacer(Modifier.size(8.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = state.manualHost,
            onValueChange = actions.onManualHostChange,
            label = { Text(stringResource(R.string.ft_connect_net_host)) },
            singleLine = true,
            isError = state.manualError,
            modifier = Modifier.weight(2f).semantics { testTag = "net_manual_host" },
        )
        OutlinedTextField(
            value = state.manualPort,
            onValueChange = actions.onManualPortChange,
            label = { Text(stringResource(R.string.ft_connect_net_port)) },
            singleLine = true,
            isError = state.manualError,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.weight(1f).semantics { testTag = "net_manual_port" },
        )
    }
    if (state.manualError) {
        Spacer(Modifier.size(4.dp))
        Text(stringResource(R.string.ft_connect_net_invalid), style = MaterialTheme.typography.bodySmall, color = cs.error)
    }
    Spacer(Modifier.size(10.dp))
    Button(
        onClick = actions.onSubmitManualNetwork,
        modifier = Modifier.fillMaxWidth().heightIn(min = if (glove) 56.dp else 48.dp).semantics { testTag = "net_manual_connect" },
    ) {
        Text(stringResource(R.string.ft_connect_net_connect))
    }
}

// -------------------------------------------------------------------------------------------------
// Audio tab: WP-G AudioPulseSetupScreen wiring + mic permission rationale + input list
// -------------------------------------------------------------------------------------------------

@Composable
private fun AudioTabContent(
    state: ConnectUiState,
    micGranted: Boolean,
    micDeniedForever: Boolean,
    actions: ConnectSheetActions,
) {
    val cs = MaterialTheme.colorScheme
    val glove = LocalGloveMode.current

    if (!micGranted) {
        InfoNoticeCard(
            icon = Icons.Rounded.Mic,
            title = stringResource(R.string.ft_connect_audio_perm_title),
            body = stringResource(R.string.ft_connect_audio_perm_body),
            // A permission request is something to allow, not an error: the warning tone, not the error red.
            container = ftToneColors(FtTone.Warn).container,
            content = ftToneColors(FtTone.Warn).content,
            modifier = Modifier.semantics { testTag = "audio_permission_card" },
            action = {
                FilledTonalButton(
                    onClick = if (micDeniedForever) actions.onOpenSettings else actions.onAllowMic,
                    modifier = Modifier.heightIn(min = if (glove) 56.dp else 40.dp),
                ) {
                    Text(stringResource(if (micDeniedForever) R.string.ft_setup_action_settings else R.string.ft_setup_connect_grant))
                }
            },
        )
        Spacer(Modifier.size(12.dp))
    }

    state.audioConfig?.let { cfg ->
        val modeLabel = when (cfg.processing.mode) {
            InputMode.WIRED_PULSES -> stringResource(app.fieldtick.audiopulse.ui.R.string.ap_mode_wired)
            InputMode.ACOUSTIC -> stringResource(app.fieldtick.audiopulse.ui.R.string.ap_mode_acoustic)
            InputMode.PULSE_HEIGHT_SPECTRUM -> stringResource(app.fieldtick.audiopulse.ui.R.string.ap_mode_pha)
        }
        val sensorLabel = if (cfg.spectrumMode) {
            cfg.label.ifBlank { "MCA" }
        } else {
            cfg.tube?.name ?: "custom"
        }
        Text(
            stringResource(R.string.ft_connect_audio_config_summary, modeLabel, sensorLabel),
            style = MaterialTheme.typography.bodySmall,
            color = cs.onSurfaceVariant,
        )
        Spacer(Modifier.size(8.dp))
    }

    SectionHeader(title = stringResource(R.string.ft_connect_audio_header))
    if (state.audioDevices.isEmpty()) {
        Text(
            stringResource(R.string.ft_connect_audio_empty),
            style = MaterialTheme.typography.bodyMedium,
            color = cs.onSurfaceVariant,
            modifier = Modifier.semantics { testTag = "audio_empty_state" },
        )
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
            state.audioDevices.forEach { dev ->
                val kindLabel = stringResource(
                    if (dev.isExternal) R.string.ft_connect_audio_external else R.string.ft_connect_audio_builtin,
                )
                val rates = dev.sampleRatesHz.maxOrNull()?.let { hz ->
                    if (hz % 1000 == 0) "${hz / 1000}\u00A0kHz" else "$hz\u00A0Hz"
                }
                val usesKindTitle = dev.name == dev.kind.key
                val rowTitle = if (usesKindTitle) {
                        stringResource(
                            when (dev.kind) {
                                InputKind.BUILT_IN_MIC -> app.fieldtick.audiopulse.ui.R.string.ap_kind_builtin
                                InputKind.USB_HEADSET -> app.fieldtick.audiopulse.ui.R.string.ap_kind_usb
                                InputKind.USB_DEVICE -> app.fieldtick.audiopulse.ui.R.string.ap_kind_usb_interface
                                InputKind.WIRED_HEADSET -> app.fieldtick.audiopulse.ui.R.string.ap_kind_wired
                                InputKind.LINE -> app.fieldtick.audiopulse.ui.R.string.ap_kind_line
                            },
                        )
                    } else {
                        dev.name
                    }
                val isCurrent = state.running && (state.runningTarget as? Target.Audio)?.inputId == dev.id
                SheetRow(
                    icon = if (dev.kind == InputKind.BUILT_IN_MIC) Icons.Rounded.Mic else Icons.Rounded.Usb,
                    title = rowTitle,
                    subtitle = listOfNotNull(kindLabel.takeIf { !usesKindTitle }, rates).joinToString(" · "),
                    trailing = {
                        if (isCurrent) {
                            Text(stringResource(R.string.ft_setup_connect_in_use), style = MaterialTheme.typography.labelLarge, color = cs.primary)
                        } else {
                            TransportBadgePill("Audio")
                        }
                    },
                    enabled = !isCurrent,
                    onClick = { actions.onStartAudio(dev) },
                    modifier = Modifier.semantics { testTag = "audio_device_${dev.id}" },
                )
            }
        }
    }

    Spacer(Modifier.size(12.dp))
    FilledTonalButton(
        onClick = actions.onOpenAudioSetup,
        modifier = Modifier.fillMaxWidth().heightIn(min = if (glove) 56.dp else 48.dp).semantics { testTag = "audio_open_setup" },
    ) {
        Icon(Icons.Rounded.Tune, contentDescription = null)
        Spacer(Modifier.width(8.dp))
        Text(stringResource(R.string.ft_connect_audio_configure))
    }
    Spacer(Modifier.size(8.dp))
    Text(stringResource(R.string.ft_connect_audio_fgs_note), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
}

// -------------------------------------------------------------------------------------------------
// Simulator tab
// -------------------------------------------------------------------------------------------------

@Composable
private fun SimulatorTabContent(
    state: ConnectUiState,
    busy: Boolean,
    actions: ConnectSheetActions,
) {
    val cs = MaterialTheme.colorScheme
    SectionHeader(title = stringResource(R.string.ft_connect_sim_header))
    if (!state.showSimulator && state.driverSimulators.isEmpty()) {
        Text(stringResource(R.string.ft_connect_sim_disabled), style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
        if (state.showSimulator) {
            val current = state.isCurrent(Target.Simulator)
            SheetRow(
                icon = Icons.Rounded.Science,
                title = stringResource(R.string.ft_setup_connect_simulator),
                subtitle = stringResource(R.string.ft_setup_connect_simulator_summary),
                trailing = {
                    if (current) Text(stringResource(R.string.ft_setup_connect_in_use), style = MaterialTheme.typography.labelLarge, color = cs.primary)
                },
                enabled = !busy && !current,
                onClick = { actions.onSimulator(Target.SIMULATOR_DRIVER) },
            )
        }
        state.driverSimulators.forEach { (id, label) ->
            val current = state.isCurrent(Target.DriverSimulator(id))
            SheetRow(
                icon = Icons.Rounded.Science,
                title = label,
                subtitle = stringResource(R.string.ft_setup_connect_driver_simulator_summary),
                trailing = {
                    if (current) Text(stringResource(R.string.ft_setup_connect_in_use), style = MaterialTheme.typography.labelLarge, color = cs.primary)
                },
                enabled = !busy && !current,
                onClick = { actions.onSimulator(id) },
            )
        }
    }
}

// -------------------------------------------------------------------------------------------------
// Shared components
// -------------------------------------------------------------------------------------------------

@Composable
internal fun LinkProblemBanner(
    problem: LinkProblem,
    onOpenSettings: () -> Unit,
    onRetry: () -> Unit,
) {
    val context = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val glove = LocalGloveMode.current
    val text = remember(context) { TextResolver.of(context.resources) }
    val icon = when (problem) {
        is LinkProblem.MtuTooSmall -> Icons.Rounded.Bluetooth
        is LinkProblem.PermissionDenied -> Icons.Rounded.WarningAmber
        is LinkProblem.UnlockRequired -> Icons.Rounded.Lock
        is LinkProblem.Detached -> Icons.Rounded.UsbOff
        LinkProblem.NetworkUnavailable -> Icons.Rounded.WifiOff
    }
    InfoNoticeCard(
        icon = icon,
        title = stringResource(linkProblemTitleRes(problem)),
        body = linkProblemText(text, problem),
        container = cs.errorContainer,
        content = cs.onErrorContainer,
        modifier = Modifier.semantics { testTag = "link_problem_banner" },
        action = {
            when {
                linkProblemOpensSettings(problem) -> FilledTonalButton(
                    onClick = onOpenSettings,
                    modifier = Modifier.heightIn(min = if (glove) 56.dp else 40.dp),
                ) { Text(stringResource(R.string.ft_setup_action_settings)) }
                problem is LinkProblem.NetworkUnavailable || problem is LinkProblem.Detached -> FilledTonalButton(
                    onClick = onRetry,
                    modifier = Modifier.heightIn(min = if (glove) 56.dp else 40.dp),
                ) { Text(stringResource(R.string.ft_connect_problem_retry)) }
                else -> Unit
            }
        },
    )
}

@Composable
private fun InfoNoticeCard(
    icon: ImageVector,
    title: String,
    body: String?,
    container: Color,
    content: Color,
    modifier: Modifier = Modifier,
    action: (@Composable () -> Unit)? = null,
) {
    val sunlight = LocalSunlightMode.current
    Card(
        colors = CardDefaults.cardColors(containerColor = container, contentColor = content),
        shape = MaterialTheme.shapes.large,
        border = if (sunlight) BorderStroke(2.dp, MaterialTheme.colorScheme.onSurface) else null,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            }
            if (!body.isNullOrBlank()) {
                Spacer(Modifier.size(4.dp))
                Text(body, style = MaterialTheme.typography.bodySmall)
            }
            if (action != null) {
                Spacer(Modifier.size(8.dp))
                action()
            }
        }
    }
}

@Composable
private fun SectionHeader(title: String, trailing: (@Composable () -> Unit)? = null) {
    // The trailing button drops under a long title (large font, Czech/Slovak) instead of squeezing it into a one-letter column.
    androidx.compose.foundation.layout.FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(end = 8.dp).semantics { heading() },
        )
        trailing?.invoke()
    }
}

@Composable
private fun TransportBadgePill(label: String) {
    val sunlight = LocalSunlightMode.current
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        border = if (sunlight) BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface) else null,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

@Composable
private fun SheetRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    trailing: @Composable () -> Unit,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    /** The matched driver is still experimental: an "Experimental" badge follows the title. */
    experimental: Boolean = false,
) {
    val glove = LocalGloveMode.current
    val sunlight = LocalSunlightMode.current
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = if (sunlight) BorderStroke(1.5.dp, MaterialTheme.colorScheme.onSurface) else null,
        modifier = modifier.fillMaxWidth(),
    ) {
        ListItem(
            headlineContent = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    if (experimental) ExperimentalDriverBadge()
                }
            },
            supportingContent = subtitle.takeIf { it.isNotEmpty() }?.let { sub -> { Text(sub, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
            leadingContent = { Icon(icon, null) },
            trailingContent = trailing,
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            modifier = Modifier
                .heightIn(min = if (glove) 64.dp else 56.dp)
                .clickable(enabled = enabled, onClick = onClick),
        )
    }
}

/** "Experimental" label next to a detector driver in the Connect pickers (stable drivers get none). */
@Composable
private fun ExperimentalDriverBadge(modifier: Modifier = Modifier) {
    ExperimentalBadge(
        text = stringResource(R.string.experimental_badge),
        contentDescription = stringResource(R.string.experimental_badge_desc),
        modifier = modifier,
        onClick = LocalExperimentalHelp.current,
    )
}

/** Opens the "Experimental detector" help (Not working? Request support / Report a bug); null where no host provides it. */
private val LocalExperimentalHelp = androidx.compose.runtime.staticCompositionLocalOf<(() -> Unit)?> { null }

@Composable
internal fun ExperimentalHelpDialog(onRequest: () -> Unit, onBug: () -> Unit, onClose: () -> Unit) {
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.dreq_exp_sheet_title)) },
        text = { Text(stringResource(R.string.dreq_exp_sheet_body)) },
        confirmButton = {
            FtDialogConfirmButton(onClick = onRequest, modifier = Modifier.semantics { testTag = "experimental_request_support" }) {
                Text(stringResource(R.string.dreq_exp_not_working))
            }
        },
        dismissButton = {
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FtDialogDismissButton(onClick = onBug) { Text(stringResource(R.string.dreq_exp_bug)) }
                FtDialogDismissButton(onClick = onClose) { Text(stringResource(R.string.dreq_exp_close)) }
            }
        },
    )
}

/**
 * The Bluetooth scan found nothing. One question decides where the user goes: a detector that FieldTick does support
 * but cannot find is a bug; anything else is a support request for the new detector.
 */
@Composable
private fun ScanEmptyHelp(onSupported: () -> Unit, onNotSupported: () -> Unit) {
    Column(Modifier.padding(top = 8.dp).semantics { testTag = "scan_empty_help" }, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.dreq_scan_empty_title), style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
        Text(stringResource(R.string.dreq_scan_empty_q), style = MaterialTheme.typography.bodyMedium)
        androidx.compose.material3.OutlinedButton(onClick = onSupported, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics { testTag = "scan_empty_supported" }) {
            Text(stringResource(R.string.dreq_scan_empty_yes))
        }
        androidx.compose.material3.OutlinedButton(onClick = onNotSupported, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics { testTag = "scan_empty_unsupported" }) {
            Text(stringResource(R.string.dreq_scan_empty_no))
        }
    }
}

private fun tabLabelRes(tab: ConnectTab): Int = when (tab) {
    ConnectTab.BLUETOOTH -> R.string.ft_connect_tab_bluetooth
    ConnectTab.USB -> R.string.ft_connect_tab_usb
    ConnectTab.NETWORK -> R.string.ft_connect_tab_network
    ConnectTab.AUDIO -> R.string.ft_connect_tab_audio
    ConnectTab.SIMULATOR -> R.string.ft_connect_tab_simulator
}

private fun tabIcon(tab: ConnectTab): ImageVector = when (tab) {
    ConnectTab.BLUETOOTH -> Icons.AutoMirrored.Rounded.BluetoothSearching
    ConnectTab.USB -> Icons.Rounded.Usb
    ConnectTab.NETWORK -> Icons.Rounded.Router
    ConnectTab.AUDIO -> Icons.Rounded.GraphicEq
    ConnectTab.SIMULATOR -> Icons.Rounded.Science
}

private fun signalIcon(rssi: Int?): ImageVector = when {
    rssi == null -> Icons.Rounded.Bluetooth
    rssi >= -70 -> Icons.Rounded.SignalCellularAlt
    rssi >= -85 -> Icons.Rounded.SignalCellularAlt2Bar
    else -> Icons.Rounded.SignalCellularAlt1Bar
}

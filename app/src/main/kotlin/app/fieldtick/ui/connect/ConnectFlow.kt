@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.ui.connect

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.BluetoothSearching
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material.icons.outlined.BluetoothConnected
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material.icons.outlined.SignalCellularAlt
import androidx.compose.material.icons.outlined.SignalCellularAlt1Bar
import androidx.compose.material.icons.outlined.SignalCellularAlt2Bar
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.fieldtick.R
import app.fieldtick.app
import app.fieldtick.model.LinkState
import app.fieldtick.session.Target
import app.fieldtick.session.isSimulated
import app.fieldtick.settings.FoundDetector
import app.fieldtick.settings.components.ShapeIcon
import kotlinx.coroutines.launch

/**
 * "Connect a detector" flow shared by the Live screen's Connect button (and anything else):
 * permissions → remembered detector / scan list / simulator → CompanionDeviceManager offer → start.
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
    // The sheet survives rotation / theme changes (its permission and CDM launchers re-register with it).
    saver = androidx.compose.runtime.saveable.Saver(save = { it.visible }, restore = { v -> ConnectFlow().apply { visible = v } }),
) { ConnectFlow() }

/** Renders the flow's sheet/dialogs while [ConnectFlow.visible]. Place once in the shell. */
@Composable
fun ConnectFlowHost(flow: ConnectFlow) {
    if (!flow.visible) return
    val context = LocalContext.current
    val vm: ConnectFlowViewModel = viewModel(factory = ConnectFlowViewModel.factory(context.app))
    val state by vm.state.collectAsStateWithLifecycle()
    var gateMessage by remember { mutableStateOf<GateMessage?>(null) }
    var granted by remember { mutableStateOf(SurveyPermissions.bluetoothGranted(context)) }
    val gate = rememberBluetoothGate { msg ->
        if (msg != GateMessage.NoLocation) vm.cancelConnect()
        gateMessage = msg
        granted = SurveyPermissions.bluetoothGranted(context)
    }
    val linker = rememberCompanionLinker()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()

    fun dismiss() {
        vm.onClose()
        scope.launch { sheetState.hide() }.invokeOnCompletion { flow.close() }
    }

    fun connected(t: Target) {
        vm.connect(t)
        BatteryExemption.requestOnce(context)
        dismiss()
    }

    fun search() {
        gateMessage = null
        gate.run {
            granted = true
            vm.startScan()
        }
    }

    LaunchedEffect(Unit) {
        vm.onOpen()
        search()
    }
    LifecycleResumeEffect(Unit) {
        granted = SurveyPermissions.bluetoothGranted(context)
        onPauseOrDispose { }
    }

    ModalBottomSheet(
        onDismissRequest = { vm.onClose(); flow.close() },
        sheetState = sheetState,
        modifier = Modifier.semantics { testTag = "connect_sheet" },
    ) {
        ConnectSheetContent(
            state = state,
            bluetoothGranted = granted,
            gateMessage = gateMessage,
            onAllow = { search() },
            onOpenSettings = { SurveyPermissions.openAppSettings(context) },
            onSearch = { search() },
            onStop = vm::stopScan,
            onReconnect = { t -> gate.run(requireAdapter = !t.isSimulated) { connected(t) } },
            onPick = { d ->
                val t = vm.prepareConnect(d.address)
                gate.run { linker.associateThenConnect(t) { connected(it) } }
            },
            onSimulator = { id -> gate.run(requireAdapter = false) { connected(Target.simulatorFor(id)) } },
            onDone = { dismiss() },
        )
    }
}

@Composable
internal fun ConnectSheetContent(
    state: ConnectUiState,
    bluetoothGranted: Boolean,
    gateMessage: GateMessage?,
    onAllow: () -> Unit,
    onOpenSettings: () -> Unit,
    onSearch: () -> Unit,
    onStop: () -> Unit,
    onReconnect: (Target) -> Unit,
    onPick: (FoundDetector) -> Unit,
    /** Starts the simulator of the given driver id ("simulator" = the RadiaCode demo). */
    onSimulator: (String) -> Unit,
    onDone: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val scan = state.scan
    val busy = scan.connectingAddress != null
    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(horizontal = 24.dp)
            .padding(bottom = 24.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(56.dp), contentAlignment = Alignment.Center) {
                if (scan.scanning) {
                    LoadingIndicator(Modifier.size(56.dp))
                } else {
                    ShapeIcon(Icons.AutoMirrored.Outlined.BluetoothSearching, MaterialShapes.Cookie9Sided.toShape(), cs.primaryContainer, cs.onPrimaryContainer)
                }
            }
            Spacer(Modifier.size(16.dp))
            Text(stringResource(R.string.ft_setup_connect_title), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
        }
        Spacer(Modifier.size(8.dp))
        Text(stringResource(R.string.ft_setup_connect_subtitle), style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)

        if (!bluetoothGranted || gateMessage != null) {
            Spacer(Modifier.size(16.dp))
            Card(
                colors = CardDefaults.cardColors(containerColor = cs.errorContainer, contentColor = cs.onErrorContainer),
                shape = MaterialTheme.shapes.large,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        if (gateMessage != null) stringResource(gateMessage.text) else stringResource(R.string.ft_setup_connect_permission_title),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    if (gateMessage == null) {
                        Spacer(Modifier.size(4.dp))
                        Text(stringResource(R.string.ft_setup_connect_permission_body), style = MaterialTheme.typography.bodyMedium)
                    }
                    Spacer(Modifier.size(8.dp))
                    if (gateMessage?.opensSettings == true) {
                        FilledTonalButton(onClick = onOpenSettings) { Text(stringResource(R.string.ft_setup_action_settings)) }
                    } else if (gateMessage != GateMessage.NoLocation) {
                        FilledTonalButton(onClick = onAllow) { Text(stringResource(R.string.ft_setup_connect_grant)) }
                    }
                }
            }
        }

        state.remembered?.let { r ->
            Spacer(Modifier.size(16.dp))
            val current = state.isCurrent(r)
            Card(
                shape = MaterialTheme.shapes.extraLarge,
                colors = CardDefaults.cardColors(containerColor = cs.primaryContainer, contentColor = cs.onPrimaryContainer),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.ft_setup_connect_remembered), style = MaterialTheme.typography.labelLarge)
                        Text(r.name, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            r.address + (state.rememberedRssi?.let { " · " + stringResource(R.string.ft_setup_connect_rssi, it) } ?: ""),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Spacer(Modifier.size(12.dp))
                    if (current) {
                        if (state.link == LinkState.CONNECTED) {
                            Icon(Icons.Outlined.BluetoothConnected, null)
                            Spacer(Modifier.size(6.dp))
                            Text(stringResource(R.string.ft_setup_connect_connected), style = MaterialTheme.typography.labelLarge)
                        } else {
                            LoadingIndicator(Modifier.size(40.dp))
                        }
                    } else {
                        Button(onClick = { onReconnect(r) }, enabled = !busy) { Text(stringResource(R.string.ft_setup_connect_connect)) }
                    }
                }
            }
        }

        Spacer(Modifier.size(20.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.ft_setup_connect_found), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            if (scan.scanning) {
                TextButton(onClick = onStop) { Text(stringResource(R.string.ft_setup_connect_stop)) }
            } else {
                TextButton(onClick = onSearch, enabled = !busy) {
                    Text(stringResource(if (state.searched) R.string.ft_setup_connect_search_again else R.string.ft_setup_connect_search))
                }
            }
        }
        if (scan.scanning && scan.devices.isEmpty()) {
            Text(stringResource(R.string.ft_setup_connect_scanning), style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
        }
        scan.error?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium, color = cs.error)
        }
        if (!scan.scanning && state.searched && scan.devices.isEmpty() && scan.error == null) {
            Text(stringResource(R.string.ft_setup_connect_none), style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(top = 4.dp)) {
            scan.devices.forEach { d ->
                val connecting = scan.connectingAddress == d.address
                SheetRow(
                    icon = signalIcon(d.rssiDbm),
                    title = d.name,
                    subtitle = listOfNotNull(d.vendorLabel, d.address).joinToString(" · "),
                    trailing = {
                        if (connecting) LoadingIndicator(Modifier.size(32.dp))
                        else d.rssiDbm?.let { Text(stringResource(R.string.ft_setup_connect_rssi, it), style = MaterialTheme.typography.labelLarge, color = cs.primary) }
                    },
                    enabled = !busy,
                    onClick = { onPick(d) },
                )
            }
            if (state.showSimulator) {
                val current = state.isCurrent(Target.Simulator)
                SheetRow(
                    icon = Icons.Outlined.Science,
                    title = stringResource(R.string.ft_setup_connect_simulator),
                    subtitle = stringResource(R.string.ft_setup_connect_simulator_summary),
                    trailing = { if (current) Text(stringResource(R.string.ft_setup_connect_in_use), style = MaterialTheme.typography.labelLarge, color = cs.primary) },
                    enabled = !busy && !current,
                    onClick = { onSimulator(Target.SIMULATOR_DRIVER) },
                )
            }
            // Developer mode: simulators of the other drivers (capability-gated paths: no spectrum, derived dose …).
            state.driverSimulators.forEach { (id, label) ->
                val current = state.isCurrent(Target.DriverSimulator(id))
                SheetRow(
                    icon = Icons.Outlined.Science,
                    title = label,
                    subtitle = stringResource(R.string.ft_setup_connect_simulator_summary),
                    trailing = { if (current) Text(stringResource(R.string.ft_setup_connect_in_use), style = MaterialTheme.typography.labelLarge, color = cs.primary) },
                    enabled = !busy && !current,
                    onClick = { onSimulator(id) },
                )
            }
        }

        Spacer(Modifier.size(16.dp))
        Row(verticalAlignment = Alignment.Top) {
            Icon(Icons.Outlined.Hub, null, Modifier.size(18.dp), tint = cs.onSurfaceVariant)
            Spacer(Modifier.size(8.dp))
            Text(stringResource(R.string.ft_setup_connect_cdm_note), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
        }
        if (state.running) {
            Spacer(Modifier.size(8.dp))
            TextButton(onClick = onDone, modifier = Modifier.align(Alignment.End)) { Text(stringResource(R.string.ft_setup_ok)) }
        }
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
) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        ListItem(
            headlineContent = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            supportingContent = { Text(subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingContent = { Icon(icon, null) },
            trailingContent = trailing,
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            modifier = Modifier.clickable(enabled = enabled, onClick = onClick),
        )
    }
}

private fun signalIcon(rssi: Int?): ImageVector = when {
    rssi == null -> Icons.Outlined.Bluetooth
    rssi >= -70 -> Icons.Outlined.SignalCellularAlt
    rssi >= -85 -> Icons.Outlined.SignalCellularAlt2Bar
    else -> Icons.Outlined.SignalCellularAlt1Bar
}

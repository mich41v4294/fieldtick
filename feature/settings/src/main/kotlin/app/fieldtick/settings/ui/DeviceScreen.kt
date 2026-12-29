@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.settings.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.BluetoothSearching
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.BatteryStd
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Campaign
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.FactCheck
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.SettingsBackupRestore
import androidx.compose.material.icons.rounded.SignalCellularAlt
import androidx.compose.material.icons.rounded.SignalCellularAlt1Bar
import androidx.compose.material.icons.rounded.SignalCellularAlt2Bar
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Thermostat
import androidx.compose.material3.Surface
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.fieldtick.model.DoseFormat
import app.fieldtick.model.LinkState
import app.fieldtick.designsystem.ExperimentalBadge
import app.fieldtick.settings.DeviceActions
import app.fieldtick.settings.DeviceCommand
import app.fieldtick.settings.DeviceTransport
import app.fieldtick.settings.DeviceUiState
import app.fieldtick.settings.FoundDetector
import app.fieldtick.settings.R
import app.fieldtick.settings.components.ConfirmDialog
import app.fieldtick.settings.components.ContentRow
import app.fieldtick.settings.components.NavRow
import app.fieldtick.settings.components.NoticeButton
import app.fieldtick.settings.components.NoticeCard
import app.fieldtick.settings.components.NoticeKind
import app.fieldtick.settings.components.RowIcon
import app.fieldtick.settings.components.SettingsGroup
import app.fieldtick.settings.components.SettingsScaffold
import app.fieldtick.settings.components.ShapeIcon
import app.fieldtick.settings.components.block
import app.fieldtick.settings.components.group
import app.fieldtick.settings.logic.Fmt
import app.fieldtick.settings.logic.SignalQuality
import app.fieldtick.designsystem.FtTonalButton

private enum class DeviceConfirm { RESET_DOSE, RESET_SPECTRUM, FORGET, RELEASE }

/**
 * Detector screen: identity, health, connection quality, detector-side settings and actions,
 * plus pairing (scan list) when no detector is set up.
 */
@Composable
fun DeviceScreen(state: DeviceUiState, actions: DeviceActions, modifier: Modifier = Modifier) {
    val locale = currentLocale()
    val connected = state.link == LinkState.CONNECTED
    val idle = connected && state.busy == null
    var confirm by rememberSaveable { mutableStateOf<DeviceConfirm?>(null) }
    var dialog by remember { mutableStateOf<DeviceDialog?>(null) }
    val id = state.identity
    val motion = MaterialTheme.motionScheme

    SettingsScaffold(
        title = stringResource(R.string.device_title),
        subtitle = id?.serial,
        onBack = actions::onBack,
        modifier = modifier,
    ) {
        if (id == null) {
            block("pair", topPadding = false) { PairCard(state, actions) }
            block("found", topPadding = false) {
                AnimatedVisibility(
                    visible = state.scan.devices.isNotEmpty(),
                    enter = fadeIn(animationSpec = motion.fastSpatialSpec()) +
                        expandVertically(animationSpec = motion.fastSpatialSpec()),
                    exit = fadeOut(animationSpec = motion.fastSpatialSpec()) +
                        shrinkVertically(animationSpec = motion.fastSpatialSpec()),
                    label = "found-detectors",
                ) {
                    SettingsGroup(header = stringResource(R.string.device_found_header)) {
                        state.scan.devices.forEach { d -> row { FoundRow(it, d, state.scan.connectingAddress, actions) } }
                    }
                }
            }
            // The log of past checks stays reachable while no detector is paired or connected.
            group("check_source_unpaired") {
                row {
                    NavRow(
                        it, stringResource(R.string.device_check_source), onClick = actions::onOpenCheckSource,
                        summary = stringResource(R.string.device_check_source_summary), leading = { RowIcon(Icons.Rounded.FactCheck) },
                    )
                }
            }
            if (state.companionSupported) {
                block("cdm_explainer") {
                    NoticeCard(
                        NoticeKind.INFO,
                        title = stringResource(R.string.device_cdm_title),
                        body = stringResource(R.string.device_cdm_body),
                        icon = Icons.Rounded.Hub,
                    )
                }
            }
            deviceValueDisplaySection(state, actions)
            group("add_detector") {
                row {
                    NavRow(
                        it, stringResource(R.string.device_request_support), onClick = actions::onOpenDetectorRequest,
                        summary = stringResource(R.string.device_request_support_summary), leading = { RowIcon(Icons.Rounded.Add) }, showChevron = false,
                    )
                }
            }
            return@SettingsScaffold
        }

        block("hero", topPadding = false) { DeviceHeroCard(state, actions) }

        if (state.poweredOff && state.link == LinkState.DISCONNECTED) {
            block("powered_off") {
                NoticeCard(
                    NoticeKind.INFO,
                    title = stringResource(R.string.device_powered_off_title),
                    body = stringResource(R.string.device_powered_off_body),
                    actions = { NoticeButton(onClick = actions::onReconnect) { Text(stringResource(R.string.device_powered_off_action)) } },
                )
            }
        }
        state.linkProblem?.let { problem ->
            block("link_problem") {
                NoticeCard(NoticeKind.WARNING, title = stringResource(R.string.device_link_problem_title), body = problem)
            }
        }
        state.usbBatteryDrainNotice?.let { notice ->
            block("usb_battery_drain") {
                NoticeCard(
                    NoticeKind.INFO,
                    title = stringResource(R.string.device_power_header),
                    body = notice,
                )
            }
        }
        if (state.handOffReview) {
            block("handoff") {
                NoticeCard(
                    NoticeKind.WARNING,
                    title = stringResource(R.string.device_handoff_title),
                    body = stringResource(R.string.device_handoff_body),
                    icon = Icons.Rounded.SettingsBackupRestore,
                    actions = { NoticeButton(onClick = actions::onOpenDetectorDetails) { Text(stringResource(R.string.device_handoff_action)) } },
                )
            }
        }
        if (state.doseRateDerived) {
            block("derived") {
                NoticeCard(
                    NoticeKind.INFO,
                    title = stringResource(R.string.device_dose_derived_title),
                    body = stringResource(R.string.device_dose_derived_body),
                )
            }
        }

        if (state.companionSupported && !state.companionAssociated) {
            block("cdm") {
                NoticeCard(
                    NoticeKind.INFO,
                    title = stringResource(R.string.device_cdm_title),
                    body = stringResource(R.string.device_cdm_body),
                    icon = Icons.Rounded.Hub,
                    actions = { NoticeButton(onClick = actions::onAssociateCompanion) { Text(stringResource(R.string.device_cdm_action)) } },
                )
            }
        }

        deviceDisplaySection(state, actions, idle) { dialog = it }
        deviceSoundSection(state, actions, idle)
        deviceAlarmsSection(state, idle) { dialog = it }
        deviceUnitsSection(state, actions, idle)
        deviceValueDisplaySection(state, actions)
        deviceMeasurementSection(state)
        deviceBackupSection(state, actions)

        val f = state.features
        if (f.doseReset || f.spectrumReset) group("reset", header = { stringResource(R.string.device_reset_header) }) {
            if (f.doseReset) row {
                NavRow(
                    it, stringResource(R.string.device_reset_dose), onClick = { confirm = DeviceConfirm.RESET_DOSE },
                    summary = stringResource(R.string.device_reset_dose_summary), leading = { RowIcon(Icons.Rounded.RestartAlt) },
                    enabled = connected && state.busy == null, showChevron = false,
                    trailing = if (state.busy == DeviceCommand.RESET_DOSE) { { LoadingIndicator(Modifier.size(32.dp)) } } else null,
                )
            }
            if (f.spectrumReset) row {
                NavRow(
                    it, stringResource(R.string.device_reset_spectrum), onClick = { confirm = DeviceConfirm.RESET_SPECTRUM },
                    summary = stringResource(R.string.device_reset_spectrum_summary), leading = { RowIcon(Icons.Rounded.Science) },
                    enabled = connected && state.busy == null, showChevron = false,
                    trailing = if (state.busy == DeviceCommand.RESET_SPECTRUM) { { LoadingIndicator(Modifier.size(32.dp)) } } else null,
                )
            }
        }

        devicePowerSection(state) { dialog = it }
        deviceUnsupportedSection(state)

        group("link", header = { stringResource(R.string.device_link_header) }) {
            row {
                val rssi = state.rssiDbm
                ContentRow(
                    it,
                    leading = { RowIcon(signalIcon(rssi)) },
                    trailing = {
                        Text(
                            if (rssi == null) stringResource(R.string.value_unknown) else stringResource(R.string.device_rssi_value, DoseFormat.fixed(rssi.toDouble(), 0, java.util.Locale.getDefault())),
                            style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                        )
                    },
                    supporting = { Text(if (rssi == null) stringResource(R.string.device_rssi_unknown) else signalQualityLabel(SignalQuality.of(rssi))) },
                ) { Text(stringResource(R.string.device_rssi)) }
            }
            row {
                StatRow(it, Icons.Rounded.Sync, stringResource(R.string.device_reconnects), state.reconnects.toString(), stringResource(R.string.device_reconnects_summary))
            }
            row {
                StatRow(it, Icons.Rounded.Memory, stringResource(R.string.device_incomplete), state.incompleteBuffers.toString(), stringResource(R.string.device_incomplete_summary))
            }
            row {
                StatRow(
                    it, Icons.Rounded.MonitorHeart, stringResource(R.string.device_last_data),
                    state.lastDataAgeMs?.let { a -> Fmt.secondsFromMs(a, locale) } ?: stringResource(R.string.value_unknown),
                    linkStateLabel(state.link),
                )
            }
        }

        group("identity", header = { stringResource(R.string.device_identity_header) }) {
            row { StatRow(it, null, stringResource(R.string.device_model), id.model) }
            row { StatRow(it, null, stringResource(R.string.device_serial), id.serial) }
            row {
                StatRow(it, null, stringResource(R.string.device_firmware), id.firmware, id.firmwareBuild)
            }
            id.bootloader?.let { boot -> row { StatRow(it, null, stringResource(R.string.device_bootloader), boot) } }
            id.configSource?.let { src -> row { StatRow(it, null, stringResource(R.string.device_config_source), src, stringResource(R.string.device_config_source_summary)) } }
            id.address?.let { addr -> row { StatRow(it, null, stringResource(R.string.device_address), addr) } }
            if (f.details) row {
                NavRow(
                    it, stringResource(R.string.device_details), onClick = actions::onOpenDetectorDetails,
                    summary = stringResource(R.string.device_details_summary), leading = { RowIcon(Icons.Rounded.Memory) },
                )
            }
            row {
                NavRow(
                    it, stringResource(R.string.device_check_source), onClick = actions::onOpenCheckSource,
                    summary = stringResource(R.string.device_check_source_summary), leading = { RowIcon(Icons.Rounded.FactCheck) },
                )
            }
        }

        group("connection", header = { stringResource(R.string.device_connection_header) }) {
            row {
                NavRow(
                    it, stringResource(R.string.device_request_support), onClick = actions::onOpenDetectorRequest,
                    summary = stringResource(R.string.device_request_support_summary), leading = { RowIcon(Icons.Rounded.Add) }, showChevron = false,
                )
            }
            if (state.link == LinkState.DISCONNECTED) {
                row {
                    NavRow(
                        it, stringResource(R.string.device_reconnect), onClick = actions::onReconnect,
                        summary = stringResource(R.string.device_reconnect_summary), leading = { RowIcon(transportIcon(state.transport)) }, showChevron = false,
                    )
                }
            } else {
                row {
                    NavRow(
                        it, stringResource(R.string.device_release), onClick = { confirm = DeviceConfirm.RELEASE },
                        summary = stringResource(R.string.device_release_summary), leading = { RowIcon(Icons.Rounded.LinkOff) }, showChevron = false,
                    )
                }
            }
            row {
                NavRow(
                    it, stringResource(R.string.diag_title), onClick = actions::onOpenDiagnostics,
                    summary = stringResource(R.string.settings_diag_summary), leading = { RowIcon(Icons.Rounded.MonitorHeart) },
                )
            }
            row {
                NavRow(
                    it, stringResource(R.string.device_forget), onClick = { confirm = DeviceConfirm.FORGET },
                    summary = stringResource(R.string.device_forget_summary),
                    leading = { RowIcon(Icons.Rounded.DeleteForever, tint = MaterialTheme.colorScheme.error) }, showChevron = false,
                )
            }
        }

        deviceDeveloperSection(state) { dialog = it }
    }

    DeviceSettingsDialog(dialog, state, actions) { dialog = null }
    state.restorePreview?.let { p -> RestorePreviewDialog(p, actions::onConfirmRestore, actions::onDismissRestore) }

    when (confirm) {
        DeviceConfirm.RESET_DOSE -> ConfirmDialog(
            stringResource(R.string.device_reset_dose_q), stringResource(R.string.device_reset_dose_text),
            stringResource(R.string.device_reset), actions::onResetDose, { confirm = null },
        )
        DeviceConfirm.RESET_SPECTRUM -> ConfirmDialog(
            stringResource(R.string.device_reset_spectrum_q), stringResource(R.string.device_reset_spectrum_text),
            stringResource(R.string.device_reset), actions::onResetSpectrum, { confirm = null },
        )
        DeviceConfirm.FORGET -> ConfirmDialog(
            stringResource(R.string.device_forget_q), stringResource(R.string.device_forget_text),
            stringResource(R.string.device_forget), actions::onForget, { confirm = null },
        )
        DeviceConfirm.RELEASE -> ConfirmDialog(
            stringResource(R.string.device_release_q), stringResource(R.string.device_release_text),
            stringResource(R.string.device_release), actions::onRelease, { confirm = null }, destructive = false,
        )
        null -> Unit
    }
}

@Composable
private fun DeviceHeroCard(state: DeviceUiState, actions: DeviceActions) {
    val cs = MaterialTheme.colorScheme
    val id = state.identity ?: return
    val connected = state.link == LinkState.CONNECTED
    val locale = currentLocale()
    Card(
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(
            containerColor = if (connected) cs.primaryContainer else cs.surfaceContainerHighest,
            contentColor = if (connected) cs.onPrimaryContainer else cs.onSurface,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (state.link == LinkState.CONNECTING || state.link == LinkState.RECONNECTING || state.link == LinkState.SCANNING) {
                    LoadingIndicator(Modifier.size(56.dp))
                } else {
                    Box(Modifier.size(56.dp), contentAlignment = Alignment.Center) {
                        ShapeIcon(
                            transportIcon(state.transport),
                            (if (connected) MaterialShapes.Cookie9Sided else MaterialShapes.Pentagon).toShape(),
                            if (connected) cs.primary else cs.outline,
                            if (connected) cs.onPrimary else cs.surface,
                        )
                    }
                }
                Spacer(Modifier.size(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        id.model + if (state.simulated) " · " + stringResource(R.string.device_simulated) else "",
                        style = MaterialTheme.typography.headlineSmall,
                    )
                    Text(
                        listOfNotNull(state.vendor, linkStateLabel(state.link)).joinToString(" · "),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            Spacer(Modifier.size(12.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                state.batteryPct?.let { pct ->
                    InfoPill(
                        if (state.charging == true) Icons.Rounded.BatteryChargingFull else Icons.Rounded.BatteryStd,
                        Fmt.percent(pct) + if (state.charging == true) " · " + stringResource(R.string.device_charging) else "",
                    )
                }
                state.temperatureC?.let { t ->
                    InfoPill(Icons.Rounded.Thermostat, Fmt.decimal(t, locale, 1) + "\u00A0°C")
                }
            }
            Spacer(Modifier.size(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (state.features.locator) {
                    Button(onClick = actions::onLocator, enabled = connected && state.busy == null) {
                        Icon(Icons.Rounded.Campaign, null, Modifier.size(18.dp))
                        Spacer(Modifier.size(8.dp))
                        Text(stringResource(R.string.device_locator))
                    }
                }
                if (state.features.timeSync) {
                    FilledTonalButton(onClick = actions::onSyncTime, enabled = connected && state.busy == null) {
                        Icon(Icons.Rounded.Sync, null, Modifier.size(18.dp))
                        Spacer(Modifier.size(8.dp))
                        Text(stringResource(R.string.device_sync_time))
                    }
                }
            }
            val busy = state.busy
            val result = state.lastResult
            if (busy == DeviceCommand.LOCATOR || busy == DeviceCommand.SYNC_TIME) {
                Spacer(Modifier.size(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    LoadingIndicator(Modifier.size(24.dp))
                    Spacer(Modifier.size(8.dp))
                    Text(stringResource(R.string.device_working), style = MaterialTheme.typography.bodyMedium)
                }
            } else if (result != null) {
                Spacer(Modifier.size(8.dp))
                Text(result, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

/** Non-interactive value pill (battery, temperature). */
@Composable
private fun InfoPill(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String) {
    Surface(
        shape = androidx.compose.foundation.shape.CircleShape,
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.6f),
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(18.dp))
            Spacer(Modifier.size(6.dp))
            Text(text, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun PairCard(state: DeviceUiState, actions: DeviceActions) {
    val cs = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme
    val scan = state.scan
    Card(
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = cs.surfaceContainerHighest),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            if (scan.scanning) LoadingIndicator(Modifier.size(72.dp))
            else ShapeIcon(Icons.AutoMirrored.Rounded.BluetoothSearching, MaterialShapes.Cookie9Sided.toShape(), cs.primaryContainer, cs.onPrimaryContainer)
            Spacer(Modifier.size(12.dp))
            Text(
                stringResource(if (scan.scanning) R.string.device_scanning else R.string.device_pair_title),
                style = MaterialTheme.typography.titleLarge,
            )
            Spacer(Modifier.size(4.dp))
            Text(
                stringResource(R.string.device_pair_body), style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            scan.error?.let {
                Spacer(Modifier.size(8.dp))
                Text(it, color = cs.error, style = MaterialTheme.typography.bodyMedium)
            }
            Spacer(Modifier.size(16.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
                AnimatedContent(
                    targetState = scan.scanning,
                    label = "scan-button",
                    transitionSpec = {
                        fadeIn(animationSpec = motion.fastSpatialSpec()) togetherWith
                            fadeOut(animationSpec = motion.fastSpatialSpec())
                    },
                ) { scanning ->
                    if (scanning) {
                        FilledTonalButton(onClick = actions::onStopScan) { Text(stringResource(R.string.device_stop_scan)) }
                    } else {
                        Button(onClick = actions::onStartScan) { Text(stringResource(R.string.device_scan)) }
                    }
                }
                FtTonalButton(onClick = actions::onUseSimulator) { Text(stringResource(R.string.device_use_simulator)) }
            }
        }
    }
}

@Composable
private fun FoundRow(shapes: androidx.compose.material3.ListItemShapes, d: FoundDetector, connectingAddress: String?, actions: DeviceActions) {
    val connecting = connectingAddress == d.address
    val motion = MaterialTheme.motionScheme
    NavRow(
        shapes, d.name, onClick = { actions.onConnect(d.address) },
        summary = d.address + (d.rssiDbm?.let { " · " + stringResource(R.string.device_rssi_value, DoseFormat.fixed(it.toDouble(), 0, java.util.Locale.getDefault())) } ?: ""),
        leading = { RowIcon(signalIcon(d.rssiDbm)) },
        enabled = connectingAddress == null,
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (d.experimental) {
                    ExperimentalBadge(
                        text = stringResource(R.string.device_experimental_badge),
                        contentDescription = stringResource(R.string.device_experimental_badge_desc),
                    )
                }
                Crossfade(
                    targetState = connecting,
                    animationSpec = motion.fastSpatialSpec(),
                    label = "detector-connect-state",
                ) { connectingNow ->
                    if (connectingNow) {
                        LoadingIndicator(Modifier.size(32.dp))
                    } else {
                        Text(stringResource(R.string.device_connect), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        },
        showChevron = false,
    )
}

@Composable
private fun StatRow(
    shapes: androidx.compose.material3.ListItemShapes,
    icon: androidx.compose.ui.graphics.vector.ImageVector?,
    title: String,
    value: String,
    summary: String? = null,
) {
    ContentRow(
        shapes,
        leading = icon?.let { { RowIcon(it) } },
        trailing = {
            Text(
                value, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        },
        supporting = summary?.let { { Text(it) } },
    ) { Text(title) }
}

private fun signalIcon(rssi: Int?) = when (rssi?.let { SignalQuality.of(it) }) {
    SignalQuality.EXCELLENT, SignalQuality.GOOD -> Icons.Rounded.SignalCellularAlt
    SignalQuality.FAIR -> Icons.Rounded.SignalCellularAlt2Bar
    else -> Icons.Rounded.SignalCellularAlt1Bar
}

@Composable
private fun signalQualityLabel(q: SignalQuality): String = stringResource(
    when (q) {
        SignalQuality.EXCELLENT -> R.string.signal_excellent
        SignalQuality.GOOD -> R.string.signal_good
        SignalQuality.FAIR -> R.string.signal_fair
        SignalQuality.WEAK -> R.string.signal_weak
    },
)

private fun transportIcon(transport: DeviceTransport): androidx.compose.ui.graphics.vector.ImageVector = when (transport) {
    DeviceTransport.BLUETOOTH -> Icons.Rounded.Bluetooth
    DeviceTransport.USB -> Icons.Rounded.Usb
    DeviceTransport.NETWORK -> Icons.Rounded.Wifi
    DeviceTransport.AUDIO -> Icons.Rounded.Mic
    DeviceTransport.SIMULATOR -> Icons.Rounded.Science
}

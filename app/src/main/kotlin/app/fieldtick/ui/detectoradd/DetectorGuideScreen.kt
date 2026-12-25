@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.ui.detectoradd

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import app.fieldtick.R
import app.fieldtick.detector.Capability
import app.fieldtick.model.LinkState
import app.fieldtick.session.Target
import java.util.Locale

/** Side effects requested by the guided screen. */
interface DetectorGuideActions {
    fun onSelectDriver(key: String) {}
    fun onSelectManual() {}
    fun onManualChange(config: DetectorGuideManualConfig) {}
    fun onOpenConnectionSetup() {}
    fun onConnectManual() {}
    fun onContinueObservations() {}
    fun onShowActions() {}
    fun onBeginAction(kind: DetectorGuideActionKind, title: String, instruction: String) {}
    fun onNoteChange(id: String, note: String) {}
    fun onFinishAction(note: String) {}
    fun onSkipAction() {}
    fun onCaptureSettings() {}
    fun onCreateReport() {}
    fun onShareReport() {}
    fun onRestart() {}
}

/** Material 3 Expressive UI for the universal detector-addition flow. */
@Composable
fun DetectorGuideScreen(
    state: DetectorGuideUiState,
    actions: DetectorGuideActions,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            stringResource(R.string.guide_title),
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.semantics { heading() },
        )
        Text(stringResource(R.string.guide_intro), style = MaterialTheme.typography.bodyLarge)
        StepIndicator(state.step)
        state.notice?.let { notice -> Text(notice, color = MaterialTheme.colorScheme.primary) }
        if (state.step != DetectorGuideStep.DRIVER) {
            // On the driver page the errors belong directly above the manual configuration tile,
            // not at the top of the screen where they are easy to miss next to the Connect button.
            state.manualError?.let { error ->
                Text("${stringResource(R.string.guide_manual_error)}: $error", color = MaterialTheme.colorScheme.error)
            }
            state.error?.let { error -> Text(error, color = MaterialTheme.colorScheme.error) }
        }

        when (state.step) {
            DetectorGuideStep.DRIVER -> DriverPage(state, actions)
            DetectorGuideStep.CONNECTION -> ConnectionPage(state, actions)
            DetectorGuideStep.OBSERVATIONS -> ObservationsPage(state, actions)
            DetectorGuideStep.ACTIONS -> ActionsPage(state, actions)
            DetectorGuideStep.REPORT -> ReportPage(state, actions)
        }
    }
}

@Composable
private fun StepIndicator(current: DetectorGuideStep) {
    val steps = listOf(
        DetectorGuideStep.DRIVER to R.string.guide_step_driver,
        DetectorGuideStep.CONNECTION to R.string.guide_step_connection,
        DetectorGuideStep.OBSERVATIONS to R.string.guide_step_observations,
        DetectorGuideStep.ACTIONS to R.string.guide_step_actions,
        DetectorGuideStep.REPORT to R.string.guide_step_report,
    )
    val currentLabel = stringResource(R.string.guide_step_current)
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        steps.forEach { (step, label) ->
            // A filled pill for the active stage and an outlined pill for the others: the difference
            // is a shape/fill contrast, not just a text tint, and TalkBack hears which stage is current.
            val active = step == current
            Surface(
                shape = MaterialTheme.shapes.small,
                color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                contentColor = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                border = if (active) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.semantics(mergeDescendants = true) {
                    testTag = "guide_step_${step.name.lowercase()}"
                    if (active) stateDescription = currentLabel
                },
            ) {
                Text(
                    stringResource(label),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }
    }
}

@Composable
private fun DriverPage(state: DetectorGuideUiState, actions: DetectorGuideActions) {
    Text(stringResource(R.string.guide_driver_help), style = MaterialTheme.typography.bodyMedium)
    Text(
        stringResource(R.string.guide_select_driver),
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.semantics { heading() },
    )
    state.drivers.forEach { choice ->
        val selected = choice.driverId == state.manual.driverId && choice.configId == state.manual.configId
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { actions.onSelectDriver(choice.key) }
                .semantics { testTag = "guide_driver_${choice.key}" },
        ) {
            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = selected, onClick = { actions.onSelectDriver(choice.key) })
                Column(Modifier.padding(start = 8.dp)) {
                    Text(choice.displayName, style = MaterialTheme.typography.titleSmall)
                    Text(
                        listOfNotNull(choice.vendor, choice.driverId, choice.configId?.let { stringResource(R.string.guide_saved_custom) })
                            .joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (choice.experimental) Text(stringResource(R.string.guide_driver_experimental), style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }

    // Last entry of the picking list: a way back to a full manual selection for a brand-new
    // detector, even after one of the options above was clicked.
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { actions.onSelectManual() }
            .semantics { testTag = "guide_driver_manual" },
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            RadioButton(selected = state.manualSelected, onClick = { actions.onSelectManual() })
            Column(Modifier.padding(start = 8.dp)) {
                Text(stringResource(R.string.guide_new_detector), style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.guide_new_detector_help), style = MaterialTheme.typography.bodySmall)
            }
        }
    }

    // Directly above the Manual / custom configuration tile the Connect button lives in.
    val manualError = state.manualError?.let { "${stringResource(R.string.guide_manual_error)}: $it" }
    val pageError = manualError ?: state.error
    if (pageError != null) {
        Text(
            pageError,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.semantics { testTag = "guide_manual_error" },
        )
    }

    GuideCard {
        Text(stringResource(R.string.guide_manual_configuration), style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(
            value = state.manual.driverId,
            onValueChange = { actions.onManualChange(state.manual.copy(driverId = it)) },
            label = { Text(stringResource(R.string.guide_driver_id)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = state.manual.displayName,
            onValueChange = { actions.onManualChange(state.manual.copy(displayName = it)) },
            label = { Text(stringResource(R.string.guide_display_name)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Text(stringResource(R.string.guide_transport), style = MaterialTheme.typography.labelLarge)
        val selectedChoice = state.drivers.firstOrNull {
            it.driverId == state.manual.driverId && it.configId == state.manual.configId
        }
        val transports = selectedChoice?.transports ?: DetectorGuideTransport.entries
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            transports.forEach { transport ->
                FilterChip(
                    selected = state.manual.transport == transport,
                    onClick = { actions.onManualChange(state.manual.copy(transport = transport)) },
                    label = { Text(transport.name) },
                )
            }
        }
        when (state.manual.transport) {
            DetectorGuideTransport.BLE, DetectorGuideTransport.SPP -> EndpointField(
                value = state.manual.endpoint,
                label = stringResource(if (state.manual.transport == DetectorGuideTransport.BLE) R.string.guide_endpoint_ble else R.string.guide_endpoint_spp),
                onValueChange = { actions.onManualChange(state.manual.copy(endpoint = it)) },
            )
            DetectorGuideTransport.USB -> {
                EndpointField(
                    value = state.manual.endpoint,
                    label = stringResource(R.string.guide_endpoint_usb),
                    onValueChange = { actions.onManualChange(state.manual.copy(endpoint = it)) },
                )
                OutlinedTextField(
                    value = state.manual.vendorId,
                    onValueChange = { actions.onManualChange(state.manual.copy(vendorId = it)) },
                    label = { Text(stringResource(R.string.guide_usb_vendor_id)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = state.manual.productId,
                    onValueChange = { actions.onManualChange(state.manual.copy(productId = it)) },
                    label = { Text(stringResource(R.string.guide_usb_product_id)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            DetectorGuideTransport.LAN -> {
                EndpointField(
                    value = state.manual.endpoint,
                    label = stringResource(R.string.guide_endpoint_lan),
                    onValueChange = { actions.onManualChange(state.manual.copy(endpoint = it)) },
                )
                OutlinedTextField(
                    value = state.manual.port,
                    onValueChange = { actions.onManualChange(state.manual.copy(port = it)) },
                    label = { Text(stringResource(R.string.guide_port)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = state.manual.url,
                    onValueChange = { actions.onManualChange(state.manual.copy(url = it)) },
                    label = { Text(stringResource(R.string.guide_url)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            DetectorGuideTransport.AUDIO -> {
                EndpointField(
                    value = state.manual.endpoint,
                    label = stringResource(R.string.guide_endpoint_audio),
                    onValueChange = { actions.onManualChange(state.manual.copy(endpoint = it)) },
                )
                OutlinedTextField(
                    value = state.manual.audioInputId,
                    onValueChange = { actions.onManualChange(state.manual.copy(audioInputId = it)) },
                    label = { Text(stringResource(R.string.guide_audio_input_id)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            DetectorGuideTransport.SIMULATOR -> Unit
        }
        OutlinedTextField(
            value = state.manual.configJson,
            onValueChange = { actions.onManualChange(state.manual.copy(configJson = it)) },
            label = { Text(stringResource(R.string.guide_config_json)) },
            minLines = 2,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick = actions::onOpenConnectionSetup) {
                Text(stringResource(R.string.guide_open_connection_setup))
            }
            Button(onClick = actions::onConnectManual) {
                Text(stringResource(R.string.guide_connect_manually))
            }
        }
    }
}

@Composable
private fun EndpointField(value: String, label: String, onValueChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun diagnosticLinkLabel(link: LinkState): String = when (link) {
    LinkState.DISCONNECTED -> stringResource(R.string.guide_disconnected)
    LinkState.SCANNING -> stringResource(R.string.guide_diagnostic_link_scanning)
    LinkState.CONNECTING -> stringResource(R.string.guide_diagnostic_link_connecting)
    LinkState.CONNECTED -> stringResource(R.string.guide_connected)
    LinkState.RECONNECTING -> stringResource(R.string.guide_diagnostic_link_reconnecting)
    LinkState.NO_DATA -> stringResource(R.string.guide_diagnostic_link_no_data)
}

@Composable
private fun diagnosticTargetLabel(target: Target): String = when (target) {
    is Target.Ble -> stringResource(R.string.guide_diagnostic_target_ble)
    is Target.Usb -> stringResource(R.string.guide_diagnostic_target_usb)
    is Target.Spp -> stringResource(R.string.guide_diagnostic_target_spp)
    is Target.Lan -> stringResource(R.string.guide_diagnostic_target_lan)
    is Target.Audio -> stringResource(R.string.guide_diagnostic_target_audio)
    Target.Simulator -> stringResource(R.string.guide_diagnostic_target_simulator)
    is Target.DriverSimulator -> stringResource(R.string.guide_diagnostic_target_driver_simulator)
}

@Composable
private fun diagnosticTransportLabel(transport: DetectorGuideTransport): String = when (transport) {
    DetectorGuideTransport.BLE -> stringResource(R.string.guide_diagnostic_target_ble)
    DetectorGuideTransport.SPP -> stringResource(R.string.guide_diagnostic_target_spp)
    DetectorGuideTransport.USB -> stringResource(R.string.guide_diagnostic_target_usb)
    DetectorGuideTransport.LAN -> stringResource(R.string.guide_diagnostic_target_lan)
    DetectorGuideTransport.AUDIO -> stringResource(R.string.guide_diagnostic_target_audio)
    DetectorGuideTransport.SIMULATOR -> stringResource(R.string.guide_diagnostic_target_simulator)
}

@Composable
private fun diagnosticCapabilityLabel(capability: Capability): String = when (capability) {
    Capability.LIVE_COUNT_RATE -> stringResource(R.string.guide_capability_live_count_rate)
    Capability.DOSE_RATE -> stringResource(R.string.guide_capability_dose_rate)
    Capability.DEVICE_UNCERTAINTY -> stringResource(R.string.guide_capability_device_uncertainty)
    Capability.INTERVAL_COUNTS -> stringResource(R.string.guide_capability_interval_counts)
    Capability.PULSE_EVENTS -> stringResource(R.string.guide_capability_pulse_events)
    Capability.ACCUMULATED_DOSE -> stringResource(R.string.guide_capability_accumulated_dose)
    Capability.BATTERY -> stringResource(R.string.guide_capability_battery)
    Capability.CHARGING_STATE -> stringResource(R.string.guide_capability_charging_state)
    Capability.TEMPERATURE -> stringResource(R.string.guide_capability_temperature)
    Capability.DEVICE_ALARM_EVENTS -> stringResource(R.string.guide_capability_device_alarm_events)
    Capability.SPECTRUM -> stringResource(R.string.guide_capability_spectrum)
    Capability.SPECTRUM_ACCUMULATED -> stringResource(R.string.guide_capability_spectrum_accumulated)
    Capability.SPECTRUM_RESET -> stringResource(R.string.guide_capability_spectrum_reset)
    Capability.DOSE_RESET -> stringResource(R.string.guide_capability_dose_reset)
    Capability.DEVICE_ALARM_LEVELS -> stringResource(R.string.guide_capability_device_alarm_levels)
    Capability.SOUND_CONTROL -> stringResource(R.string.guide_capability_sound_control)
    Capability.VIBRATION_CONTROL -> stringResource(R.string.guide_capability_vibration_control)
    Capability.ALERT_SOURCES -> stringResource(R.string.guide_capability_alert_sources)
    Capability.DISPLAY_CONTROL -> stringResource(R.string.guide_capability_display_control)
    Capability.LOCATOR_BEEP -> stringResource(R.string.guide_capability_locator_beep)
    Capability.TIME_SYNC -> stringResource(R.string.guide_capability_time_sync)
    Capability.DEVICE_UNITS -> stringResource(R.string.guide_capability_device_units)
    Capability.DEVICE_LANGUAGE -> stringResource(R.string.guide_capability_device_language)
    Capability.SETTINGS_BACKUP -> stringResource(R.string.guide_capability_settings_backup)
    Capability.ENERGY_CALIBRATION_WRITE -> stringResource(R.string.guide_capability_energy_calibration_write)
    Capability.POWER_OFF -> stringResource(R.string.guide_capability_power_off)
    Capability.REGISTER_WRITE -> stringResource(R.string.guide_capability_register_write)
    Capability.DIAGNOSTICS -> stringResource(R.string.guide_capability_diagnostics)
    Capability.FIRMWARE_INFO -> stringResource(R.string.guide_capability_firmware_info)
    Capability.FIRMWARE_UPDATE -> stringResource(R.string.guide_capability_firmware_update)
    Capability.REGISTER_BROWSER -> stringResource(R.string.guide_capability_register_browser)
    Capability.RAW_CONFIG_TEXT -> stringResource(R.string.guide_capability_raw_config_text)
    Capability.EXPERIMENTAL_READS -> stringResource(R.string.guide_capability_experimental_reads)
    Capability.RSSI -> stringResource(R.string.guide_capability_rssi)
    Capability.DEVICE_POSITION -> stringResource(R.string.guide_capability_device_position)
}

@Composable
private fun diagnosticCapabilitiesLabel(capabilities: Iterable<Capability>?): String {
    if (capabilities == null) return ""
    val labels = mutableListOf<String>()
    for (capability in capabilities) {
        labels += diagnosticCapabilityLabel(capability)
    }
    return labels.joinToString("\n").ifEmpty { stringResource(R.string.guide_no_capabilities) }
}

@Composable
private fun ConnectionPage(state: DetectorGuideUiState, actions: DetectorGuideActions) {
    GuideCard {
        Text(stringResource(R.string.guide_connection_help), style = MaterialTheme.typography.bodyMedium)
        Text(stringResource(R.string.guide_pairing_help), style = MaterialTheme.typography.bodyMedium)
        Text(stringResource(R.string.guide_connection_note), style = MaterialTheme.typography.bodySmall)
        Button(onClick = actions::onOpenConnectionSetup) {
            Text(stringResource(R.string.guide_open_connection_setup))
        }
        if (!state.connected) {
            Button(onClick = actions::onConnectManual) {
                Text(stringResource(R.string.guide_connect_manually))
            }
        } else {
            FilledTonalButton(onClick = actions::onContinueObservations) {
                Text(stringResource(R.string.guide_continue_observations))
            }
        }
    }
    GuideCard {
        Text(stringResource(R.string.guide_connection_status), style = MaterialTheme.typography.titleMedium)
        Text(
            if (state.connected) stringResource(R.string.guide_connected) else stringResource(R.string.guide_disconnected),
            style = MaterialTheme.typography.headlineSmall,
        )
        val targetName = state.target?.let { diagnosticTargetLabel(it) }
            ?: diagnosticTransportLabel(state.manual.transport)
        Text("${diagnosticLinkLabel(state.link)} · $targetName")
        state.identity?.let { identity ->
            Text("${identity.model} · ${identity.serial}\n${identity.driverId}", style = MaterialTheme.typography.bodyMedium)
        }
        if (state.capabilities != null) {
            Text(stringResource(R.string.guide_capabilities), style = MaterialTheme.typography.labelLarge)
            Text(
                diagnosticCapabilitiesLabel(state.capabilities.supported),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun ObservationsPage(state: DetectorGuideUiState, actions: DetectorGuideActions) {
    GuideCard {
        Text(stringResource(R.string.guide_live_observations), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.guide_live_note), style = MaterialTheme.typography.bodySmall)
        val reading = state.latestReading
        if (reading == null) {
            Text(stringResource(R.string.guide_no_readings), style = MaterialTheme.typography.bodyMedium)
        } else {
            Text(stringResource(R.string.guide_latest_reading), style = MaterialTheme.typography.labelLarge)
            Text(
                "${stringResource(R.string.guide_cps)}: ${reading.cps?.let { format(it) } ?: stringResource(R.string.guide_not_available)}\n" +
                    "${stringResource(R.string.guide_dose_rate)}: ${reading.doseRateMicroSvH?.let { format(it) } ?: stringResource(R.string.guide_not_available)}",
                style = MaterialTheme.typography.headlineSmall,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = actions::onShowActions) {
                Text(stringResource(R.string.guide_add_action))
            }
            TextButton(onClick = actions::onShowActions) {
                Text(stringResource(R.string.guide_skip_to_actions))
            }
        }
    }
    GuideCard {
        Text(stringResource(R.string.guide_events), style = MaterialTheme.typography.titleMedium)
        if (state.events.isEmpty()) Text(stringResource(R.string.guide_no_events))
        state.events.takeLast(10).reversed().forEach { event ->
            Text(
                "${event.wallMs} · ${event.kind}\n${event.text}",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.semantics { testTag = "guide_event_${event.wallMs}" },
            )
        }
    }
}

@Composable
private fun ActionsPage(state: DetectorGuideUiState, actions: DetectorGuideActions) {
    var customTitle by rememberSaveable { mutableStateOf("") }
    var customInstruction by rememberSaveable { mutableStateOf("") }
    Text(stringResource(R.string.guide_actions_help), style = MaterialTheme.typography.bodyMedium)
    Text(stringResource(R.string.guide_actions_note), style = MaterialTheme.typography.bodySmall)
    val suggestions = DetectorGuideFlowLogic.suggestedActions(state.capabilities)
    if (suggestions.size == 2) Text(stringResource(R.string.guide_no_optional_actions), style = MaterialTheme.typography.bodySmall)
    suggestions.forEach { kind ->
        if (state.activeActionId == null) {
            val title = if (kind == DetectorGuideActionKind.CUSTOM) {
                customTitle.trim().ifEmpty { actionTitle(kind) }
            } else actionTitle(kind)
            val instruction = if (kind == DetectorGuideActionKind.CUSTOM) {
                customInstruction.trim().ifEmpty { actionInstruction(kind) }
            } else actionInstruction(kind)
            GuideCard {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(instruction, style = MaterialTheme.typography.bodySmall)
                if (kind == DetectorGuideActionKind.CUSTOM) {
                    OutlinedTextField(
                        value = customTitle,
                        onValueChange = { customTitle = it },
                        label = { Text(stringResource(R.string.guide_custom_action_title)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = customInstruction,
                        onValueChange = { customInstruction = it },
                        label = { Text(stringResource(R.string.guide_custom_action_description)) },
                        minLines = 2,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Button(onClick = { actions.onBeginAction(kind, title, instruction) }) {
                    Text(stringResource(R.string.guide_start_action))
                }
            }
        }
    }

    val active = state.activeAction
    if (active != null) {
        var note by rememberSaveable(active.id) { mutableStateOf(active.note) }
        GuideCard {
            Text(active.title, style = MaterialTheme.typography.titleMedium)
            Text(active.instruction, style = MaterialTheme.typography.bodyMedium)
            SnapshotSummary(stringResource(R.string.guide_before), active.before)
            OutlinedTextField(
                value = note,
                onValueChange = {
                    note = it
                    actions.onNoteChange(active.id, it)
                },
                label = { Text(stringResource(R.string.guide_action_note)) },
                minLines = 3,
                modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { actions.onFinishAction(note) }) {
                    Text(stringResource(R.string.guide_record_after))
                }
                TextButton(onClick = actions::onSkipAction) {
                    Text(stringResource(R.string.guide_skip_action))
                }
            }
            SnapshotSummary(stringResource(R.string.guide_after), active.after)
        }
    }

    if (Capability.SETTINGS_BACKUP in state.capabilities?.supported.orEmpty()) {
        FilledTonalButton(onClick = actions::onCaptureSettings) {
            Text(stringResource(R.string.guide_read_settings))
        }
    }
    state.actions.takeLast(5).reversed().forEach { action ->
        if (action.id != state.activeActionId) {
            GuideCard {
                Text(action.title, style = MaterialTheme.typography.titleSmall)
                if (action.skipped) Text(stringResource(R.string.guide_step_skipped))
                if (action.note.isNotBlank()) Text(action.note, style = MaterialTheme.typography.bodySmall)
                SnapshotSummary(stringResource(R.string.guide_before), action.before)
                SnapshotSummary(stringResource(R.string.guide_after), action.after)
            }
        }
    }
    Button(onClick = actions::onCreateReport, enabled = !state.busy) {
        Text(stringResource(R.string.guide_create_report))
    }
}

@Composable
private fun ReportPage(state: DetectorGuideUiState, actions: DetectorGuideActions) {
    GuideCard {
        if (state.busy) {
            LoadingIndicator()
            Text(stringResource(R.string.guide_report_building))
        } else if (state.lastReportName != null) {
            Text(stringResource(R.string.guide_report_ready), style = MaterialTheme.typography.headlineSmall)
            Text(stringResource(R.string.guide_report_contains), style = MaterialTheme.typography.bodyMedium)
            Text("${stringResource(R.string.guide_report_file)}: ${state.lastReportName}")
            state.lastReportSizeBytes?.let {
                Text("${stringResource(R.string.guide_report_size)}: ${String.format(Locale.ROOT, "%.1f KB", it / 1024.0)}")
            }
            Button(onClick = actions::onShareReport) {
                Text(stringResource(R.string.guide_share_report))
            }
            TextButton(onClick = actions::onRestart) {
                Text(stringResource(R.string.guide_start_another))
            }
        } else {
            Text(stringResource(R.string.guide_report_note), style = MaterialTheme.typography.bodyMedium)
            Button(onClick = actions::onCreateReport) {
                Text(stringResource(R.string.guide_create_report))
            }
        }
        Text(stringResource(R.string.guide_privacy), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun SnapshotSummary(label: String, snapshot: DetectorGuideSnapshot?) {
    Text(
        buildString {
            append(label)
            append(": ")
            if (snapshot == null) {
                append(stringResource(R.string.guide_not_available))
            } else {
                append(snapshot.wallMs)
                snapshot.reading?.let { append(" · CPS=").append(format(it.cps)) }
                append(" · events=").append(snapshot.events.size)
                if (snapshot.settingsJson != null) append(" · settings=✓")
            }
        },
        style = MaterialTheme.typography.bodySmall,
    )
}

@Composable
private fun GuideCard(content: @Composable () -> Unit) {
    Card(shape = MaterialTheme.shapes.extraLarge, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) { content() }
    }
}

@Composable
private fun actionTitle(kind: DetectorGuideActionKind): String = when (kind) {
    DetectorGuideActionKind.ROCK -> stringResource(R.string.guide_action_rock)
    DetectorGuideActionKind.CUSTOM -> stringResource(R.string.guide_action_custom)
    DetectorGuideActionKind.SETTINGS -> stringResource(R.string.guide_action_settings)
    DetectorGuideActionKind.ALARMS -> stringResource(R.string.guide_action_alarms)
    DetectorGuideActionKind.SPECTRUM -> stringResource(R.string.guide_action_spectrum)
    DetectorGuideActionKind.LOCATOR -> stringResource(R.string.guide_action_locator)
    DetectorGuideActionKind.DISPLAY -> stringResource(R.string.guide_action_display)
}

@Composable
private fun actionInstruction(kind: DetectorGuideActionKind): String = when (kind) {
    DetectorGuideActionKind.ROCK -> stringResource(R.string.guide_action_rock_instruction)
    DetectorGuideActionKind.CUSTOM -> stringResource(R.string.guide_action_custom_instruction)
    DetectorGuideActionKind.SETTINGS -> stringResource(R.string.guide_action_settings_instruction)
    DetectorGuideActionKind.ALARMS -> stringResource(R.string.guide_action_alarms_instruction)
    DetectorGuideActionKind.SPECTRUM -> stringResource(R.string.guide_action_spectrum_instruction)
    DetectorGuideActionKind.LOCATOR -> stringResource(R.string.guide_action_locator_instruction)
    DetectorGuideActionKind.DISPLAY -> stringResource(R.string.guide_action_display_instruction)
}

private fun format(value: Double?): String = value?.let { String.format(Locale.ROOT, "%.3f", it) }
    ?: "—"

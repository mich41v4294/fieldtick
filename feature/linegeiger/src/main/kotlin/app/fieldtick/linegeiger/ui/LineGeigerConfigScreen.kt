@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.linegeiger.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.FtAlertDialog
import app.fieldtick.designsystem.StaticChip
import app.fieldtick.designsystem.LocalGloveMode
import app.fieldtick.detector.linegeiger.GeigerTube
import app.fieldtick.detector.linegeiger.LineGeigerConfig
import app.fieldtick.detector.linegeiger.LineGeigerConfigIssue
import app.fieldtick.detector.linegeiger.LineGeigerPreset
import app.fieldtick.detector.linegeiger.ParsedLine
import app.fieldtick.settings.components.ContentRow
import app.fieldtick.settings.components.NavRow
import app.fieldtick.settings.components.NoticeCard
import app.fieldtick.settings.components.NoticeKind
import app.fieldtick.settings.components.NumberInputDialog
import app.fieldtick.settings.components.RowIcon
import app.fieldtick.settings.components.SettingsScaffold
import app.fieldtick.settings.components.ValueRow
import app.fieldtick.settings.components.block
import app.fieldtick.settings.components.group
import java.text.NumberFormat
import java.util.Locale
import app.fieldtick.designsystem.FtDialogConfirmButton
import app.fieldtick.designsystem.FtDialogDismissButton
import app.fieldtick.designsystem.FtTonalButton

/**
 * Material 3 Expressive configuration screen for generic text-line Geiger counters over Classic BT
 * SPP, USB serial, BLE Nordic UART, and BLE HM-10 (`FFE0`/`FFE1`). Stateless; respects
 * [LocalGloveMode].
 */
@Composable
fun LineGeigerConfigScreen(
    state: LineGeigerConfigUiState,
    actions: LineGeigerConfigActions,
) {
    val glove = LocalGloveMode.current
    val buttonMinHeight = if (glove) 56.dp else 44.dp
    val positiveNumberError = stringResource(R.string.lg_err_positive_number)
    val pollIntervalError = stringResource(R.string.lg_err_poll_interval)
    var editCustomFactor by rememberSaveable { mutableStateOf(false) }
    var editBaud by rememberSaveable { mutableStateOf(false) }
    var editPollInterval by rememberSaveable { mutableStateOf(false) }
    var pendingDeleteId by rememberSaveable { mutableStateOf<String?>(null) }

    SettingsScaffold(
        title = stringResource(R.string.lg_title),
        subtitle = stringResource(R.string.lg_subtitle),
        onBack = actions::back,
    ) {
        block("manual_notice", topPadding = false) {
            NoticeCard(
                kind = NoticeKind.INFO,
                title = stringResource(R.string.lg_no_autoclaim_title),
                body = stringResource(R.string.lg_no_autoclaim_body),
                icon = Icons.Rounded.Info,
            )
        }

        // ---- profile name
        group("profile", header = { stringResource(R.string.lg_profile_header) }) {
            row { s ->
                ContentRow(s) {
                    OutlinedTextField(
                        value = state.displayName,
                        onValueChange = actions::setDisplayName,
                        label = { Text(stringResource(R.string.lg_name_label)) },
                        isError = state.displayName.isBlank(),
                        supportingText = if (state.displayName.isBlank()) {
                            { Text(stringResource(R.string.lg_name_required)) }
                        } else {
                            null
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        // ---- preset selection
        group(
            "preset",
            header = { stringResource(R.string.lg_preset_header) },
            footer = { stringResource(R.string.lg_preset_footer) },
        ) {
            row { s ->
                ContentRow(s) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        for (preset in LineGeigerPreset.entries) {
                            FilterChip(
                                selected = state.config.preset == preset,
                                onClick = { actions.selectPreset(preset) },
                                label = { Text(stringResource(presetLabelRes(preset))) },
                                modifier = Modifier.heightIn(min = if (glove) 52.dp else 40.dp),
                            )
                        }
                    }
                }
            }
            if (state.config.preset == LineGeigerPreset.CUSTOM) {
                row { s ->
                    ContentRow(s) {
                        Column(Modifier.fillMaxWidth()) {
                            OutlinedTextField(
                                value = state.config.customRegex,
                                onValueChange = actions::setCustomRegex,
                                label = { Text(stringResource(R.string.lg_regex_label)) },
                                supportingText = {
                                    val regexDetail = state.regexError
                                    if (regexDetail != null) {
                                        Column {
                                            Text(stringResource(R.string.lg_regex_invalid), color = MaterialTheme.colorScheme.error)
                                            Text(
                                                stringResource(R.string.lg_regex_detail, regexDetail),
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                style = MaterialTheme.typography.labelSmall,
                                            )
                                        }
                                    } else {
                                        Text(stringResource(R.string.lg_regex_hint), color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                },
                                isError = state.regexError != null,
                                minLines = 2,
                                maxLines = 4,
                                textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
        }

        // ---- live sample-line tester
        block("tester") {
            LiveTesterCard(state, actions, glove)
        }

        // ---- tube conversion table
        group(
            "tube",
            header = { stringResource(R.string.lg_tube_header) },
            footer = { stringResource(R.string.lg_tube_footer) },
        ) {
            row { s ->
                ContentRow(s) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        for (tube in GeigerTube.entries) {
                            FilterChip(
                                selected = state.config.tube == tube,
                                onClick = { actions.selectTube(tube) },
                                label = { Text(if (tube == GeigerTube.CUSTOM) stringResource(R.string.lg_tube_custom) else tube.label) },
                                modifier = Modifier.heightIn(min = if (glove) 52.dp else 40.dp),
                            )
                        }
                    }
                }
            }
            if (state.config.tube == GeigerTube.CUSTOM) {
                row { s ->
                    ValueRow(
                        s,
                        title = stringResource(R.string.lg_tube_factor_title),
                        value = stringResource(R.string.lg_tube_factor_value, formatNumber(state.config.customCpmPerMicroSvH, 2)),
                        summary = stringResource(R.string.lg_tube_factor_summary),
                        onClick = { editCustomFactor = true },
                    )
                }
            } else {
                row { s ->
                    ContentRow(s) {
                        Column(Modifier.fillMaxWidth()) {
                            Text(
                                text = stringResource(R.string.lg_tube_selected_factor, formatNumber(state.config.tube.cpmPerMicroSvH, 2)),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = state.config.tube.source,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

        // ---- serial & init/poll commands
        group(
            "link_options",
            header = { stringResource(R.string.lg_link_header) },
            footer = { stringResource(R.string.lg_link_footer) },
        ) {
            row { s ->
                ValueRow(
                    s,
                    title = stringResource(R.string.lg_baud_title),
                    value = stringResource(R.string.lg_baud_value, state.config.baudRate),
                    onClick = { editBaud = true },
                )
            }
            row { s ->
                ContentRow(s) {
                    OutlinedTextField(
                        value = state.config.initCommand.orEmpty(),
                        onValueChange = actions::setInitCommand,
                        label = { Text(stringResource(R.string.lg_init_cmd_label)) },
                        placeholder = { Text(stringResource(R.string.lg_cmd_placeholder)) },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            row { s ->
                ContentRow(s) {
                    OutlinedTextField(
                        value = state.config.pollCommand.orEmpty(),
                        onValueChange = actions::setPollCommand,
                        label = { Text(stringResource(R.string.lg_poll_cmd_label)) },
                        placeholder = { Text(stringResource(R.string.lg_poll_cmd_placeholder)) },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            row { s ->
                ValueRow(
                    s,
                    title = stringResource(R.string.lg_poll_interval_title),
                    value = stringResource(R.string.lg_poll_interval_value, state.config.pollIntervalMs),
                    onClick = { editPollInterval = true },
                    enabled = !state.config.pollCommand.isNullOrBlank(),
                )
            }
        }

        // ---- supported transports summary
        group("transports", header = { stringResource(R.string.lg_transports_header) }) {
            row { s ->
                ContentRow(s, leading = { RowIcon(Icons.Rounded.Bluetooth) }) {
                    Text(stringResource(R.string.lg_transport_spp))
                }
            }
            row { s ->
                ContentRow(s, leading = { RowIcon(Icons.Rounded.Usb) }) {
                    Text(stringResource(R.string.lg_transport_usb))
                }
            }
            row { s ->
                ContentRow(s, leading = { RowIcon(Icons.Rounded.Bluetooth) }) {
                    Text(stringResource(R.string.lg_transport_ble))
                }
            }
        }

        // ---- save / share actions
        block("actions") {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // Explain why Save / Export are disabled instead of leaving them silently dead.
                state.config.issues().forEach { issue ->
                    Text(
                        text = issueMessage(issue),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Button(
                    onClick = actions::save,
                    enabled = state.canSave,
                    modifier = Modifier.fillMaxWidth().heightIn(min = buttonMinHeight),
                ) {
                    Icon(Icons.Rounded.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.lg_save))
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilledTonalButton(
                        onClick = actions::exportJson,
                        enabled = state.canSave,
                        modifier = Modifier.weight(1f).heightIn(min = buttonMinHeight),
                    ) {
                        Icon(Icons.Rounded.FileUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.lg_export_json))
                    }
                    OutlinedButton(
                        onClick = actions::importJson,
                        modifier = Modifier.weight(1f).heightIn(min = buttonMinHeight),
                    ) {
                        Icon(Icons.Rounded.FileDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.lg_import_json))
                    }
                }
            }
        }

        // ---- saved configs
        if (state.savedConfigs.isNotEmpty()) {
            group("saved", header = { stringResource(R.string.lg_saved_header) }) {
                for (entry in state.savedConfigs) {
                    row { s ->
                        val selected = entry.id == state.editingId
                        val deleteDesc = stringResource(R.string.lg_delete_cd, entry.displayName)
                        NavRow(
                            shapes = s,
                            title = entry.displayName,
                            summary = stringResource(
                                R.string.lg_saved_summary,
                                stringResource(presetLabelRes(entry.config.preset)),
                                if (entry.config.tube == GeigerTube.CUSTOM) stringResource(R.string.lg_tube_custom) else entry.config.tube.label,
                            ),
                            onClick = { actions.loadSaved(entry) },
                            leading = {
                                Icon(
                                    if (selected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                                    contentDescription = null,
                                    tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            },
                            trailing = {
                                IconButton(
                                    onClick = { pendingDeleteId = entry.id },
                                    modifier = Modifier.semantics { contentDescription = deleteDesc },
                                ) {
                                    Icon(Icons.Rounded.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                                }
                            },
                            showChevron = false,
                        )
                    }
                }
            }
        }
    }

    if (editCustomFactor) {
        NumberInputDialog(
            title = stringResource(R.string.lg_tube_factor_title),
            initial = state.config.customCpmPerMicroSvH.toString(),
            unit = "cpm/μSv/h",
            parse = { it.replace(',', '.').toDoubleOrNull() },
            validate = { value ->
                if (!value.isFinite() || value <= 0.0) positiveNumberError else null
            },
            onConfirm = { value ->
                actions.setCustomCpmPerMicroSvH(value)
                editCustomFactor = false
            },
            onDismiss = { editCustomFactor = false },
            decimal = true,
        )
    }

    if (editBaud) {
        NumberInputDialog(
            title = stringResource(R.string.lg_baud_title),
            initial = state.config.baudRate.toString(),
            unit = "baud",
            parse = { it.replace(',', '.').toDoubleOrNull() },
            validate = { value ->
                if (!value.isFinite() || value <= 0.0 || value > Int.MAX_VALUE || value % 1.0 != 0.0) {
                    positiveNumberError
                } else {
                    null
                }
            },
            onConfirm = { value ->
                actions.setBaudRate(value.toInt())
                editBaud = false
            },
            onDismiss = { editBaud = false },
            decimal = false,
        )
    }

    if (editPollInterval) {
        NumberInputDialog(
            title = stringResource(R.string.lg_poll_interval_title),
            initial = state.config.pollIntervalMs.toString(),
            unit = "ms",
            parse = { it.replace(',', '.').toDoubleOrNull() },
            validate = { value ->
                if (!value.isFinite() || value < LineGeigerConfig.MIN_POLL_INTERVAL_MS || value > Long.MAX_VALUE || value % 1.0 != 0.0) {
                    pollIntervalError
                } else {
                    null
                }
            },
            onConfirm = { value ->
                actions.setPollIntervalMs(value.toLong())
                editPollInterval = false
            },
            onDismiss = { editPollInterval = false },
            decimal = false,
        )
    }

    pendingDeleteId?.let { id ->
        val name = state.savedConfigs.firstOrNull { it.id == id }?.displayName
        if (name == null) {
            pendingDeleteId = null
        } else {
            FtAlertDialog(
                onDismissRequest = { pendingDeleteId = null },
                title = { Text(stringResource(R.string.lg_delete_title)) },
                text = { Text(stringResource(R.string.lg_delete_body, name)) },
                confirmButton = {
                    FtDialogConfirmButton(onClick = { pendingDeleteId = null; actions.deleteSaved(id) }, destructive = true) {
                        Text(stringResource(R.string.lg_delete_confirm))
                    }
                },
                dismissButton = {
                    FtDialogDismissButton(onClick = { pendingDeleteId = null }) { Text(stringResource(R.string.lg_delete_cancel)) }
                },
            )
        }
    }
}

@Composable
private fun LiveTesterCard(
    state: LineGeigerConfigUiState,
    actions: LineGeigerConfigActions,
    glove: Boolean,
) {
    val result = state.testResult
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text(
                    stringResource(R.string.lg_tester_title),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                FtTonalButton(
                    onClick = actions::usePresetSample,
                    modifier = Modifier.heightIn(min = if (glove) 48.dp else 36.dp),
                ) {
                    Text(stringResource(R.string.lg_tester_reset_sample))
                }
            }
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = state.sampleLine,
                onValueChange = actions::setSampleLine,
                label = { Text(stringResource(R.string.lg_tester_input_label)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))
            when (result) {
                is ParsedLine.Reading -> {
                    val r = result.value
                    Text(
                        stringResource(R.string.lg_tester_ok),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.height(8.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        r.effectiveCps?.let {
                            StaticChip(stringResource(R.string.lg_chip_cps, formatNumber(it, 2)))
                        }
                        r.cpm?.let {
                            StaticChip(stringResource(R.string.lg_chip_cpm, formatNumber(it, 1)))
                        }
                        r.effectiveDoseRate(state.config.effectiveCpmPerMicroSvH)?.let { (rate, derived) ->
                            val res = if (derived) R.string.lg_chip_usvh_est else R.string.lg_chip_usvh
                            StaticChip(stringResource(res, formatNumber(rate, 3)))
                        }
                        r.batteryVolts?.let {
                            StaticChip(stringResource(R.string.lg_chip_vbat, formatNumber(it, 2)))
                        }
                        r.deviceLabel?.let {
                            StaticChip(it)
                        }
                    }
                }
                is ParsedLine.Ignored -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Info, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            stringResource(R.string.lg_tester_ignored, result.reason),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                is ParsedLine.Invalid -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.WarningAmber, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            stringResource(R.string.lg_tester_error, result.reason),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        }
    }
}

private fun presetLabelRes(preset: LineGeigerPreset): Int = when (preset) {
    LineGeigerPreset.MIGHTY_OHM -> R.string.lg_preset_mightyohm
    LineGeigerPreset.CURIE_BT -> R.string.lg_preset_curiebt
    LineGeigerPreset.BARE_CPM -> R.string.lg_preset_bare_cpm
    LineGeigerPreset.BGEIGIE -> R.string.lg_preset_bgeigie
    LineGeigerPreset.POCKET_GEIGER -> R.string.lg_preset_pocket
    LineGeigerPreset.CUSTOM -> R.string.lg_preset_custom
}

private fun formatNumber(value: Double, fractionDigits: Int): String =
    NumberFormat.getNumberInstance(Locale.getDefault()).apply {
        minimumFractionDigits = 0
        maximumFractionDigits = fractionDigits
    }.format(value)

@Composable
private fun issueMessage(issue: LineGeigerConfigIssue): String {
    val limit = issue.limit ?: 0L
    return when (issue.code) {
        LineGeigerConfigIssue.Code.TUBE_FACTOR_INVALID -> stringResource(R.string.lg_issue_tube_factor)
        LineGeigerConfigIssue.Code.BAUD_TOO_LOW -> stringResource(R.string.lg_issue_baud_low)
        LineGeigerConfigIssue.Code.BAUD_TOO_HIGH -> stringResource(R.string.lg_issue_baud_high, limit)
        LineGeigerConfigIssue.Code.INTERVAL_TOO_SHORT -> stringResource(R.string.lg_issue_interval_short, limit)
        LineGeigerConfigIssue.Code.INTERVAL_TOO_LONG -> stringResource(R.string.lg_issue_interval_long, limit)
        LineGeigerConfigIssue.Code.INIT_COMMAND_TOO_LONG -> stringResource(R.string.lg_issue_init_long, limit)
        LineGeigerConfigIssue.Code.POLL_COMMAND_TOO_LONG -> stringResource(R.string.lg_issue_poll_long, limit)
        LineGeigerConfigIssue.Code.INIT_COMMAND_CHARSET -> stringResource(R.string.lg_issue_init_charset)
        LineGeigerConfigIssue.Code.POLL_COMMAND_CHARSET -> stringResource(R.string.lg_issue_poll_charset)
        LineGeigerConfigIssue.Code.POLL_INTERVAL_TOO_SHORT -> stringResource(R.string.lg_issue_poll_interval, limit)
        LineGeigerConfigIssue.Code.REGEX_INVALID -> stringResource(R.string.lg_regex_invalid)
    }
}

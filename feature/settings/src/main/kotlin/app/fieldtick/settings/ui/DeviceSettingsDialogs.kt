package app.fieldtick.settings.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.SettingsBackupRestore
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.fieldtick.settings.DeviceActions
import app.fieldtick.settings.DeviceRestorePreviewUi
import app.fieldtick.settings.DeviceUiState
import app.fieldtick.settings.R
import app.fieldtick.settings.RestoreRowAction
import app.fieldtick.settings.RestoreRowUi
import app.fieldtick.settings.components.ChoiceDialog
import app.fieldtick.settings.components.ConfirmDialog
import app.fieldtick.settings.components.LocalGloveMode
import app.fieldtick.settings.components.NumberInputDialog
import app.fieldtick.settings.logic.DeviceAlarmLevels
import app.fieldtick.settings.logic.Fmt
import app.fieldtick.designsystem.FtDialogConfirmButton
import app.fieldtick.designsystem.FtDialogDismissButton

/** Shows the dialog [dialog] of the detector settings, if any. */
@Composable
internal fun DeviceSettingsDialog(dialog: DeviceDialog?, state: DeviceUiState, actions: DeviceActions, dismiss: () -> Unit) {
    val c = state.controls
    when (dialog) {
        null -> Unit
        DeviceDialog.AutoOff -> ChoiceDialog(
            title = stringResource(R.string.device_display_off),
            options = state.features.displayOffChoices,
            selected = c.displayOffSeconds,
            label = { durationLabel(it) },
            onSelect = actions::onDisplayOffChange,
            onDismiss = dismiss,
        )
        is DeviceDialog.AlarmLevel -> {
            val q = dialog.quantity
            val locale = currentLocale()
            val range = state.features.alarmLevels[q]
            val unit = DeviceAlarmLevels.unit(q, c.doseUnit, c.countUnit)
            val current = c.alarm(q, dialog.level) ?: 0.0
            val outOfRange = range?.let {
                stringResource(
                    R.string.device_alarm_range,
                    Fmt.significant(DeviceAlarmLevels.toShown(q, it.min, c.doseUnit, c.countUnit), locale, 4),
                    Fmt.significant(DeviceAlarmLevels.toShown(q, it.max, c.doseUnit, c.countUnit), locale, 4),
                    unit,
                )
            } ?: stringResource(R.string.device_alarm_positive)
            val above = stringResource(R.string.device_alarm_above_l2)
            val below = stringResource(R.string.device_alarm_below_l1)
            NumberInputDialog(
                title = stringResource(R.string.device_alarm_level, quantityLabel(q), dialog.level),
                initial = Fmt.editable(DeviceAlarmLevels.toShown(q, current, c.doseUnit, c.countUnit), locale, 6),
                unit = unit,
                parse = { Fmt.parseDecimal(it, locale) },
                validate = { shown ->
                    when (DeviceAlarmLevels.validate(q, dialog.level, DeviceAlarmLevels.fromShown(q, shown, c.doseUnit, c.countUnit), c, range)) {
                        DeviceAlarmLevels.Issue.OUT_OF_RANGE -> outOfRange
                        DeviceAlarmLevels.Issue.ABOVE_LEVEL_2 -> above
                        DeviceAlarmLevels.Issue.BELOW_LEVEL_1 -> below
                        null -> null
                    }
                },
                onConfirm = { shown -> actions.onDeviceAlarmLevelChange(q, dialog.level, DeviceAlarmLevels.fromShown(q, shown, c.doseUnit, c.countUnit)) },
                onDismiss = dismiss,
                supporting = stringResource(R.string.device_alarm_dialog_text),
            )
        }
        DeviceDialog.PowerOff -> ConfirmDialog(
            title = stringResource(R.string.device_power_off_q),
            text = stringResource(R.string.device_power_off_text),
            confirmLabel = stringResource(R.string.device_power_off_confirm),
            onConfirm = actions::onPowerOff,
            onDismiss = dismiss,
            icon = Icons.Rounded.PowerSettingsNew,
        )
        DeviceDialog.RegisterWrite -> RegisterWriteDialog(onWrite = actions::onWriteRegister, onDismiss = dismiss)
    }
}

/** Parses "0x0521", "521h" or decimal. */
internal fun parseRegisterNumber(text: String): Long? {
    val t = text.trim().replace("_", "")
    return when {
        t.startsWith("0x", ignoreCase = true) -> t.substring(2).toLongOrNull(16)
        t.endsWith("h", ignoreCase = true) -> t.dropLast(1).toLongOrNull(16)
        else -> t.toLongOrNull()
    }?.takeIf { it in Int.MIN_VALUE.toLong()..0xFFFF_FFFFL }
}

@Composable
private fun RegisterWriteDialog(onWrite: (Long, Long) -> Unit, onDismiss: () -> Unit) {
    var address by rememberSaveable { mutableStateOf("0x") }
    var value by rememberSaveable { mutableStateOf("") }
    var understood by rememberSaveable { mutableStateOf(false) }
    val a = parseRegisterNumber(address)
    val v = parseRegisterNumber(value)
    val invalid = stringResource(R.string.error_not_a_number)
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.WarningAmber, null) },
        title = { Text(stringResource(R.string.device_register_write)) },
        text = {
            Column {
                Text(stringResource(R.string.device_register_dialog_text), style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.size(12.dp))
                OutlinedTextField(
                    address, { address = it }, singleLine = true, label = { Text(stringResource(R.string.device_register_address)) },
                    isError = address.length > 2 && a == null, supportingText = if (address.length > 2 && a == null) { { Text(invalid) } } else null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii), modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value, { value = it }, singleLine = true, label = { Text(stringResource(R.string.device_register_value)) },
                    isError = value.isNotBlank() && v == null, supportingText = if (value.isNotBlank() && v == null) { { Text(invalid) } } else null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii), modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.size(8.dp))
                CheckRow(understood, { understood = it }, stringResource(R.string.device_register_understand))
            }
        },
        confirmButton = {
            FtDialogConfirmButton(
                onClick = { if (a != null && v != null) { onWrite(a, v); onDismiss() } },
                enabled = understood && a != null && v != null,
                destructive = true,
            ) { Text(stringResource(R.string.device_register_write_action)) }
        },
        dismissButton = { FtDialogDismissButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
private fun CheckRow(checked: Boolean, onChange: (Boolean) -> Unit, text: String) {
    val glove = LocalGloveMode.current
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = if (glove) 56.dp else 48.dp)
            .toggleable(checked, role = Role.Checkbox, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = null)
        Spacer(Modifier.size(12.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

/**
 * Per-field preview of a settings file before anything is written: what changes, what stays,
 * what can't be restored and why. The energy calibration is a separate, explicit opt-in.
 */
@Composable
internal fun RestorePreviewDialog(preview: DeviceRestorePreviewUi, onRestore: (includeCalibration: Boolean) -> Unit, onDismiss: () -> Unit) {
    var calibration by rememberSaveable { mutableStateOf(false) }
    val changes = preview.changes + if (calibration) preview.calibrationRows.count { it.action == RestoreRowAction.WRITE } else 0
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.SettingsBackupRestore, null) },
        title = { Text(stringResource(R.string.device_restore_q)) },
        text = {
            Column {
                Text(
                    stringResource(R.string.device_restore_source, preview.source, dateTime(preview.takenAtWallMs)),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.size(8.dp))
                val rows = (preview.rows + if (calibration) preview.calibrationRows else emptyList()).sortedBy { it.action.ordinal }
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(rows, key = { it.key }) { r ->
                        RestoreRow(r)
                        HorizontalDivider()
                    }
                }
                if (preview.calibrationOffered) {
                    Spacer(Modifier.size(8.dp))
                    CheckRow(calibration, { calibration = it }, stringResource(R.string.device_restore_calibration))
                    if (calibration) {
                        Text(
                            stringResource(R.string.device_restore_calibration_warning),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        },
        confirmButton = {
            FtDialogConfirmButton(onClick = { onRestore(calibration); onDismiss() }, enabled = changes > 0) {
                Text(if (changes > 0) stringResource(R.string.device_restore_action, changes) else stringResource(R.string.device_restore_nothing))
            }
        },
        dismissButton = { FtDialogDismissButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
private fun RestoreRow(r: RestoreRowUi) {
    val cs = MaterialTheme.colorScheme
    val glove = LocalGloveMode.current
    Column(Modifier.fillMaxWidth().heightIn(min = if (glove) 56.dp else 44.dp).padding(vertical = 6.dp), verticalArrangement = Arrangement.Center) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                settingLabel(r.key), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f),
                maxLines = 2, overflow = TextOverflow.Ellipsis,
                color = if (r.action == RestoreRowAction.UNCHANGED) cs.onSurfaceVariant else cs.onSurface,
            )
            Spacer(Modifier.size(8.dp))
            when (r.action) {
                RestoreRowAction.WRITE -> Text(
                    "${settingValue(r.key, r.current)} → ${settingValue(r.key, r.target)}",
                    style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = cs.primary,
                )
                RestoreRowAction.UNCHANGED -> Text(settingValue(r.key, r.target), style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
                RestoreRowAction.SKIP -> Text(stringResource(R.string.device_restore_skip), style = MaterialTheme.typography.labelLarge, color = cs.error)
            }
        }
        if (r.action == RestoreRowAction.SKIP && r.note != null) {
            Text(r.note, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
        }
    }
}

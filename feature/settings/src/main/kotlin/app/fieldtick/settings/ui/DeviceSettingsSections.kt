@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.settings.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.BrightnessMedium
import androidx.compose.material.icons.rounded.Campaign
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Contrast
import androidx.compose.material.icons.rounded.DeveloperMode
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.FilterAlt
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.SettingsBackupRestore
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Straighten
import androidx.compose.material.icons.rounded.TimerOff
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Vibration
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.lazy.LazyListScope
import app.fieldtick.designsystem.FtTonalButton
import app.fieldtick.model.UnitFormat
import app.fieldtick.model.ValueDisplay
import app.fieldtick.settings.DeviceActions
import app.fieldtick.settings.DeviceAlarmQuantity
import app.fieldtick.settings.DeviceCommand
import app.fieldtick.settings.DeviceCountUnitUi
import app.fieldtick.settings.DeviceDoseUnitUi
import app.fieldtick.settings.DeviceOrientationUi
import app.fieldtick.settings.DeviceUiState
import app.fieldtick.settings.R
import app.fieldtick.settings.RestoreRowStatus
import app.fieldtick.settings.components.ChoiceRow
import app.fieldtick.settings.components.ContentRow
import app.fieldtick.settings.components.NavRow
import app.fieldtick.settings.components.NoticeButton
import app.fieldtick.settings.components.NoticeCard
import app.fieldtick.settings.components.NoticeKind
import app.fieldtick.designsystem.FtRowIcon
import app.fieldtick.settings.components.SliderRow
import app.fieldtick.settings.components.SwitchRow
import app.fieldtick.settings.components.ValueRow
import app.fieldtick.settings.components.block
import app.fieldtick.settings.components.group
import app.fieldtick.settings.logic.DeviceAlarmLevels
import app.fieldtick.settings.logic.DeviceSignal
import kotlin.math.roundToInt

/** Dialogs the detector-settings sections can open. */
internal sealed interface DeviceDialog {
    data object AutoOff : DeviceDialog
    data class AlarmLevel(val quantity: DeviceAlarmQuantity, val level: Int) : DeviceDialog
    data object PowerOff : DeviceDialog
    data object RegisterWrite : DeviceDialog
}

private val ALARM_BITS = DeviceSignal.ALARMS_ONLY

/** The detector's own screen: brightness, auto-off, orientation, screen/backlight now. */
internal fun LazyListScope.deviceDisplaySection(state: DeviceUiState, actions: DeviceActions, idle: Boolean, open: (DeviceDialog) -> Unit) {
    val f = state.features
    val c = state.controls
    if (!f.display) return
    group("display", header = { stringResource(R.string.device_display_header) }, footer = { stringResource(R.string.device_readback_footer) }) {
        f.brightnessLevels?.let { range ->
            row {
                val unknown = stringResource(R.string.value_unknown)
                SliderRow(
                    it, stringResource(R.string.device_brightness),
                    value = (c.brightness ?: ((range.first + range.last) / 2)).toFloat(),
                    valueRange = range.first.toFloat()..range.last.toFloat(), steps = (range.last - range.first - 1).coerceAtLeast(0),
                    onValueChangeFinished = { v -> actions.onBrightnessChange(v.roundToInt()) },
                    valueLabel = { v -> if (c.brightness == null) unknown else "${v.roundToInt()} / ${range.last}" },
                    enabled = idle && c.brightness != null,
                    leading = { FtRowIcon(Icons.Rounded.BrightnessMedium) },
                )
            }
        }
        if (f.displayOffChoices.isNotEmpty()) row {
            if (f.displayOffChoices.size <= 4) {
                ChoiceRow(
                    it, stringResource(R.string.device_display_off),
                    options = f.displayOffChoices,
                    selected = c.displayOffSeconds ?: -1,
                    onSelect = actions::onDisplayOffChange,
                    label = { s -> durationLabel(s) },
                    enabled = idle && c.displayOffSeconds != null,
                    leading = { FtRowIcon(Icons.Rounded.TimerOff) },
                )
            } else {
                ValueRow(
                    it, stringResource(R.string.device_display_off),
                    value = c.displayOffSeconds?.let { s -> durationLabel(s) } ?: stringResource(R.string.value_unknown),
                    onClick = { open(DeviceDialog.AutoOff) },
                    enabled = idle && c.displayOffSeconds != null,
                    leading = { FtRowIcon(Icons.Rounded.TimerOff) },
                )
            }
        }
        if (f.orientation) row {
            ChoiceRow(
                it, stringResource(R.string.device_orientation),
                options = DeviceOrientationUi.entries,
                selected = c.orientation ?: DeviceOrientationUi.AUTO,
                onSelect = actions::onOrientationChange,
                label = { o -> orientationLabel(o) },
                enabled = idle && c.orientation != null,
                leading = { FtRowIcon(Icons.Rounded.ScreenRotation) },
            )
        }
        if (f.screenSwitch) row {
            SwitchRow(
                it, stringResource(R.string.device_screen_on), c.displayOn == true, actions::onDisplayPowerChange,
                summary = if (c.displayOn == null) stringResource(R.string.device_not_read) else stringResource(R.string.device_screen_on_summary),
                enabled = idle && c.displayOn != null, leading = { FtRowIcon(Icons.Rounded.Smartphone) },
            )
        }
        if (f.backlightSwitch) row {
            SwitchRow(
                it, stringResource(R.string.device_backlight), c.backlightOn == true, actions::onBacklightChange,
                summary = if (c.backlightOn == null) stringResource(R.string.device_not_read) else stringResource(R.string.device_screen_on_summary),
                enabled = idle && c.backlightOn != null, leading = { FtRowIcon(Icons.Rounded.LightMode) },
            )
        }
        vendorRow(c.vendorValues, "DISP_CONTR", Icons.Rounded.Contrast)
    }
}

/** Master switches, what beeps/vibrates, read-only volume and LEDs. */
internal fun LazyListScope.deviceSoundSection(state: DeviceUiState, actions: DeviceActions, idle: Boolean) {
    val f = state.features
    val c = state.controls
    val connected = state.link == app.fieldtick.model.LinkState.CONNECTED
    if (!f.sound && !f.vibration && !f.alertSources && !f.deviceAlarms && !f.backup) return
    group("sound", header = { stringResource(R.string.device_sound_header) }) {
        if (f.sound) row {
            SwitchRow(
                it, stringResource(R.string.device_sound), c.soundOn == true, actions::onDeviceSoundChange,
                summary = if (c.soundOn == null) stringResource(R.string.device_not_read) else null,
                enabled = idle && c.soundOn != null, leading = { FtRowIcon(Icons.Rounded.MusicNote) },
            )
        }
        if (f.vibration) row {
            SwitchRow(
                it, stringResource(R.string.device_vibration), c.vibrationOn == true, actions::onDeviceVibrationChange,
                summary = if (c.vibrationOn == null) stringResource(R.string.device_not_read) else null,
                enabled = idle && c.vibrationOn != null, leading = { FtRowIcon(Icons.Rounded.Vibration) },
            )
        }
        if (f.alertSources) {
            val sound = c.soundSignals
            val vib = c.vibrationSignals
            fun toggle(set: Set<DeviceSignal>, bits: Set<DeviceSignal>, on: Boolean) = if (on) set + bits else set - bits
            if (f.alertSourceToggles) {
                row {
                    SwitchRow(
                        it, stringResource(R.string.device_clicks), sound?.contains(DeviceSignal.CLICKS) == true,
                        { on -> actions.onDeviceSignalsChange(toggle(sound.orEmpty(), setOf(DeviceSignal.CLICKS), on), null) },
                        summary = stringResource(R.string.device_clicks_summary),
                        enabled = idle && sound != null, leading = { FtRowIcon(Icons.Rounded.GraphicEq) },
                    )
                }
                row {
                    SwitchRow(
                        it, stringResource(R.string.device_button_sounds), sound?.contains(DeviceSignal.BUTTONS) == true,
                        { on -> actions.onDeviceSignalsChange(toggle(sound.orEmpty(), setOf(DeviceSignal.BUTTONS), on), null) },
                        enabled = idle && sound != null, leading = { FtRowIcon(Icons.Rounded.TouchApp) },
                    )
                }
                row {
                    val all = sound != null && sound.containsAll(ALARM_BITS)
                    SwitchRow(
                        it, stringResource(R.string.device_alarm_beeps), all,
                        { on -> actions.onDeviceSignalsChange(toggle(sound.orEmpty(), ALARM_BITS, on), null) },
                        summary = alarmBitsSummary(sound),
                        enabled = idle && sound != null, leading = { FtRowIcon(Icons.Rounded.NotificationsActive) },
                    )
                }
                row {
                    val all = vib != null && vib.containsAll(ALARM_BITS)
                    SwitchRow(
                        it, stringResource(R.string.device_alarm_vibration), all,
                        { on -> actions.onDeviceSignalsChange(null, toggle(vib.orEmpty(), ALARM_BITS, on)) },
                        summary = alarmBitsSummary(vib),
                        enabled = idle && vib != null, leading = { FtRowIcon(Icons.Rounded.Vibration) },
                    )
                }
            }
            val recommended = c.soundSignals == DeviceSignal.ALARMS_ONLY && (c.vibrationSignals == null || c.vibrationSignals == DeviceSignal.ALARMS_ONLY)
            // "Clicks off, alarms on" goes through the backup-alarm write, which needs the device alarm levels.
            if (f.deviceAlarms && (!f.alertSourceToggles || (!recommended && sound != null))) row {
                ContentRow(
                    it,
                    leading = { FtRowIcon(Icons.Rounded.Campaign) },
                    supporting = {
                        Column {
                            if (f.alertSourceToggles) {
                                Text(stringResource(R.string.device_masks_recommend))
                            } else {
                                Text(stringResource(R.string.device_masks_sound, signalsSummary(c.soundSignals)))
                                Text(stringResource(R.string.device_masks_vibration, signalsSummary(c.vibrationSignals)))
                            }
                            Spacer(Modifier.size(8.dp))
                            if (recommended) {
                                Text(stringResource(R.string.device_masks_ok), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                            } else {
                                FtTonalButton(onClick = actions::onApplyAlarmsOnlyMasks, enabled = connected && state.busy == null) {
                                    Text(stringResource(R.string.device_masks_apply))
                                }
                            }
                        }
                    },
                    trailing = if (state.busy == DeviceCommand.WRITE_SETTINGS) { { LoadingIndicator(Modifier.size(32.dp)) } } else null,
                ) { Text(stringResource(R.string.device_masks)) }
            }
        }
        vendorRow(c.vendorValues, "SOUND_VOL", Icons.AutoMirrored.Rounded.VolumeUp)
        vendorRow(c.vendorValues, "LEDS_ON", Icons.Rounded.Lightbulb)
        if (f.deviceAlarms || f.backup) row {
            NavRow(
                it, stringResource(R.string.device_read_settings), onClick = actions::onReadDeviceSettings,
                summary = stringResource(R.string.device_read_settings_summary),
                leading = { FtRowIcon(Icons.Rounded.SettingsBackupRestore) }, enabled = connected && state.busy == null, showChevron = false,
                trailing = if (state.busy == DeviceCommand.READ_SETTINGS) { { LoadingIndicator(Modifier.size(32.dp)) } } else null,
            )
        }
    }
}

/** Alarm levels stored on the detector itself (it beeps at them even without the phone). */
internal fun LazyListScope.deviceAlarmsSection(state: DeviceUiState, idle: Boolean, open: (DeviceDialog) -> Unit) {
    val f = state.features
    if (f.alarmLevels.isEmpty()) return
    val c = state.controls
    group("device_alarms", header = { stringResource(R.string.device_alarms_header) }, footer = { stringResource(R.string.device_alarms_footer) }) {
        for (q in DeviceAlarmQuantity.entries) {
            if (q !in f.alarmLevels) continue
            for (level in 1..2) row {
                val locale = currentLocale()
                val v = c.alarm(q, level)
                val managed = q == DeviceAlarmQuantity.DOSE_RATE && f.doseRateManagedByApp
                ValueRow(
                    it, stringResource(R.string.device_alarm_level, quantityLabel(q), level),
                    value = v?.let { x -> DeviceAlarmLevels.label(q, x, c.doseUnit, c.countUnit, locale) } ?: stringResource(R.string.value_unknown),
                    onClick = { open(DeviceDialog.AlarmLevel(q, level)) },
                    summary = if (managed) stringResource(R.string.device_alarms_managed) else null,
                    enabled = idle && v != null && !managed,
                    leading = { FtRowIcon(quantityIcon(q)) },
                )
            }
        }
    }
}

/** Units and language on the detector's own screen. */
internal fun LazyListScope.deviceUnitsSection(state: DeviceUiState, actions: DeviceActions, idle: Boolean) {
    val f = state.features
    if (!f.units && f.languages.isEmpty()) return
    val c = state.controls
    group("device_units", header = { stringResource(R.string.device_units_header) }, footer = { stringResource(R.string.device_units_footer) }) {
        if (f.units) {
            row {
                ChoiceRow(
                    it, stringResource(R.string.device_dose_unit), DeviceDoseUnitUi.entries, c.doseUnit ?: DeviceDoseUnitUi.SIEVERT,
                    actions::onDeviceDoseUnitChange, label = { u -> if (u == DeviceDoseUnitUi.SIEVERT) "μSv/h" else "μR/h" },
                    enabled = idle && c.doseUnit != null, leading = { FtRowIcon(Icons.Rounded.Straighten) },
                )
            }
            row {
                ChoiceRow(
                    it, stringResource(R.string.device_count_unit), DeviceCountUnitUi.entries, c.countUnit ?: DeviceCountUnitUi.CPS,
                    actions::onDeviceCountUnitChange, label = { u -> if (u == DeviceCountUnitUi.CPS) "cps" else "cpm" },
                    enabled = idle && c.countUnit != null, leading = { FtRowIcon(Icons.Rounded.Speed) },
                )
            }
        }
        if (f.languages.isNotEmpty()) row {
            ChoiceRow(
                it, stringResource(R.string.device_language), f.languages, c.language ?: "",
                actions::onDeviceLanguageChange, label = { tag -> languageName(tag) },
                enabled = idle && c.language != null, leading = { FtRowIcon(Icons.Rounded.Language) },
            )
        }
    }
}

/** Live reading: the smoothed value (default) or the detector's own per-record value. App-side, so it needs no connection. */
internal fun LazyListScope.deviceValueDisplaySection(state: DeviceUiState, actions: DeviceActions) {
    group("device_value_display", header = { stringResource(R.string.device_value_header) }) {
        row {
            ChoiceRow(
                it, stringResource(R.string.device_value_display), ValueDisplay.entries, state.valueDisplay,
                actions::onValueDisplayChange,
                label = { v -> stringResource(if (v == ValueDisplay.SMOOTHED) R.string.device_value_smoothed else R.string.device_value_detector) },
                summary = stringResource(R.string.device_value_display_summary), leading = { FtRowIcon(Icons.Rounded.FilterAlt) },
            )
        }
    }
}

/** Measurement registers whose meaning isn't documented: shown, never written. */
internal fun LazyListScope.deviceMeasurementSection(state: DeviceUiState) {
    val v = state.controls.vendorValues
    val keys = listOf("CPS_FILTER", "RAW_FILTER", "ALARM_MODE", "USE_nSv_h").filter { it in v }
    if (keys.isEmpty()) return
    group("device_measurement", header = { stringResource(R.string.device_measurement_header) }, footer = { stringResource(R.string.device_vendor_footer) }) {
        for (k in keys) vendorRow(v, k, if (k.contains("FILTER")) Icons.Rounded.FilterAlt else Icons.Rounded.Code)
    }
}

/** Save the detector's settings as a file / restore them with a per-field preview. */
internal fun LazyListScope.deviceBackupSection(state: DeviceUiState, actions: DeviceActions) {
    if (!state.features.backup) return
    val connected = state.link == app.fieldtick.model.LinkState.CONNECTED
    val free = connected && state.busy == null
    group("device_backup", header = { stringResource(R.string.device_backup_header) }, footer = { stringResource(R.string.device_backup_footer) }) {
        row {
            NavRow(
                it, stringResource(R.string.device_backup_export), onClick = actions::onExportDeviceSettings,
                summary = stringResource(R.string.device_backup_export_summary), leading = { FtRowIcon(Icons.Rounded.FileUpload) },
                enabled = free, showChevron = false,
                trailing = if (state.busy == DeviceCommand.EXPORT_SETTINGS) { { LoadingIndicator(Modifier.size(32.dp)) } } else null,
            )
        }
        row {
            NavRow(
                it, stringResource(R.string.device_backup_restore), onClick = actions::onImportDeviceSettings,
                summary = stringResource(R.string.device_backup_restore_summary), leading = { FtRowIcon(Icons.Rounded.FileDownload) },
                enabled = free, showChevron = false,
                trailing = if (state.busy == DeviceCommand.RESTORE_SETTINGS) { { LoadingIndicator(Modifier.size(32.dp)) } } else null,
            )
        }
    }
    state.restoreResult?.let { r ->
        block("device_restore_result") {
            val problems = r.problems
            NoticeCard(
                if (problems.isEmpty()) NoticeKind.SUCCESS else NoticeKind.WARNING,
                title = stringResource(R.string.device_restore_done_title, r.written),
                body = buildString {
                    if (problems.isEmpty()) append(stringResource(R.string.device_restore_done_ok))
                    else {
                        append(stringResource(R.string.device_restore_done_problems, problems.size))
                        problems.forEach { p ->
                            append("\n• ").append(settingLabel(p.key)).append(": ")
                            append(if (p.status == RestoreRowStatus.FAILED) stringResource(R.string.device_restore_failed) else stringResource(R.string.device_restore_mismatch))
                        }
                    }
                    if (r.skipped > 0) append("\n").append(stringResource(R.string.device_restore_skipped, r.skipped))
                },
                actions = { NoticeButton(onClick = actions::onDismissRestoreResult) { Text(stringResource(R.string.action_done)) } },
            )
        }
    }
}

/** Turn the detector off (with an explanation of what happens to alarms). */
internal fun LazyListScope.devicePowerSection(state: DeviceUiState, open: (DeviceDialog) -> Unit) {
    if (!state.features.powerOff) return
    val connected = state.link == app.fieldtick.model.LinkState.CONNECTED
    group("device_power", header = { stringResource(R.string.device_power_header) }) {
        row {
            NavRow(
                it, stringResource(R.string.device_power_off), onClick = { open(DeviceDialog.PowerOff) },
                summary = stringResource(R.string.device_power_off_summary),
                leading = { FtRowIcon(Icons.Rounded.PowerSettingsNew, tint = MaterialTheme.colorScheme.error) },
                enabled = connected && state.busy == null, showChevron = false,
                trailing = if (state.busy == DeviceCommand.POWER_OFF) { { LoadingIndicator(Modifier.size(32.dp)) } } else null,
            )
        }
    }
}

/**
 * What this detector doesn't let FieldTick change, as one quiet group instead of silently missing sections
 * (from its capabilities; only once they are known).
 */
internal fun LazyListScope.deviceUnsupportedSection(state: DeviceUiState) {
    if (!state.featuresKnown) return
    val f = state.features
    val missing = buildList {
        if (!f.display) add(R.string.device_display_header)
        if (!f.sound && !f.vibration && !f.alertSources) add(R.string.device_sound_header)
        if (!f.deviceAlarms) add(R.string.device_alarms_header)
        if (!f.units && f.languages.isEmpty()) add(R.string.device_units_header)
        if (!f.backup) add(R.string.device_backup_header)
        if (!f.doseReset && !f.spectrumReset) add(R.string.device_reset_header)
        if (!f.powerOff) add(R.string.device_power_header)
    }
    if (missing.isEmpty()) return
    group(
        "device_unsupported",
        header = { state.detectorName?.let { stringResource(R.string.device_unsupported_header, it) } ?: stringResource(R.string.device_unsupported_header_generic) },
    ) {
        row {
            ContentRow(
                it,
                leading = { FtRowIcon(Icons.Rounded.Warning, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
            ) {
                Text(
                    stringResource(R.string.device_unsupported_body, missing.map { id -> stringResource(id) }.joinToString(", ")),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Developer mode only: raw register write. */
internal fun LazyListScope.deviceDeveloperSection(state: DeviceUiState, open: (DeviceDialog) -> Unit) {
    if (!state.developerMode || !state.features.registerWrite) return
    val connected = state.link == app.fieldtick.model.LinkState.CONNECTED
    group("device_developer", header = { stringResource(R.string.device_developer_header) }, footer = { stringResource(R.string.device_register_footer) }) {
        row {
            NavRow(
                it, stringResource(R.string.device_register_write), onClick = { open(DeviceDialog.RegisterWrite) },
                summary = stringResource(R.string.device_register_write_summary),
                leading = { FtRowIcon(Icons.Rounded.DeveloperMode) }, enabled = connected && state.busy == null, showChevron = false,
                trailing = if (state.busy == DeviceCommand.WRITE_REGISTER) { { LoadingIndicator(Modifier.size(32.dp)) } } else null,
            )
        }
        state.lastRegisterWrite?.let { w ->
            row {
                ContentRow(
                    it,
                    leading = { FtRowIcon(if (w.verified) Icons.Rounded.Code else Icons.Rounded.Warning, tint = if (w.verified) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error) },
                    supporting = {
                        Text(
                            stringResource(
                                R.string.device_register_result,
                                w.before?.let { b -> "0x%X".format(b) } ?: UnitFormat.DASH, "0x%X".format(w.written), w.readBack?.let { b -> "0x%X".format(b) } ?: UnitFormat.DASH,
                            ),
                        )
                    },
                    trailing = {
                        Text(
                            stringResource(if (w.verified) R.string.device_register_verified else R.string.device_register_not_kept),
                            style = MaterialTheme.typography.labelLarge,
                            color = if (w.verified) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                        )
                    },
                ) { Text("${w.name} · 0x%04X".format(w.address), maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        }
    }
}

// ---- shared bits ------------------------------------------------------------------------------

private fun app.fieldtick.settings.components.GroupScope.vendorRow(values: Map<String, String>, name: String, icon: ImageVector) {
    val raw = values[name] ?: return
    row {
        val v = when (raw) { "true" -> stringResource(R.string.value_on); "false" -> stringResource(R.string.value_off); else -> raw }
        ContentRow(
            it,
            leading = { FtRowIcon(icon) },
            trailing = { Text(v, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant) },
            supporting = { Text(stringResource(R.string.device_vendor_value)) },
        ) { Text(vendorLabel(name)) }
    }
}

@Composable
internal fun durationLabel(seconds: Int): String =
    if (seconds >= 60 && seconds % 60 == 0) stringResource(R.string.unit_minutes_short, seconds / 60) else stringResource(R.string.unit_seconds_short, seconds)

@Composable
internal fun orientationLabel(o: DeviceOrientationUi): String = stringResource(
    when (o) {
        DeviceOrientationUi.AUTO -> R.string.device_orientation_auto
        DeviceOrientationUi.RIGHT -> R.string.device_orientation_right
        DeviceOrientationUi.LEFT -> R.string.device_orientation_left
    },
)

/** Languages are shown in their own language. */
internal fun languageName(tag: String): String = when (tag) {
    "en" -> "English"
    "ru" -> "Русский"
    "cs" -> "Čeština"
    "sk" -> "Slovenčina"
    "de" -> "Deutsch"
    else -> java.util.Locale.forLanguageTag(tag).let { it.getDisplayLanguage(it).replaceFirstChar(Char::uppercase) }.ifBlank { tag }
}

@Composable
internal fun quantityLabel(q: DeviceAlarmQuantity): String = stringResource(
    when (q) {
        DeviceAlarmQuantity.DOSE_RATE -> R.string.device_q_dose_rate
        DeviceAlarmQuantity.DOSE -> R.string.device_q_dose
        DeviceAlarmQuantity.COUNT_RATE -> R.string.device_q_count_rate
    },
)

private fun quantityIcon(q: DeviceAlarmQuantity): ImageVector = when (q) {
    DeviceAlarmQuantity.DOSE_RATE -> Icons.Rounded.NotificationsActive
    DeviceAlarmQuantity.DOSE -> Icons.Rounded.WarningAmber
    DeviceAlarmQuantity.COUNT_RATE -> Icons.Rounded.Speed
}

@Composable
private fun signalsSummary(signals: Set<DeviceSignal>?): String = when {
    signals == null -> stringResource(R.string.device_not_read)
    signals.isEmpty() -> stringResource(R.string.device_masks_nothing)
    signals == DeviceSignal.ALARMS_ONLY -> stringResource(R.string.device_masks_alarms_only)
    else -> buildList {
        if (DeviceSignal.CLICKS in signals) add(stringResource(R.string.device_signal_clicks))
        if (DeviceSignal.BUTTONS in signals) add(stringResource(R.string.device_signal_buttons))
        val alarms = signals.count { it.isAlarm }
        add(
            when (alarms) {
                ALARM_BITS.size -> stringResource(R.string.device_signal_all_alarms)
                0 -> stringResource(R.string.device_signal_no_alarms)
                else -> stringResource(R.string.device_signal_some_alarms, alarms, ALARM_BITS.size)
            },
        )
    }.joinToString(", ")
}

@Composable
private fun alarmBitsSummary(signals: Set<DeviceSignal>?): String? {
    if (signals == null) return stringResource(R.string.device_not_read)
    val n = signals.count { it.isAlarm }
    return if (n in 1 until ALARM_BITS.size) stringResource(R.string.device_signal_some_alarms, n, ALARM_BITS.size) else null
}

@Composable
internal fun vendorLabel(name: String): String = when (name) {
    "SOUND_VOL" -> stringResource(R.string.device_vendor_volume)
    "LEDS_ON" -> stringResource(R.string.device_vendor_leds)
    "DISP_CONTR" -> stringResource(R.string.device_vendor_contrast)
    "CPS_FILTER" -> stringResource(R.string.device_vendor_cps_filter)
    "RAW_FILTER" -> stringResource(R.string.device_vendor_raw_filter)
    "ALARM_MODE" -> stringResource(R.string.device_vendor_alarm_mode)
    "USE_nSv_h" -> stringResource(R.string.device_vendor_nsv)
    else -> name
}

/** Localised label of a snapshot key ("display.brightness" → "Brightness"). */
@Composable
internal fun settingLabel(key: String): String {
    fun level(prefix: String) = key.removePrefix(prefix).toIntOrNull() ?: 0
    return when {
        key == "display.brightness" -> stringResource(R.string.device_brightness)
        key == "display.auto_off_s" -> stringResource(R.string.device_display_off)
        key == "display.orientation" -> stringResource(R.string.device_orientation)
        key == "display.on" -> stringResource(R.string.device_screen_on)
        key == "display.backlight" -> stringResource(R.string.device_backlight)
        key == "sound.on" -> stringResource(R.string.device_sound)
        key == "vibration.on" -> stringResource(R.string.device_vibration)
        key == "sound.sources" -> stringResource(R.string.device_sound_sources)
        key == "vibration.sources" -> stringResource(R.string.device_vibration_sources)
        key.startsWith("alarm.dose_rate.") -> stringResource(R.string.device_alarm_level, quantityLabel(DeviceAlarmQuantity.DOSE_RATE), level("alarm.dose_rate."))
        key.startsWith("alarm.dose.") -> stringResource(R.string.device_alarm_level, quantityLabel(DeviceAlarmQuantity.DOSE), level("alarm.dose."))
        key.startsWith("alarm.count_rate.") -> stringResource(R.string.device_alarm_level, quantityLabel(DeviceAlarmQuantity.COUNT_RATE), level("alarm.count_rate."))
        key == "units.dose" -> stringResource(R.string.device_dose_unit)
        key == "units.count_rate" -> stringResource(R.string.device_count_unit)
        key == "device.language" -> stringResource(R.string.device_language)
        key.startsWith("calibration.a") -> stringResource(R.string.device_calibration_coef, key.removePrefix("calibration."))
        key.startsWith("reg.") -> vendorLabel(key.removePrefix("reg."))
        else -> key
    }
}

/** Human form of a canonical snapshot value. */
@Composable
internal fun settingValue(key: String, value: String?): String {
    if (value == null) return UnitFormat.DASH
    val locale = currentLocale()
    return when {
        value == "true" -> stringResource(R.string.value_on)
        value == "false" -> stringResource(R.string.value_off)
        key == "display.auto_off_s" -> value.toIntOrNull()?.let { durationLabel(it) } ?: value
        key == "display.orientation" -> DeviceOrientationUi.entries.firstOrNull { it.name == value }?.let { orientationLabel(it) } ?: value
        key == "units.dose" -> if (value == "SIEVERT") "μSv/h" else "μR/h"
        key == "units.count_rate" -> value.lowercase()
        key == "device.language" -> languageName(value)
        key.endsWith(".sources") -> {
            val n = value.split(',').count { it.isNotBlank() }
            if (n == 0) stringResource(R.string.device_masks_nothing) else stringResource(R.string.device_sources_count, n)
        }
        key.startsWith("alarm.dose_rate.") -> value.toDoubleOrNull()?.let { DeviceAlarmLevels.label(DeviceAlarmQuantity.DOSE_RATE, it, null, null, locale) } ?: value
        key.startsWith("alarm.dose.") -> value.toDoubleOrNull()?.let { DeviceAlarmLevels.label(DeviceAlarmQuantity.DOSE, it, null, null, locale) } ?: value
        key.startsWith("alarm.count_rate.") -> value.toDoubleOrNull()?.let { DeviceAlarmLevels.label(DeviceAlarmQuantity.COUNT_RATE, it, null, null, locale) } ?: value
        else -> value
    }
}

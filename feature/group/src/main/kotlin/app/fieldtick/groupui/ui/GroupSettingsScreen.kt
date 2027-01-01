@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.groupui.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.FtAlertDialog
import app.fieldtick.designsystem.FtDialogConfirmButton
import app.fieldtick.designsystem.FtDialogDismissButton
import app.fieldtick.designsystem.FtSectionHeader
import app.fieldtick.designsystem.FtSpacing
import app.fieldtick.designsystem.FtSwitchRow
import app.fieldtick.designsystem.FtTextField
import app.fieldtick.designsystem.FtTonalButton
import app.fieldtick.groupui.R
import app.fieldtick.groupui.model.GroupFormat
import app.fieldtick.groupui.model.GroupSettingsUi
import app.fieldtick.groupui.model.TransportKind
import app.fieldtick.groupui.model.TransportProblem
import app.fieldtick.groupui.model.TransportStatusUi
import app.fieldtick.groupui.vm.GroupSettingsScreenState
import kotlinx.coroutines.launch

/** Group settings: who you are, what is shared, notifications, transports (with the no-Play-services guidance). */
@Composable
fun GroupSettingsScreen(
    state: GroupSettingsScreenState,
    onBack: () -> Unit,
    onChange: ((GroupSettingsUi) -> GroupSettingsUi) -> Unit,
    modifier: Modifier = Modifier,
    onRequestNearbyPermission: () -> Unit = {},
    onManualConnect: (host: String, port: Int) -> Unit = { _, _ -> },
    manualResult: Boolean? = null,
    onClearPhotos: () -> Unit = {},
    /** Developer options: the LAN transport's recent log (interfaces, beacons, probes, dials), for "does not connect" reports. */
    lanDiagnostics: () -> List<String> = { emptyList() },
) {
    val s = state.settings
    GroupScaffold(stringResource(R.string.ft_grp_settings_title), onBack, modifier) { pad ->
        Column(
            Modifier.padding(pad).padding(horizontal = 16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            FtSectionHeader(stringResource(R.string.ft_grp_settings_you), padding = PaddingValues(vertical = FtSpacing.s))
            // The field edits a local draft (synchronous, as a text field needs) and writes each change through. Bound to the stored
            // value instead, every keystroke waited for the preferences round trip, so letters were lost and the cursor jumped
            // ("Alpha" became "lA", e2e round 2). The draft starts once the stored name is there and then stays the truth.
            var nameDraft by rememberSaveable { mutableStateOf<String?>(null) }
            IdentityFields(
                nameDraft ?: s.displayName, s.colourArgb,
                { v -> if (state.loaded) { val t = v.take(GroupFormat.NAME_MAX); nameDraft = t; onChange { it.copy(displayName = t) } } },
                { c -> onChange { it.copy(colourArgb = c) } },
                nameEnabled = state.loaded,
            )

            FtSectionHeader(stringResource(R.string.ft_grp_settings_sharing), padding = PaddingValues(vertical = FtSpacing.s))
            SwitchRow(R.string.ft_grp_set_auto_finds, R.string.ft_grp_set_auto_finds_sub, s.autoShareFinds) { v -> onChange { it.copy(autoShareFinds = v) } }
            SwitchRow(R.string.ft_grp_set_public, R.string.ft_grp_set_public_sub, s.allowPublicSharing) { v -> onChange { it.copy(allowPublicSharing = v) } }
            SwitchRow(R.string.ft_grp_set_thumbs, R.string.ft_grp_set_thumbs_sub, s.fetchThumbnails) { v -> onChange { it.copy(fetchThumbnails = v) } }
            SwitchRow(R.string.ft_grp_set_share_alarms, R.string.ft_grp_set_share_alarms_sub, s.shareAlarms) { v -> onChange { it.copy(shareAlarms = v) } }

            PhotoStorage(state.photoCacheBytes, onClearPhotos)

            FtSectionHeader(stringResource(R.string.ft_grp_settings_notifications), padding = PaddingValues(vertical = FtSpacing.s))
            SwitchRow(R.string.ft_grp_set_notify_alarms, R.string.ft_grp_set_notify_alarms_sub, s.notifyMemberAlarms) { v -> onChange { it.copy(notifyMemberAlarms = v) } }
            SwitchRow(R.string.ft_grp_set_mirror_watch, R.string.ft_grp_set_mirror_watch_sub, s.mirrorToWatch) { v -> onChange { it.copy(mirrorToWatch = v) } }

            FtSectionHeader(stringResource(R.string.ft_grp_settings_transports), padding = PaddingValues(vertical = FtSpacing.s))
            Text(stringResource(R.string.ft_grp_transports_intro), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val nearby = state.transports.firstOrNull { it.kind == TransportKind.NEARBY }
            SwitchRow(R.string.ft_grp_set_nearby, R.string.ft_grp_set_nearby_sub, s.transportNearby, enabled = nearby?.problem != TransportProblem.NOT_AVAILABLE) { v -> onChange { it.copy(transportNearby = v) } }
            TransportNote(nearby, onRequestNearbyPermission)
            SwitchRow(R.string.ft_grp_set_lan, R.string.ft_grp_set_lan_sub, s.transportLan) { v -> onChange { it.copy(transportLan = v) } }
            state.transports.firstOrNull { it.kind == TransportKind.LAN }?.takeIf { it.problem == TransportProblem.NEEDS_PERMISSION }?.let {
                InfoCard(container = MaterialTheme.colorScheme.secondaryContainer) {
                    Text(stringResource(R.string.ft_grp_transport_lan_needs_permission), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSecondaryContainer)
                    FtTonalButton(onClick = onRequestNearbyPermission) { Text(stringResource(R.string.ft_grp_nearby_allow)) }
                }
            }

            if (s.developerMode) {
                FtSectionHeader(stringResource(R.string.ft_grp_settings_debug), padding = PaddingValues(vertical = FtSpacing.s))
                ManualConnect(onManualConnect, manualResult)
                LanLog(lanDiagnostics)
            }
        }
    }
}

/** Storage used by friends' photos, with "Clear cached photos". */
@Composable
private fun PhotoStorage(bytes: Long, onClear: () -> Unit) {
    val size = android.text.format.Formatter.formatShortFileSize(androidx.compose.ui.platform.LocalContext.current, bytes)
    var confirm by rememberSaveable { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.ft_grp_set_photos_title), style = MaterialTheme.typography.bodyLarge)
        if (bytes > 0) {
            Text(stringResource(R.string.ft_grp_set_photos_sub, size), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FtTonalButton(onClick = { confirm = true }) { Text(stringResource(R.string.ft_grp_set_photos_clear)) }
        } else {
            Text(stringResource(R.string.ft_grp_set_photos_none), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (confirm) FtAlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text(stringResource(R.string.ft_grp_set_photos_clear_title)) },
        text = { Text(stringResource(R.string.ft_grp_set_photos_clear_body)) },
        confirmButton = { FtDialogConfirmButton(onClick = { confirm = false; onClear() }, destructive = true) { Text(stringResource(R.string.ft_grp_set_photos_clear)) } },
        dismissButton = { FtDialogDismissButton(onClick = { confirm = false }) { Text(stringResource(R.string.ft_grp_photo_cancel)) } },
    )
}

@Composable
private fun TransportNote(t: TransportStatusUi?, onRequestPermission: () -> Unit) {
    when (t?.problem) {
        TransportProblem.NOT_AVAILABLE -> NearbyMissingCard()
        TransportProblem.NEEDS_PERMISSION -> InfoCard(container = MaterialTheme.colorScheme.secondaryContainer) {
            Text(stringResource(R.string.ft_grp_nearby_permission), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSecondaryContainer)
            FtTonalButton(onClick = onRequestPermission) { Text(stringResource(R.string.ft_grp_nearby_allow)) }
        }
        else -> Unit
    }
}

@Composable
private fun SwitchRow(title: Int, summary: Int, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    FtSwitchRow(stringResource(title), checked, onChange, summary = stringResource(summary), enabled = enabled)
}

/** Developer options only: the LAN transport's log, refreshed every 2 s while shown, with Copy for a bug report. */
@Composable
private fun LanLog(read: () -> List<String>) {
    var shown by rememberSaveable { mutableStateOf(false) }
    val lines by androidx.compose.runtime.produceState(emptyList<String>(), shown) {
        while (shown) { value = read(); kotlinx.coroutines.delay(2_000) }
    }
    val clipboard = androidx.compose.ui.platform.LocalClipboard.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    Row(verticalAlignment = Alignment.CenterVertically) {
        FtTonalButton(onClick = { shown = !shown }) { Text(stringResource(R.string.ft_grp_debug_lan_log)) }
        if (shown) FtTonalButton(onClick = {
            val text = lines.joinToString("\n")
            scope.launch { clipboard.setClipEntry(androidx.compose.ui.platform.ClipEntry(android.content.ClipData.newPlainText("FieldTick LAN log", text))) }
        }, modifier = Modifier.padding(start = 8.dp)) { Text(stringResource(R.string.ft_grp_debug_copy)) }
    }
    if (shown) Text(
        lines.ifEmpty { listOf("-") }.joinToString("\n"),
        style = MaterialTheme.typography.bodySmall.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** Developer options only: dial another phone or emulator by address (design 3.3 and 9.3). */
@Composable
private fun ManualConnect(onConnect: (String, Int) -> Unit, result: Boolean?) {
    var host by rememberSaveable { mutableStateOf("10.0.2.2") }
    var port by rememberSaveable { mutableStateOf("7001") }
    FtTextField(host, { host = it }, singleLine = true, label = { Text(stringResource(R.string.ft_grp_debug_host)) }, modifier = Modifier.fillMaxWidth())
    FtTextField(
        port, { port = it.filter(Char::isDigit).take(5) }, singleLine = true,
        label = { Text(stringResource(R.string.ft_grp_debug_port)) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth(),
    )
    Row(verticalAlignment = Alignment.CenterVertically) {
        FtTonalButton(onClick = { port.toIntOrNull()?.takeIf { it in 1..65535 }?.let { onConnect(host, it) } }, enabled = host.isNotBlank()) {
            Text(stringResource(R.string.ft_grp_debug_connect))
        }
        result?.let { FtTonalButton(onClick = {}, enabled = false) { Text(stringResource(if (it) R.string.ft_grp_debug_ok else R.string.ft_grp_debug_fail)) } }
    }
}

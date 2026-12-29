@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.settings.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.ReportProblem
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.fieldtick.settings.DiagnosticsActions
import app.fieldtick.settings.DiagnosticsUiState
import app.fieldtick.settings.LogLevel
import app.fieldtick.settings.MqttStatusUi
import app.fieldtick.settings.LogLine
import app.fieldtick.settings.R
import app.fieldtick.settings.components.ConfirmDialog
import app.fieldtick.settings.components.ContentRow
import app.fieldtick.settings.components.NavRow
import app.fieldtick.designsystem.FtRowIcon
import app.fieldtick.settings.components.SectionHeader
import app.fieldtick.settings.components.SettingsScaffold
import app.fieldtick.settings.components.SwitchRow
import app.fieldtick.settings.components.block
import app.fieldtick.settings.components.group
import app.fieldtick.settings.logic.Fmt
import app.fieldtick.settings.logic.LogFilter
import app.fieldtick.designsystem.FtTonalButton

/** Connection log, record counters, raw captures and developer switches. */
@Composable
fun DiagnosticsScreen(
    state: DiagnosticsUiState,
    actions: DiagnosticsActions,
    modifier: Modifier = Modifier,
    /** Extra space at the end of the list so host-drawn floating buttons never cover the last rows. */
    bottomContentPadding: androidx.compose.ui.unit.Dp = 0.dp,
) {
    val locale = currentLocale()
    var query by rememberSaveable { mutableStateOf("") }
    var minLevel by rememberSaveable { mutableStateOf(LogLevel.DEBUG) }
    val filtered = remember(state.log, query, minLevel) { LogFilter.apply(state.log, query, minLevel) }
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    var confirmDelete by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmDeleteCrashes by rememberSaveable { mutableStateOf(false) }
    var confirmCrashNow by rememberSaveable { mutableStateOf(false) }

    SettingsScaffold(title = stringResource(R.string.diag_title), onBack = actions::onBack, modifier = modifier) {
        block("bundle", topPadding = false) {
            Column {
                Text(stringResource(R.string.diag_bundle_summary), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.size(8.dp))
                Text(stringResource(R.string.diag_github_hint), style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.size(8.dp))
                FilledTonalButton(onClick = actions::onReportOnGitHub, enabled = !state.exportingBundle) {
                    Icon(Icons.Rounded.BugReport, null, Modifier.size(18.dp))
                    Spacer(Modifier.size(8.dp))
                    Text(stringResource(R.string.diag_github))
                }
                Spacer(Modifier.size(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = actions::onExportDebugBundle, enabled = !state.exportingBundle) {
                        Icon(Icons.Rounded.Inventory2, null, Modifier.size(18.dp))
                        Spacer(Modifier.size(8.dp))
                        Text(stringResource(R.string.diag_bundle))
                    }
                    if (state.exportingBundle) {
                        Spacer(Modifier.size(12.dp))
                        LoadingIndicator(Modifier.size(32.dp))
                    }
                }
            }
        }

        group("records", header = { stringResource(R.string.diag_records_header) }) {
            state.packetsPerSecond?.let { pps ->
                row { CountRow(it, stringResource(R.string.diag_packet_rate), Fmt.decimal(pps, locale, 1) + " /s") }
            }
            if (state.recordCounts.isEmpty()) {
                row { ContentRow(it) { Text(stringResource(R.string.diag_records_empty), color = MaterialTheme.colorScheme.onSurfaceVariant) } }
            } else {
                row {
                    ContentRow(it, supporting = {
                        Column(Modifier.fillMaxWidth()) {
                            state.recordCounts.entries.sortedByDescending { e -> e.value }.forEach { (name, count) ->
                                Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                                    Text(name, fontFamily = FontFamily.Monospace, fontSize = 14.sp, modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface)
                                    Text(Fmt.decimal(count.toDouble(), locale, 0), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                                }
                            }
                        }
                    }) { Text(stringResource(R.string.diag_records_by_type)) }
                }
            }
        }

        group("captures", header = { stringResource(R.string.diag_captures_header) }, footer = { stringResource(R.string.diag_captures_footer) }) {
            row {
                SwitchRow(
                    it, stringResource(R.string.diag_capture), state.capturing, actions::onCaptureChange,
                    summary = stringResource(R.string.diag_capture_summary),
                    leading = { FtRowIcon(Icons.Rounded.FiberManualRecord, tint = if (state.capturing) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant) },
                )
            }
            state.captures.forEach { f ->
                row {
                    ContentRow(
                        it,
                        supporting = { Text(dateTime(f.modifiedWallMs) + " · " + Fmt.bytes(f.sizeBytes, locale)) },
                        trailing = {
                            Row {
                                IconButton(onClick = { actions.onShareCapture(f.name) }) {
                                    Icon(Icons.Rounded.Share, contentDescription = stringResource(R.string.diag_share_capture, f.name))
                                }
                                IconButton(onClick = { actions.onExportCapture(f.name) }) {
                                    Icon(Icons.Rounded.FileDownload, contentDescription = stringResource(R.string.diag_export_capture, f.name))
                                }
                                IconButton(onClick = { confirmDelete = f.name }) {
                                    Icon(Icons.Rounded.Delete, contentDescription = stringResource(R.string.diag_delete_capture, f.name))
                                }
                            }
                        },
                    ) {
                        Text(
                            f.name, fontFamily = FontFamily.Monospace, fontSize = 13.sp,
                            maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.MiddleEllipsis,
                        )
                    }
                }
            }
        }

        group("crash", header = { stringResource(R.string.diag_crash_header) }, footer = { stringResource(R.string.diag_crash_footer) }) {
            row {
                SwitchRow(
                    it, stringResource(R.string.diag_crash_prompt), state.crashPromptEnabled, actions::onCrashPromptChange,
                    summary = stringResource(R.string.diag_crash_prompt_summary), leading = { FtRowIcon(Icons.Rounded.ReportProblem) },
                )
            }
            if (state.crashReports.isEmpty()) {
                row { ContentRow(it) { Text(stringResource(R.string.diag_crash_empty), color = MaterialTheme.colorScheme.onSurfaceVariant) } }
            } else {
                state.crashReports.forEach { c ->
                    row {
                        ContentRow(
                            it,
                            supporting = {
                                Column {
                                    Text(dateTime(c.timeMs))
                                    if (c.summary.isNotBlank()) {
                                        Text(
                                            c.summary, fontFamily = FontFamily.Monospace, fontSize = 12.sp, maxLines = 2,
                                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            },
                        ) {
                            val kind = stringResource(crashKindLabel(c.kind))
                            Text(if (c.fromWatch) stringResource(R.string.diag_crash_from_watch, kind) else kind)
                        }
                    }
                }
                row {
                    ContentRow(it) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilledTonalButton(onClick = actions::onReportOnGitHub, enabled = !state.sharingCrashReports) {
                                Icon(Icons.Rounded.BugReport, null, Modifier.size(18.dp))
                                Spacer(Modifier.size(8.dp))
                                Text(stringResource(R.string.diag_github))
                            }
                            OutlinedButton(onClick = actions::onShareCrashReports, enabled = !state.sharingCrashReports) {
                                Icon(Icons.Rounded.Share, null, Modifier.size(18.dp))
                                Spacer(Modifier.size(8.dp))
                                Text(stringResource(R.string.diag_crash_share))
                            }
                            FtTonalButton(onClick = { confirmDeleteCrashes = true }) {
                                Icon(Icons.Rounded.DeleteSweep, null, Modifier.size(18.dp))
                                Spacer(Modifier.size(6.dp))
                                Text(stringResource(R.string.diag_crash_delete_all))
                            }
                        }
                    }
                }
            }
        }

        state.integrationStatus?.let { integ ->
            group("integrations", header = { stringResource(R.string.diag_integrations_header) }) {
                row {
                    val detail = if (integ.broadcastEnabled) {
                        stringResource(R.string.integrations_status_broadcast_detail, integ.broadcastSentCount, integ.broadcastRateLimitedCount)
                    } else {
                        stringResource(R.string.integrations_state_disabled)
                    }
                    ContentRow(it, supporting = {
                        Column {
                            Text(detail)
                            integ.broadcastLastError?.let { err ->
                                Text(err, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }) { Text(stringResource(R.string.diag_integrations_broadcast)) }
                }
                row {
                    val statusLabel = mqttStatusLabel(integ.mqttState, integ.mqttReconnectAttempt)
                    ContentRow(it, supporting = {
                        Column {
                            Text(
                                buildString {
                                    append(statusLabel)
                                    if (integ.mqttBrokerUri.isNotBlank()) append(" · ").append(integ.mqttBrokerUri)
                                },
                            )
                            if (integ.mqttState != MqttStatusUi.DISABLED) {
                                Text(
                                    stringResource(
                                        R.string.integrations_status_mqtt_detail,
                                        integ.mqttPublishedCount,
                                        integ.mqttQueuedCount,
                                        integ.mqttDroppedCount,
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (integ.mqttDiscoveryPublished) {
                                Text(
                                    stringResource(R.string.integrations_status_ha_active),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                            integ.mqttLastError?.let { err ->
                                Text(err, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }) { Text(stringResource(R.string.diag_integrations_mqtt)) }
                }
            }
        }

        group(
            "detectors", header = { stringResource(R.string.diag_detectors_header) },
            footer = { stringResource(R.string.diag_detectors_footer) },
        ) {
            row {
                SwitchRow(
                    it, stringResource(R.string.diag_experimental_detectors), state.experimentalDetectors, actions::onExperimentalDetectorsChange,
                    summary = stringResource(R.string.diag_experimental_detectors_summary), leading = { FtRowIcon(Icons.Rounded.Sensors) },
                )
            }
        }

        group("developer", header = { stringResource(R.string.diag_developer_header) }) {
            row {
                SwitchRow(
                    it, stringResource(R.string.diag_developer), state.developerMode, actions::onDeveloperModeChange,
                    summary = stringResource(R.string.diag_developer_summary), leading = { FtRowIcon(Icons.Rounded.Code) },
                )
            }
            // With developer options off, the tools below are simply absent: say so and how to get them.
            if (!state.developerMode && !state.simulatorEnabled) {
                row {
                    NavRow(
                        it, stringResource(R.string.diag_developer_off), { actions.onDeveloperModeChange(true) },
                        summary = stringResource(R.string.diag_developer_off_summary), leading = { FtRowIcon(Icons.Rounded.Science) },
                        showChevron = false,
                    )
                }
            }
            // Keep the switch visible while the simulator runs, so fake readings can always be stopped.
            if (state.developerMode || state.simulatorEnabled) {
                row {
                    SwitchRow(
                        it, stringResource(R.string.diag_simulator), state.simulatorEnabled, actions::onSimulatorChange,
                        summary = stringResource(R.string.diag_simulator_summary), leading = { FtRowIcon(Icons.Rounded.Science) },
                    )
                }
            }
            if (state.simulatorEnabled) {
                row {
                    SwitchRow(
                        it, stringResource(R.string.diag_sim_hotspots), state.simulatorHotspots, actions::onSimulatorHotspotsChange,
                        summary = stringResource(R.string.diag_sim_hotspots_summary), leading = { FtRowIcon(Icons.Rounded.Science) },
                    )
                }
            }
            if (state.developerMode && !state.debugBuild) {
                row {
                    NavRow(
                        it, stringResource(R.string.diag_sim_tools_debug_only), {}, enabled = false,
                        summary = stringResource(R.string.diag_sim_tools_debug_only_summary), leading = { FtRowIcon(Icons.Rounded.Science) },
                        showChevron = false,
                    )
                }
            }
            if (state.developerMode && state.debugBuild) {
                row {
                    NavRow(
                        it, stringResource(R.string.diag_sim_link_loss), actions::onSimulateLinkLoss,
                        summary = stringResource(R.string.diag_sim_link_loss_summary), leading = { FtRowIcon(Icons.Rounded.LinkOff) },
                        showChevron = false,
                    )
                }
                row {
                    NavRow(
                        it, stringResource(R.string.diag_sim_spike), actions::onSimulateDoseSpike,
                        summary = stringResource(R.string.diag_sim_spike_summary), leading = { FtRowIcon(Icons.Rounded.Science) },
                        showChevron = false,
                    )
                }
            }
            if (state.developerMode) {
                row {
                    NavRow(
                        it, stringResource(R.string.diag_crash_test), { confirmCrashNow = true },
                        summary = stringResource(R.string.diag_crash_test_summary), leading = { FtRowIcon(Icons.Rounded.ReportProblem) },
                        showChevron = false,
                    )
                }
            }
        }

        item(key = "log_header") {
            Column {
                SectionHeader(stringResource(R.string.diag_log_header))
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    leadingIcon = { Icon(Icons.Rounded.Search, null) },
                    placeholder = { Text(stringResource(R.string.diag_log_filter)) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(28.dp),
                )
                Spacer(Modifier.size(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(LogLevel.DEBUG, LogLevel.INFO, LogLevel.WARN, LogLevel.ERROR).forEach { level ->
                        FilterChip(
                            selected = minLevel == level,
                            onClick = { minLevel = level },
                            label = { Text(levelFilterLabel(level)) },
                            leadingIcon = if (minLevel == level) { { Icon(Icons.Rounded.Check, null, Modifier.size(FilterChipDefaults.IconSize)) } } else null,
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.diag_log_count, filtered.size, state.log.size),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    FtTonalButton(onClick = { actions.onCopyLog(LogFilter.toText(filtered)) }, enabled = filtered.isNotEmpty()) {
                        Icon(Icons.Rounded.ContentCopy, null, Modifier.size(18.dp))
                        Spacer(Modifier.size(6.dp))
                        Text(stringResource(R.string.action_copy))
                    }
                    FtTonalButton(onClick = { confirmClear = true }, enabled = state.log.isNotEmpty()) {
                        Icon(Icons.Rounded.DeleteSweep, null, Modifier.size(18.dp))
                        Spacer(Modifier.size(6.dp))
                        Text(stringResource(R.string.diag_log_clear))
                    }
                }
                Spacer(Modifier.size(4.dp))
            }
        }
        if (filtered.isEmpty()) {
            item(key = "log_empty") {
                Text(
                    stringResource(if (state.log.isEmpty()) R.string.diag_log_empty else R.string.diag_log_no_match),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            }
        } else {
            item(key = "log_box") {
                // Bounded height with its own scrolling: Compose hands the drag over to the page at either end.
                androidx.compose.foundation.lazy.LazyColumn(
                    Modifier.fillMaxWidth().height(320.dp).clip(RoundedCornerShape(16.dp)),
                ) {
                    items(filtered.size, key = { i -> "log_$i" }) { i ->
                        LogRow(filtered[i], first = i == 0, last = i == filtered.lastIndex)
                    }
                }
            }
        }
        if (bottomContentPadding > 0.dp) {
            item(key = "__fab_spacer") { Spacer(Modifier.size(bottomContentPadding)) }
        }
    }

    if (confirmClear) {
        ConfirmDialog(
            title = stringResource(R.string.diag_clear_q),
            text = stringResource(R.string.diag_clear_text),
            confirmLabel = stringResource(R.string.diag_log_clear),
            onConfirm = actions::onClearLog,
            onDismiss = { confirmClear = false },
        )
    }
    if (confirmDeleteCrashes) {
        ConfirmDialog(
            title = stringResource(R.string.diag_crash_delete_q),
            text = stringResource(R.string.diag_crash_delete_text),
            confirmLabel = stringResource(R.string.action_delete),
            onConfirm = actions::onDeleteCrashReports,
            onDismiss = { confirmDeleteCrashes = false },
        )
    }
    if (confirmCrashNow) {
        ConfirmDialog(
            title = stringResource(R.string.diag_crash_test_q),
            text = stringResource(R.string.diag_crash_test_text),
            confirmLabel = stringResource(R.string.diag_crash_test),
            onConfirm = actions::onCrashNow,
            onDismiss = { confirmCrashNow = false },
        )
    }
    confirmDelete?.let { name ->
        ConfirmDialog(
            title = stringResource(R.string.diag_delete_q),
            text = name,
            confirmLabel = stringResource(R.string.action_delete),
            onConfirm = { actions.onDeleteCapture(name) },
            onDismiss = { confirmDelete = null },
        )
    }
}

@Composable
private fun CountRow(shapes: androidx.compose.material3.ListItemShapes, name: String, value: String) {
    ContentRow(
        shapes,
        trailing = { Text(value, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary) },
    ) { Text(name) }
}

@Composable
private fun LogRow(line: LogLine, first: Boolean, last: Boolean) {
    val cs = MaterialTheme.colorScheme
    val locale = currentLocale()
    val color = when (line.level) {
        LogLevel.ERROR -> cs.error
        LogLevel.WARN -> cs.tertiary
        LogLevel.INFO -> cs.onSurface
        LogLevel.DEBUG -> cs.onSurfaceVariant
    }
    val shape = RoundedCornerShape(
        topStart = if (first) 16.dp else 0.dp, topEnd = if (first) 16.dp else 0.dp,
        bottomStart = if (last) 16.dp else 0.dp, bottomEnd = if (last) 16.dp else 0.dp,
    )
    Row(
        Modifier
            .fillMaxWidth()
            .background(cs.surfaceContainerLowest, shape)
            .padding(horizontal = 12.dp, vertical = 2.dp)
            .padding(top = if (first) 8.dp else 0.dp, bottom = if (last) 8.dp else 0.dp),
    ) {
        Text(
            text = logTime(line.wallMs, locale) + " " + line.level.name.first() + " " + line.tag + ": " + line.message,
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            color = if (color == Color.Unspecified) cs.onSurface else color,
        )
    }
}

private fun crashKindLabel(kind: app.fieldtick.model.crash.CrashKind): Int = when (kind) {
    app.fieldtick.model.crash.CrashKind.CRASH -> R.string.diag_crash_kind_crash
    app.fieldtick.model.crash.CrashKind.ANR -> R.string.diag_crash_kind_anr
    app.fieldtick.model.crash.CrashKind.NATIVE -> R.string.diag_crash_kind_native
}

@Composable
private fun levelFilterLabel(level: LogLevel): String = stringResource(
    when (level) {
        LogLevel.DEBUG -> R.string.diag_level_all
        LogLevel.INFO -> R.string.diag_level_info
        LogLevel.WARN -> R.string.diag_level_warn
        LogLevel.ERROR -> R.string.diag_level_error
    },
)

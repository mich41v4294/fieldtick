@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.settings.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.fieldtick.settings.BackupEntry
import app.fieldtick.settings.BackupStatus
import app.fieldtick.settings.PendingRestoreUi
import app.fieldtick.settings.R
import app.fieldtick.settings.SettingsActions
import app.fieldtick.settings.SettingsUiState
import app.fieldtick.settings.components.ConfirmDialog
import app.fieldtick.settings.components.ContentRow
import app.fieldtick.settings.components.NavRow
import app.fieldtick.settings.components.NoticeCard
import app.fieldtick.settings.components.NoticeKind
import app.fieldtick.settings.components.RowIcon
import app.fieldtick.settings.components.SettingsScaffold
import app.fieldtick.settings.components.SwitchRow
import app.fieldtick.settings.components.block
import app.fieldtick.settings.components.group
import app.fieldtick.settings.logic.Fmt

@Composable
fun BackupSettingsScreen(state: SettingsUiState, actions: SettingsActions, modifier: Modifier = Modifier) {
    val b = state.backup
    val locale = currentLocale()
    var confirmRestoreId by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmImport by rememberSaveable { mutableStateOf(false) }
    var confirmDisconnect by rememberSaveable { mutableStateOf(false) }
    val running = b.status == BackupStatus.RUNNING

    SettingsScaffold(title = stringResource(R.string.backup_title), onBack = actions::onBack, modifier = modifier) {
        if (state.pendingRestore != PendingRestoreUi.NONE) {
            block("pending_restore", topPadding = false) { PendingRestoreBanner(state, actions) }
        }
        if (!b.driveConfigured) {
            block("not_configured", topPadding = false) {
                NoticeCard(
                    kind = NoticeKind.WARNING,
                    title = stringResource(R.string.backup_not_configured_title),
                    body = stringResource(R.string.backup_not_configured_body),
                    icon = Icons.Outlined.CloudOff,
                )
            }
        }

        group("drive", header = { stringResource(R.string.backup_drive_header) }, footer = { stringResource(R.string.backup_drive_footer) }) {
            val account = b.account
            if (account == null) {
                row {
                    ContentRow(
                        it,
                        leading = { RowIcon(Icons.Outlined.AccountCircle) },
                        supporting = {
                            Column {
                                Text(stringResource(R.string.backup_connect_summary))
                                Spacer(Modifier.size(8.dp))
                                Button(onClick = actions::onDriveConnect, enabled = b.driveConfigured) {
                                    Text(stringResource(R.string.backup_connect))
                                }
                            }
                        },
                    ) { Text(stringResource(R.string.backup_not_connected)) }
                }
            } else {
                row {
                    ContentRow(
                        it,
                        leading = { RowIcon(Icons.Outlined.AccountCircle) },
                        trailing = { TextButton(onClick = { confirmDisconnect = true }) { Text(stringResource(R.string.backup_disconnect)) } },
                        supporting = { Text(account, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    ) { Text(stringResource(R.string.backup_connected_as)) }
                }
                row {
                    ContentRow(
                        it,
                        leading = { RowIcon(Icons.Outlined.CloudSync) },
                        supporting = {
                            Column(Modifier.fillMaxWidth()) {
                                when (b.status) {
                                    BackupStatus.RUNNING -> {
                                        Text(stringResource(R.string.backup_running))
                                        Spacer(Modifier.size(8.dp))
                                        LinearWavyProgressIndicator(Modifier.fillMaxWidth())
                                    }
                                    BackupStatus.FAILED -> Text(
                                        stringResource(R.string.backup_failed, b.lastError ?: "?"),
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                    else -> Text(
                                        b.lastBackupWallMs?.let { t -> stringResource(R.string.backup_last, relativeTime(t)) }
                                            ?: stringResource(R.string.backup_never),
                                    )
                                }
                                Spacer(Modifier.size(8.dp))
                                Button(onClick = actions::onBackupNow, enabled = !running) {
                                    Icon(Icons.Outlined.Backup, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.size(8.dp))
                                    Text(stringResource(R.string.backup_now))
                                }
                            }
                        },
                    ) { Text(stringResource(R.string.backup_status)) }
                }
                row {
                    SwitchRow(
                        it, stringResource(R.string.backup_auto), b.autoBackup, actions::onAutoBackupChange,
                        summary = stringResource(R.string.backup_auto_summary),
                        leading = { RowIcon(Icons.Outlined.Schedule) },
                    )
                }
            }
        }

        if (b.account != null) {
            group("list", header = { stringResource(R.string.backup_list_header) }) {
                row {
                    ContentRow(
                        it,
                        trailing = {
                            IconButton(onClick = actions::onRefreshBackups, enabled = !b.loadingList) {
                                Icon(Icons.Outlined.Refresh, contentDescription = stringResource(R.string.backup_refresh))
                            }
                        },
                        supporting = {
                            Text(
                                when {
                                    b.loadingList -> stringResource(R.string.backup_list_loading)
                                    b.backups.isEmpty() -> stringResource(R.string.backup_list_empty)
                                    else -> stringResource(R.string.backup_list_summary)
                                },
                            )
                        },
                    ) { Text(stringResource(R.string.backup_list_title)) }
                }
                b.backups.forEach { entry ->
                    row {
                        ContentRow(
                            it,
                            leading = { RowIcon(Icons.Outlined.Inventory2) },
                            trailing = {
                                TextButton(onClick = { confirmRestoreId = entry.id }, enabled = !running) {
                                    Text(stringResource(R.string.action_restore))
                                }
                            },
                            supporting = { Text(dateTime(entry.createdWallMs) + " · " + Fmt.bytes(entry.sizeBytes, locale)) },
                        ) { Text(entry.name) }
                    }
                }
            }
        }

        group("local", header = { stringResource(R.string.backup_local_header) }, footer = { stringResource(R.string.backup_local_footer) }) {
            row {
                NavRow(
                    it, stringResource(R.string.backup_export), onClick = actions::onExportLocal,
                    summary = stringResource(R.string.backup_export_summary),
                    leading = { RowIcon(Icons.Outlined.FileDownload) }, enabled = !b.localBusy, showChevron = false,
                )
            }
            row {
                NavRow(
                    it, stringResource(R.string.backup_import), onClick = { confirmImport = true },
                    summary = stringResource(R.string.backup_import_summary),
                    leading = { RowIcon(Icons.Outlined.FileUpload) }, enabled = !b.localBusy, showChevron = false,
                )
            }
        }
        if (b.localBusy) {
            block("local_busy") { LinearWavyProgressIndicator(Modifier.fillMaxWidth()) }
        }
    }

    confirmRestoreId?.let { id ->
        val entry = b.backups.firstOrNull { it.id == id }
        if (entry == null) {
            // The backup vanished from the list (refresh); drop the confirmation outside composition.
            androidx.compose.runtime.LaunchedEffect(id) { confirmRestoreId = null }
        } else {
            ConfirmDialog(
                title = stringResource(R.string.backup_restore_title),
                text = stringResource(R.string.backup_restore_text, dateTime(entry.createdWallMs)),
                confirmLabel = stringResource(R.string.action_restore),
                onConfirm = { actions.onRestoreBackup(entry.id) },
                onDismiss = { confirmRestoreId = null },
            )
        }
    }
    if (confirmImport) {
        ConfirmDialog(
            title = stringResource(R.string.backup_import_title),
            text = stringResource(R.string.backup_import_text),
            confirmLabel = stringResource(R.string.backup_import_choose),
            onConfirm = actions::onImportLocal,
            onDismiss = { confirmImport = false },
        )
    }
    if (confirmDisconnect) {
        ConfirmDialog(
            title = stringResource(R.string.backup_disconnect_title),
            text = stringResource(R.string.backup_disconnect_text),
            confirmLabel = stringResource(R.string.backup_disconnect),
            onConfirm = actions::onDriveDisconnect,
            onDismiss = { confirmDisconnect = false },
        )
    }
}

/**
 * Shown on the settings root and the Backup screen while a staged restore waits: "Restart now" (or
 * "Apply anyway" when a start held it back because newer data was recorded) and "Discard restore".
 */
@Composable
internal fun PendingRestoreBanner(state: SettingsUiState, actions: SettingsActions, modifier: Modifier = Modifier) {
    val blocked = state.pendingRestore == PendingRestoreUi.BLOCKED
    NoticeCard(
        kind = if (blocked) NoticeKind.ERROR else NoticeKind.WARNING,
        title = stringResource(if (blocked) R.string.backup_blocked_title else R.string.backup_pending_title),
        body = if (blocked) {
            stringResource(R.string.backup_blocked_body, state.pendingRestoreBlockedAtMs?.let { relativeTime(it) } ?: "—")
        } else {
            stringResource(R.string.backup_pending_body)
        },
        icon = Icons.Outlined.Restore,
        modifier = modifier,
        actions = {
            TextButton(onClick = actions::onDiscardPendingRestore) { Text(stringResource(R.string.backup_pending_discard)) }
            TextButton(onClick = actions::onApplyPendingRestore) {
                Text(stringResource(if (blocked) R.string.backup_blocked_apply else R.string.backup_pending_apply))
            }
        },
    )
}

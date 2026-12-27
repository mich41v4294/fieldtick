@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.settings.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.Refresh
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.fieldtick.settings.BackupStatus
import app.fieldtick.settings.BackupUiState
import app.fieldtick.settings.R
import app.fieldtick.settings.SettingsActions
import app.fieldtick.settings.components.ConfirmDialog
import app.fieldtick.settings.components.ContentRow
import app.fieldtick.settings.components.NavRow
import app.fieldtick.settings.components.RowIcon
import app.fieldtick.settings.components.SwitchRow
import app.fieldtick.settings.components.group
import app.fieldtick.settings.logic.Fmt

/*
 * Builds made with -Pfieldtick.driveSync=true: the Backup screen's "Advanced: direct Google Drive sync (OAuth)"
 * section, its restore / disconnect confirmations, its strings (src/drive/res) and the "via Drive" label.
 * Default builds compile the inert twin in src/nodrive.
 */

/** "Last backup … · Google Drive sync". */
@Composable
internal fun driveViaLabel(): String = stringResource(R.string.backup_via_drive)

/** The collapsible "Advanced" row plus, when open, the Drive account / status / list groups. Only if a client ID is set. */
internal fun LazyListScope.driveBackupSections(
    b: BackupUiState,
    actions: SettingsActions,
    locale: java.util.Locale,
    advancedOpen: Boolean,
    onToggleAdvanced: () -> Unit,
    onRestore: (String) -> Unit,
    onDisconnect: () -> Unit,
) {
    if (!b.driveConfigured) return
    group("advanced") {
        row {
            NavRow(
                it, stringResource(R.string.backup_advanced_title), onClick = onToggleAdvanced,
                summary = stringResource(R.string.backup_advanced_summary),
                leading = { RowIcon(Icons.Outlined.CloudSync) },
                trailing = { Icon(if (advancedOpen) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, contentDescription = null) },
                showChevron = false,
            )
        }
    }
    if (advancedOpen) driveSection(b, actions, locale, b.status == BackupStatus.RUNNING, onRestore = onRestore, onDisconnect = onDisconnect)
}

/** Confirmations for restoring a backup from the Drive list and for disconnecting the account. */
@Composable
internal fun DriveBackupDialogs(
    b: BackupUiState,
    actions: SettingsActions,
    confirmRestoreId: String?,
    onDismissRestore: () -> Unit,
    confirmDisconnect: Boolean,
    onDismissDisconnect: () -> Unit,
) {
    confirmRestoreId?.let { id ->
        val entry = b.backups.firstOrNull { it.id == id }
        if (entry == null) {
            // The backup vanished from the list (refresh); drop the confirmation outside composition.
            LaunchedEffect(id) { onDismissRestore() }
        } else {
            ConfirmDialog(
                title = stringResource(R.string.backup_restore_title),
                text = stringResource(R.string.backup_restore_text, dateTime(entry.createdWallMs)),
                confirmLabel = stringResource(R.string.action_restore),
                onConfirm = { actions.onRestoreBackup(entry.id) },
                onDismiss = onDismissRestore,
            )
        }
    }
    if (confirmDisconnect) {
        ConfirmDialog(
            title = stringResource(R.string.backup_disconnect_title),
            text = stringResource(R.string.backup_disconnect_text),
            confirmLabel = stringResource(R.string.backup_disconnect),
            onConfirm = actions::onDriveDisconnect,
            onDismiss = onDismissDisconnect,
        )
    }
}

/** The OAuth Drive sync (account, status, list). */
private fun LazyListScope.driveSection(
    b: BackupUiState,
    actions: SettingsActions,
    locale: java.util.Locale,
    running: Boolean,
    onRestore: (String) -> Unit,
    onDisconnect: () -> Unit,
) {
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
                            Button(onClick = actions::onDriveConnect) { Text(stringResource(R.string.backup_connect)) }
                        }
                    },
                ) { Text(stringResource(R.string.backup_not_connected)) }
            }
        } else {
            row {
                ContentRow(
                    it,
                    leading = { RowIcon(Icons.Outlined.AccountCircle) },
                    trailing = { TextButton(onClick = onDisconnect) { Text(stringResource(R.string.backup_disconnect)) } },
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
                                Icon(Icons.Outlined.FileUpload, contentDescription = null, modifier = Modifier.size(18.dp))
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
                            TextButton(onClick = { onRestore(entry.id) }, enabled = !running) {
                                Text(stringResource(R.string.action_restore))
                            }
                        },
                        supporting = { Text(dateTime(entry.createdWallMs) + " · " + Fmt.bytes(entry.sizeBytes, locale)) },
                    ) { Text(entry.name) }
                }
            }
        }
    }
}

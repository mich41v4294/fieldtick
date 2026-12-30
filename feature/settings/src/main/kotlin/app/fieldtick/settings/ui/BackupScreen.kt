@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.settings.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOff
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.History
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.LocalGloveMode
import app.fieldtick.model.UnitFormat
import app.fieldtick.settings.BackupStatus
import app.fieldtick.settings.BackupTargetKind
import app.fieldtick.settings.BackupUiState
import app.fieldtick.settings.FolderIssue
import app.fieldtick.settings.LastBackupUi
import app.fieldtick.settings.LocalBackupTask
import app.fieldtick.settings.PendingRestoreUi
import app.fieldtick.settings.R
import app.fieldtick.settings.SettingsActions
import app.fieldtick.settings.SettingsUiState
import app.fieldtick.settings.components.ChoiceRow
import app.fieldtick.settings.components.ConfirmDialog
import app.fieldtick.settings.components.ContentRow
import app.fieldtick.settings.components.NavRow
import app.fieldtick.settings.components.NoticeButton
import app.fieldtick.settings.components.NoticeCard
import app.fieldtick.settings.components.NoticeKind
import app.fieldtick.settings.components.NoticeTextButton
import app.fieldtick.settings.components.RowIcon
import app.fieldtick.settings.components.SettingsScaffold
import app.fieldtick.settings.components.ShapeIcon
import app.fieldtick.settings.components.SwitchRow
import app.fieldtick.settings.components.block
import app.fieldtick.settings.components.group
import app.fieldtick.settings.logic.Fmt
import app.fieldtick.designsystem.FtTonalButton

/** Keep-N choices for the automatic folder backup. */
private val KeepOptions = listOf(3, 10, 30)

/** Reminder choices (days; 0 = off). */
private val ReminderOptions = listOf(0, 7, 14, 30)

/**
 * Backup without any account setup: share the ZIP (Drive, Nextcloud, e-mail …), save it with the system file
 * picker, or let FieldTick drop one into a folder automatically. The direct Google Drive sync (OAuth) is only
 * offered, under "Advanced", when the build has a client ID.
 */
@Composable
fun BackupSettingsScreen(state: SettingsUiState, actions: SettingsActions, modifier: Modifier = Modifier) {
    val b = state.backup
    val locale = currentLocale()
    var confirmRestoreId by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmImport by rememberSaveable { mutableStateOf(false) }
    var confirmDisconnect by rememberSaveable { mutableStateOf(false) }
    var confirmRemoveFolder by rememberSaveable { mutableStateOf(false) }
    var advancedOpen by rememberSaveable { mutableStateOf(b.account != null) }

    SettingsScaffold(title = stringResource(R.string.backup_title), onBack = actions::onBack, modifier = modifier) {
        val restorePending = state.pendingRestore != PendingRestoreUi.NONE
        if (restorePending) {
            block("pending_restore", topPadding = false) { PendingRestoreBanner(state, actions) }
        }
        block("hero", topPadding = restorePending) { BackupHero(b, actions) }

        // ---- automatic folder backup -------------------------------------------------------------
        b.folderIssue?.let { issue ->
            block("folder_issue") { FolderIssueCard(issue, b.folderIssueName, b.folderIssueDetail, actions) }
        }
        group("auto", header = { stringResource(R.string.backup_auto_header) }, footer = { stringResource(R.string.backup_auto_footer) }) {
            val folder = b.folder
            if (folder == null) {
                row {
                    NavRow(
                        it, stringResource(R.string.backup_folder_choose), onClick = actions::onChooseBackupFolder,
                        summary = stringResource(R.string.backup_folder_choose_summary),
                        leading = { RowIcon(Icons.Rounded.CreateNewFolder) }, showChevron = false,
                    )
                }
            } else {
                row {
                    ContentRow(
                        it,
                        leading = { RowIcon(Icons.Rounded.Folder) },
                        trailing = { FtTonalButton(onClick = actions::onChooseBackupFolder) { Text(stringResource(R.string.backup_folder_change)) } },
                        supporting = {
                            Text(
                                folder.lastRunWallMs?.let { t -> stringResource(R.string.backup_folder_last_run, relativeTime(t)) }
                                    ?: stringResource(R.string.backup_folder_not_run),
                            )
                        },
                    ) { Text(folder.folderName, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
                row {
                    SwitchRow(
                        it, stringResource(R.string.backup_folder_daily), folder.daily,
                        { v -> actions.onFolderBackupChange(folder.copy(daily = v)) },
                        leading = { RowIcon(Icons.Rounded.Schedule) },
                    )
                }
                row {
                    SwitchRow(
                        it, stringResource(R.string.backup_folder_after_session), folder.afterSession,
                        { v -> actions.onFolderBackupChange(folder.copy(afterSession = v)) },
                        summary = stringResource(R.string.backup_folder_after_session_summary),
                        leading = { RowIcon(Icons.Rounded.History) },
                    )
                }
                row {
                    SwitchRow(
                        it, stringResource(R.string.backup_folder_charging), folder.chargingOnly,
                        { v -> actions.onFolderBackupChange(folder.copy(chargingOnly = v)) },
                        leading = { RowIcon(Icons.Rounded.BatteryChargingFull) },
                    )
                }
                row {
                    ChoiceRow(
                        it, stringResource(R.string.backup_folder_keep),
                        options = (KeepOptions + folder.keep).distinct().sorted(), selected = folder.keep,
                        onSelect = { k -> actions.onFolderBackupChange(folder.copy(keep = k)) },
                        label = { k -> k.toString() },
                        summary = stringResource(R.string.backup_folder_keep_summary),
                    )
                }
                row {
                    NavRow(
                        it, stringResource(R.string.backup_folder_now), onClick = actions::onFolderBackupNow,
                        leading = { RowIcon(Icons.Rounded.PlayArrow) }, showChevron = false,
                    )
                }
                row {
                    NavRow(
                        it, stringResource(R.string.backup_folder_remove), onClick = { confirmRemoveFolder = true },
                        summary = stringResource(R.string.backup_folder_remove_summary),
                        leading = { RowIcon(Icons.Rounded.FolderOff) }, showChevron = false,
                    )
                }
            }
        }

        group("remind", header = { stringResource(R.string.backup_reminder_header) }) {
            row {
                ChoiceRow(
                    it, stringResource(R.string.backup_reminder_title),
                    options = (ReminderOptions + b.reminderAfterDays).distinct().sorted(), selected = b.reminderAfterDays,
                    onSelect = actions::onBackupReminderChange,
                    label = { d -> if (d == 0) stringResource(R.string.backup_reminder_off) else pluralStringResource(R.plurals.backup_reminder_days, d, d) },
                    summary = stringResource(R.string.backup_reminder_summary),
                    leading = { RowIcon(Icons.Rounded.NotificationsActive) },
                )
            }
        }

        group("restore", header = { stringResource(R.string.backup_restore_header) }, footer = { stringResource(R.string.backup_restore_footer) }) {
            row {
                NavRow(
                    it, stringResource(R.string.backup_import), onClick = { confirmImport = true },
                    summary = stringResource(R.string.backup_import_summary),
                    leading = { RowIcon(Icons.Rounded.Restore) }, enabled = !b.localBusy, showChevron = false,
                )
            }
            row {
                NavRow(
                    it, stringResource(R.string.backup_app_settings_export), onClick = actions::onExportAppSettings,
                    summary = stringResource(R.string.backup_app_settings_export_summary),
                    leading = { RowIcon(Icons.Rounded.SaveAlt) }, showChevron = false,
                )
            }
            row {
                NavRow(
                    it, stringResource(R.string.backup_app_settings_import), onClick = actions::onImportAppSettings,
                    summary = stringResource(R.string.backup_app_settings_import_summary),
                    leading = { RowIcon(Icons.Rounded.FileUpload) }, showChevron = false,
                )
            }
        }

        // ---- advanced: direct Google Drive sync (OAuth): only in builds made with -Pfieldtick.driveSync=true ----
        driveBackupSections(
            b, actions, locale, advancedOpen, onToggleAdvanced = { advancedOpen = !advancedOpen },
            onRestore = { confirmRestoreId = it }, onDisconnect = { confirmDisconnect = true },
        )
    }

    DriveBackupDialogs(
        b, actions,
        confirmRestoreId = confirmRestoreId, onDismissRestore = { confirmRestoreId = null },
        confirmDisconnect = confirmDisconnect, onDismissDisconnect = { confirmDisconnect = false },
    )
    if (confirmImport) {
        ConfirmDialog(
            title = stringResource(R.string.backup_import_title),
            text = stringResource(R.string.backup_import_text),
            confirmLabel = stringResource(R.string.backup_import_choose),
            onConfirm = actions::onImportLocal,
            onDismiss = { confirmImport = false },
        )
    }
    if (confirmRemoveFolder) {
        ConfirmDialog(
            title = stringResource(R.string.backup_folder_remove_title),
            text = stringResource(R.string.backup_folder_remove_summary),
            confirmLabel = stringResource(R.string.backup_folder_remove_confirm),
            onConfirm = actions::onRemoveBackupFolder,
            onDismiss = { confirmRemoveFolder = false },
        )
    }
}

/** Status of the last backup plus the two big actions (share, save) — or the running task with Cancel. */
@Composable
private fun BackupHero(b: BackupUiState, actions: SettingsActions) {
    val cs = MaterialTheme.colorScheme
    val due = b.reminderDays != null
    val glove = LocalGloveMode.current
    val buttonHeight = if (glove) 64.dp else 56.dp
    Card(
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(
            containerColor = if (due) cs.tertiaryContainer else cs.surfaceContainerLowest,
            contentColor = if (due) cs.onTertiaryContainer else cs.onSurface,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ShapeIcon(
                    Icons.Rounded.Backup, MaterialShapes.Cookie4Sided.toShape(),
                    container = if (due) cs.tertiary else cs.primaryContainer,
                    content = if (due) cs.onTertiary else cs.onPrimaryContainer,
                )
                Spacer(Modifier.size(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(lastBackupTitle(b), style = MaterialTheme.typography.titleLarge)
                    lastBackupDetail(b.last)?.let { d ->
                        Text(d, style = MaterialTheme.typography.bodyMedium, color = if (due) cs.onTertiaryContainer else cs.onSurfaceVariant)
                    }
                }
            }
            if (due) {
                Spacer(Modifier.size(12.dp))
                Text(stringResource(R.string.backup_reminder_body), style = MaterialTheme.typography.bodyMedium)
            }
            Spacer(Modifier.size(20.dp))
            val progress = b.progress
            if (progress != null) {
                Text(progressLabel(progress.task, progress.progress), style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.size(12.dp))
                val p = progress.progress
                if (p == null) LinearWavyProgressIndicator(Modifier.fillMaxWidth())
                else LinearWavyProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.size(16.dp))
                OutlinedButton(
                    onClick = actions::onCancelBackupTask,
                    modifier = Modifier.fillMaxWidth().heightIn(min = buttonHeight),
                ) { Text(stringResource(R.string.action_cancel)) }
            } else {
                Button(
                    onClick = actions::onShareBackup,
                    modifier = Modifier.fillMaxWidth().heightIn(min = buttonHeight),
                    shapes = ButtonDefaults.shapes(),
                ) {
                    ButtonLabel(Icons.Rounded.Share, stringResource(R.string.backup_share))
                }
                Spacer(Modifier.size(8.dp))
                FilledTonalButton(
                    onClick = actions::onExportLocal,
                    modifier = Modifier.fillMaxWidth().heightIn(min = buttonHeight),
                    shapes = ButtonDefaults.shapes(),
                ) {
                    ButtonLabel(Icons.Rounded.SaveAlt, stringResource(R.string.backup_save))
                }
            }
            Spacer(Modifier.size(12.dp))
            Text(
                stringResource(R.string.backup_share_hint),
                style = MaterialTheme.typography.bodySmall,
                color = if (due) cs.onTertiaryContainer else cs.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ButtonLabel(icon: ImageVector, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
        Spacer(Modifier.size(ButtonDefaults.IconSpacing))
        Text(text, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun FolderIssueCard(issue: FolderIssue, name: String?, detail: String?, actions: SettingsActions) {
    val (kind, title, body) = when (issue) {
        FolderIssue.UNSUPPORTED -> Triple(
            NoticeKind.WARNING,
            name?.let { stringResource(R.string.backup_folder_unsupported_title_named, it) } ?: stringResource(R.string.backup_folder_unsupported_title),
            stringResource(R.string.backup_folder_unsupported_body),
        )
        FolderIssue.ACCESS_LOST -> Triple(NoticeKind.ERROR, stringResource(R.string.backup_folder_lost_title), stringResource(R.string.backup_folder_lost_body))
        FolderIssue.FAILED -> Triple(
            NoticeKind.ERROR,
            stringResource(R.string.backup_folder_failed_title),
            detail?.let { stringResource(R.string.backup_folder_failed_body, it) } ?: stringResource(R.string.backup_folder_failed_body_generic),
        )
    }
    NoticeCard(
        kind = kind, title = title, body = body,
        actions = {
            NoticeButton(onClick = actions::onChooseBackupFolder) { Text(stringResource(R.string.backup_folder_choose_other)) }
        },
    )
}

@Composable
private fun lastBackupTitle(b: BackupUiState): String {
    val last = b.last ?: return stringResource(R.string.backup_never)
    val days = b.reminderDays
    return if (days != null && days >= 1) pluralStringResource(R.plurals.backup_last_days, days, days)
    else stringResource(R.string.backup_last, relativeTime(last.wallMs))
}

@Composable
private fun lastBackupDetail(last: LastBackupUi?): String? {
    if (last == null) return stringResource(R.string.backup_never_detail)
    val locale = currentLocale()
    val where = when (last.kind) {
        BackupTargetKind.SHARE -> last.label?.let { stringResource(R.string.backup_via_share_named, it) } ?: stringResource(R.string.backup_via_share)
        BackupTargetKind.FILE -> last.label?.let { stringResource(R.string.backup_via_file_named, it) } ?: stringResource(R.string.backup_via_file)
        BackupTargetKind.FOLDER -> last.label?.let { stringResource(R.string.backup_via_folder_named, it) } ?: stringResource(R.string.backup_via_folder)
        BackupTargetKind.DRIVE -> driveViaLabel()
    }
    return listOfNotNull(last.sizeBytes?.let { Fmt.bytes(it, locale) }, where).joinToString(" · ")
}

@Composable
private fun progressLabel(task: LocalBackupTask, progress: Float?): String = when {
    progress == null && task == LocalBackupTask.RESTORE -> stringResource(R.string.backup_progress_checking)
    progress == null -> stringResource(R.string.backup_progress_preparing)
    task == LocalBackupTask.RESTORE -> stringResource(R.string.backup_progress_reading, Fmt.percent((progress * 100).toInt()))
    else -> stringResource(R.string.backup_progress_saving, Fmt.percent((progress * 100).toInt()))
}

/** Root-list summary of the backup row. */
@Composable
internal fun backupRowSummary(b: BackupUiState): String = when {
    b.progress != null -> stringResource(R.string.backup_running)
    b.status == BackupStatus.RUNNING && b.account != null -> stringResource(R.string.backup_running)
    b.reminderDays != null && b.last != null && b.reminderDays >= 1 -> pluralStringResource(R.plurals.backup_last_days, b.reminderDays, b.reminderDays)
    b.last != null -> stringResource(R.string.backup_last, relativeTime(b.last.wallMs))
    else -> stringResource(R.string.backup_never)
}

/** Root-list reminder card ("Last backup 9 days ago — Back up now"). */
@Composable
internal fun BackupReminderCard(b: BackupUiState, onOpen: () -> Unit) {
    val days = b.reminderDays ?: return
    NoticeCard(
        kind = NoticeKind.WARNING,
        title = if (days >= 1 && b.last != null) pluralStringResource(R.plurals.backup_last_days, days, days) else stringResource(R.string.backup_never),
        body = stringResource(R.string.backup_reminder_body),
        icon = Icons.Rounded.Backup,
        actions = { NoticeButton(onClick = onOpen) { Text(stringResource(R.string.backup_now)) } },
    )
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
            stringResource(R.string.backup_blocked_body, state.pendingRestoreBlockedAtMs?.let { relativeTime(it) } ?: UnitFormat.DASH)
        } else {
            stringResource(R.string.backup_pending_body)
        },
        icon = Icons.Rounded.Restore,
        modifier = modifier,
        actions = {
            NoticeTextButton(onClick = actions::onDiscardPendingRestore) { Text(stringResource(R.string.backup_pending_discard)) }
            NoticeButton(onClick = actions::onApplyPendingRestore) {
                Text(stringResource(if (blocked) R.string.backup_blocked_apply else R.string.backup_pending_apply))
            }
        },
    )
}

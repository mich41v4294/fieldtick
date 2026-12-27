package app.fieldtick.settings.ui

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.fieldtick.settings.BackupUiState
import app.fieldtick.settings.R
import app.fieldtick.settings.SettingsActions

/*
 * Default builds: no direct Google Drive sync, so the Backup screen has no Drive section, dialogs or strings.
 * Backups use the share sheet, the file picker or the automatic folder. Twin of the src/drive source set
 * (builds made with -Pfieldtick.driveSync=true).
 */

/** Never reached (nothing records a Drive backup in these builds); a restored legacy record reads as a share. */
@Composable
internal fun driveViaLabel(): String = stringResource(R.string.backup_via_share)

@Suppress("UNUSED_PARAMETER")
internal fun LazyListScope.driveBackupSections(
    b: BackupUiState,
    actions: SettingsActions,
    locale: java.util.Locale,
    advancedOpen: Boolean,
    onToggleAdvanced: () -> Unit,
    onRestore: (String) -> Unit,
    onDisconnect: () -> Unit,
) = Unit

@Composable
@Suppress("UNUSED_PARAMETER")
internal fun DriveBackupDialogs(
    b: BackupUiState,
    actions: SettingsActions,
    confirmRestoreId: String?,
    onDismissRestore: () -> Unit,
    confirmDisconnect: Boolean,
    onDismissDisconnect: () -> Unit,
) = Unit

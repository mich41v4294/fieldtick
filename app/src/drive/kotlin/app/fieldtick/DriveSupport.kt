package app.fieldtick

import android.content.Context
import app.fieldtick.drive.DriveBackup
import app.fieldtick.drive.DriveBackupManager
import app.fieldtick.drive.DriveClientConfig
import app.fieldtick.drive.DriveConfig

/**
 * Builds made with `-Pfieldtick.driveSync=true`: the optional direct Google Drive sync (AppAuth OAuth +
 * Drive REST, module `:core:drive`). Twin of `src/nodrive/.../DriveSupport.kt`, which default builds compile.
 */
internal object DriveSupport {
    const val AVAILABLE: Boolean = true

    /** Registers the Drive transport with the data layer and re-applies the periodic schedule. */
    fun install(context: Context) {
        DriveBackupManager.install(context)
    }

    fun backup(context: Context): DriveBackup = DriveBackupManager.get(context)

    /** Snackbar texts of the Drive backup flow; their strings live in `src/drive/res`, so default builds carry none. */
    object Msg {
        val NOT_CONFIGURED: Int = R.string.ft_settings_msg_drive_not_configured
        val LOADING: Int = R.string.ft_settings_msg_drive_loading
        val CONNECTED: Int = R.string.ft_settings_msg_drive_connected
        val CANCELLED: Int = R.string.ft_settings_msg_drive_cancelled
        val CONNECT_FAILED: Int = R.string.ft_settings_msg_drive_connect_failed
        val DISCONNECTED: Int = R.string.ft_settings_msg_drive_disconnected
    }

    /** True when this build carries a valid Google OAuth client ID. */
    fun clientConfigured(context: Context): Boolean = runCatching {
        DriveClientConfig.parse(DriveConfig.clientIdFromResources(context)) is DriveClientConfig.ParseResult.Valid
    }.getOrDefault(false)
}

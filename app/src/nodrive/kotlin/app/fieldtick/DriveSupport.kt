package app.fieldtick

import android.content.Context
import app.fieldtick.drive.DriveBackup

/**
 * Default builds: no Google Drive sync (no OAuth, no Drive client, no AppAuth). Backups go through the
 * Android share sheet, the file picker or the automatic folder backup. Twin of `src/drive/.../DriveSupport.kt`
 * for builds made with `-Pfieldtick.driveSync=true`.
 */
internal object DriveSupport {
    const val AVAILABLE: Boolean = false

    @Suppress("UNUSED_PARAMETER")
    fun install(context: Context) = Unit

    @Suppress("UNUSED_PARAMETER")
    fun backup(context: Context): DriveBackup? = null

    /** No Drive flow in this build, so no Drive texts: the ids are never used (the Drive code paths are unreachable). */
    object Msg {
        const val NOT_CONFIGURED: Int = 0
        const val LOADING: Int = 0
        const val CONNECTED: Int = 0
        const val CANCELLED: Int = 0
        const val CONNECT_FAILED: Int = 0
        const val DISCONNECTED: Int = 0
    }

    @Suppress("UNUSED_PARAMETER")
    fun clientConfigured(context: Context): Boolean = false
}

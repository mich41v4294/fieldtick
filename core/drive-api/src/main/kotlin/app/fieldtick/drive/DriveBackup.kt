package app.fieldtick.drive

import android.content.Intent
import app.fieldtick.data.backup.BackupManager
import app.fieldtick.data.backup.BackupManifest
import app.fieldtick.data.backup.RemoteBackup
import kotlinx.coroutines.flow.StateFlow

/** Detailed state of the Google Drive backup, for Settings → Backup. */
sealed interface DriveBackupState {
    /** The build has no (valid) OAuth client id. [reason] is shown to the user. */
    data class NotConfigured(val reason: String) : DriveBackupState

    /** Configured but no Google account connected. [reason] explains why (e.g. token expired), or null. */
    data class SignedOut(val reason: String? = null) : DriveBackupState

    /** Sign-in in progress (browser open / exchanging the code). */
    data object Connecting : DriveBackupState

    /** Connected and not working. [lastBackupAt] / [lastBackupSize] are null if no backup was made yet. */
    data class Idle(
        val lastBackupAt: Long?,
        val lastBackupSize: Long?,
        val accountEmail: String?,
    ) : DriveBackupState

    /** A backup / restore is running. [progress] is 0..1, or null while preparing. */
    data class Running(val phase: Phase, val progress: Float?) : DriveBackupState

    data class Error(val message: String, val retryable: Boolean, val accountEmail: String? = null) : DriveBackupState

    enum class Phase { PREPARING, UPLOADING, DOWNLOADING, RESTORING, CLEANING_UP }
}

/** A backup on Drive with the metadata FieldTick stores as appProperties. */
data class DriveBackupInfo(
    val id: String,
    val name: String,
    val sizeBytes: Long,
    val createdAt: Long,
    val md5: String?,
    val deviceModel: String?,
    val appVersion: String?,
    /** Database schema version of the archive (BackupManifest.dbVersion). */
    val schema: Int?,
    val sessions: Int?,
    val finds: Int?,
) {
    fun toRemoteBackup(): RemoteBackup = RemoteBackup(id = id, name = name, createdAt = createdAt, sizeBytes = sizeBytes)
}

/** Periodic backup schedule (persisted by the module). */
data class DriveSchedule(
    val periodicEnabled: Boolean = true,
    val intervalHours: Long = 24,
    val requireUnmetered: Boolean = true,
    val requireCharging: Boolean = true,
    /** Enqueue a one-off backup when a recording session ends. */
    val backupAfterSession: Boolean = false,
    /** How many FieldTick backups to keep on Drive (older ones are deleted after a successful upload). */
    val keepCount: Int = 10,
)

/**
 * The Google Drive [BackupManager], plus the Drive-specific controls Settings needs.
 *
 * [BackupManager.state] is derived from [driveState]:
 * | DriveBackupState | BackupState |
 * |---|---|
 * | NotConfigured, SignedOut | NotConfigured |
 * | Connecting | Running(null) |
 * | Idle(last = null) | Idle |
 * | Idle(last ≠ null) | LastSuccess(at, size) |
 * | Running(p) | Running(p) |
 * | Error(msg) | Failed(msg) |
 */
interface DriveBackup : BackupManager {
    companion object {
        /**
         * The id of the backup notification channel. The app's channel registry (`NotificationChannels.BACKUP`) and the
         * worker's foreground notification both use this one constant; the id is the user's channel settings, never change it.
         */
        const val NOTIFICATION_CHANNEL_ID = "fieldtick_drive_backup"
    }

    val driveState: StateFlow<DriveBackupState>
    val schedule: StateFlow<DriveSchedule>

    /**
     * Intent that opens Google sign-in in a Custom Tab. Launch it with
     * `ActivityResultContracts.StartActivityForResult()` and pass the result to [handleSignInResult].
     * Throws IllegalStateException if Drive is not configured.
     */
    fun createSignInIntent(): Intent

    /** Completes the sign-in (code exchange). [data] is the activity result's data (null = cancelled). */
    suspend fun handleSignInResult(data: Intent?): Result<Unit>

    /** Revokes the grant at Google (best effort) and deletes the stored tokens. Backups on Drive stay. */
    suspend fun disconnect()

    /** All FieldTick backups on Drive, newest first, with appProperties. */
    suspend fun listDetailed(): Result<List<DriveBackupInfo>>

    suspend fun delete(backupId: String): Result<Unit>

    /** Downloads and stages [backupId] for restore on next start (see BackupSource.stageRestore). */
    suspend fun restore(backupId: String): Result<BackupManifest>

    /** Enqueues a one-off backup on WorkManager (any network, foreground notification). */
    fun scheduleBackupNow()

    /** Call when a recording session ends; enqueues a backup if [DriveSchedule.backupAfterSession]. */
    fun onSessionEnded()

    fun updateSchedule(schedule: DriveSchedule)

    /** Cancels a running/queued backup. */
    fun cancelRunning()
}

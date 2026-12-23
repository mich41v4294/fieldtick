package app.fieldtick.data.backup

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** State of the (remote) backup integration, for the settings screen. */
sealed interface BackupState {
    data object NotConfigured : BackupState
    data object Idle : BackupState
    data class Running(val progress: Float?) : BackupState
    data class LastSuccess(val atMs: Long, val sizeBytes: Long) : BackupState
    data class Failed(val message: String) : BackupState
}

/** A backup stored remotely (e.g. Google Drive appDataFolder / drive.file). */
data class RemoteBackup(val id: String, val name: String, val createdAt: Long, val sizeBytes: Long)

/**
 * Remote backup transport. The Google Drive implementation (Drive REST + AppAuth + WorkManager,
 * scope `drive.file`) will be added later; it should use [BackupSource.createBackup] to produce the
 * archive and [BackupSource.stageRestore] to restore one.
 */
interface BackupManager {
    val state: StateFlow<BackupState>
    val isAvailable: Boolean

    /** Creates a backup and uploads it. */
    suspend fun backupNow(): Result<RemoteBackup>

    suspend fun listBackups(): Result<List<RemoteBackup>>

    /** Downloads [backup] and stages it for restore on next start. */
    suspend fun restore(backup: RemoteBackup): Result<BackupManifest>
}

/** Placeholder until the Drive integration exists. */
class NoopBackupManager : BackupManager {
    private val _state = MutableStateFlow<BackupState>(BackupState.NotConfigured)
    override val state: StateFlow<BackupState> = _state.asStateFlow()
    override val isAvailable: Boolean = false
    private fun <T> unavailable(): Result<T> = Result.failure(UnsupportedOperationException("Remote backup is not configured"))
    override suspend fun backupNow(): Result<RemoteBackup> = unavailable()
    override suspend fun listBackups(): Result<List<RemoteBackup>> = unavailable()
    override suspend fun restore(backup: RemoteBackup): Result<BackupManifest> = unavailable()
}

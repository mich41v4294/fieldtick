package app.fieldtick.ui.settings

import android.content.Intent
import android.net.Uri
import app.fieldtick.audio.AnnouncerState
import app.fieldtick.audio.AudioAlert
import app.fieldtick.audio.TtsEngineInfo
import app.fieldtick.audio.TtsInventory
import app.fieldtick.backup.FolderBackupConfig
import app.fieldtick.backup.FolderCheck
import app.fieldtick.backup.ShareableBackup
import app.fieldtick.data.backup.BackupManifest
import app.fieldtick.data.backup.BackupState
import app.fieldtick.data.backup.RemoteBackup
import app.fieldtick.drive.DriveBackup
import app.fieldtick.drive.DriveBackupInfo
import app.fieldtick.drive.DriveBackupState
import app.fieldtick.drive.DriveSchedule
import app.fieldtick.model.SoundMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale

val TestManifest = BackupManifest(format = 1, createdAt = 0, dbVersion = 1, sessions = 3, finds = 7, rockMeasurements = 0, spectra = 0, photos = 0)

class FakeDrive(initial: DriveBackupState = DriveBackupState.SignedOut()) : DriveBackup {
    override val driveState = MutableStateFlow(initial)
    override val schedule = MutableStateFlow(DriveSchedule())
    override val state: StateFlow<BackupState> = MutableStateFlow(BackupState.Idle)
    override val isAvailable: Boolean = true
    var list: Result<List<DriveBackupInfo>> = Result.success(emptyList())
    var listCalls = 0
    var backupNowCalls = 0
    val restored = mutableListOf<String>()
    var restoreResult: Result<BackupManifest> = Result.success(TestManifest)
    var disconnected = 0
    var signInResult: Result<Unit> = Result.success(Unit)
    var configured = true

    override fun createSignInIntent(): Intent = if (configured) Intent("test.SIGN_IN") else throw IllegalStateException("not configured")
    override suspend fun handleSignInResult(data: Intent?): Result<Unit> = signInResult
    override suspend fun disconnect() { disconnected++; driveState.value = DriveBackupState.SignedOut() }
    override suspend fun listDetailed(): Result<List<DriveBackupInfo>> { listCalls++; return list }
    override suspend fun delete(backupId: String): Result<Unit> = Result.success(Unit)
    override suspend fun restore(backupId: String): Result<BackupManifest> { restored += backupId; return restoreResult }
    override fun scheduleBackupNow() { backupNowCalls++ }
    override fun onSessionEnded() {}
    override fun updateSchedule(schedule: DriveSchedule) { this.schedule.value = schedule }
    override fun cancelRunning() {}
    override suspend fun backupNow(): Result<RemoteBackup> = Result.failure(UnsupportedOperationException())
    override suspend fun listBackups(): Result<List<RemoteBackup>> = Result.success(emptyList())
    override suspend fun restore(backup: RemoteBackup): Result<BackupManifest> = restore(backup.id)
}

class FakeTts : TtsPort {
    override val state = MutableStateFlow(AnnouncerState())
    var engineList = listOf(TtsEngineInfo("org.grapheneos.tts", "GrapheneOS Speech", isDefault = true))
    var voices: Set<Locale> = setOf(Locale.US)
    var inventoryResult: TtsInventory? = null
    var engineQueries = 0
    var languageRefreshes = 0
    var inventoryQueries = 0
    override fun engines(): List<TtsEngineInfo> { engineQueries++; return if (state.value.ready) engineList else emptyList() }
    override fun availableLanguages(): Set<Locale> = if (state.value.ready) voices else emptySet()
    override fun refreshLanguage() { languageRefreshes++ }
    override suspend fun inventory(): TtsInventory? { inventoryQueries++; return inventoryResult }
}

class FakeAudition : AuditionPort {
    val played = mutableListOf<SoundMode>()
    var samples = 0
    val alerts = mutableListOf<AudioAlert>()
    var cancels = 0
    var pauses = 0
    var resumes = 0

    /** Mirrors [AndroidAudioPort.auditionMode]: the test sets it to null when the preview ends. */
    override val playingMode = MutableStateFlow<SoundMode?>(null)
    override fun playSoundMode(mode: SoundMode) {
        played += mode
        playingMode.value = mode
    }
    override fun speakSample() { samples++ }
    override fun playAlert(alert: AudioAlert) { alerts += alert }
    override fun pause() { pauses++ }
    override fun resume() { resumes++ }
    override fun cancel() { cancels++ }
}

class FakeLocalBackup : LocalBackupPort {
    val exported = mutableListOf<Uri>()
    val staged = mutableListOf<Uri>()
    var failure: Exception? = null
    var shares = 0
    /** When set, share/save suspend here until completed (lets tests observe progress and cancel). */
    var gate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
    var folderCheck: FolderCheck = FolderCheck.Ok("Backups")
    val released = mutableListOf<Uri>()
    val schedules = mutableListOf<FolderBackupConfig>()
    var runNowCalls = 0

    override suspend fun exportTo(uri: Uri, onProgress: (Float?) -> Unit): BackupManifest {
        failure?.let { throw it }
        onProgress(0.5f)
        gate?.await()
        exported += uri
        return TestManifest
    }

    override suspend fun stageFrom(uri: Uri, onProgress: (Float?) -> Unit): BackupManifest {
        failure?.let { throw it }
        staged += uri
        return TestManifest
    }

    override suspend fun prepareShare(): ShareableBackup {
        failure?.let { throw it }
        gate?.await()
        shares++
        return ShareableBackup(java.io.File("FieldTick-backup-2026-12-23_1405-v0.1.0.zip"), 1234, TestManifest)
    }

    override suspend fun checkFolder(tree: Uri): FolderCheck = folderCheck
    override fun releaseFolder(tree: Uri) { released += tree }
    override fun applyFolderSchedule(config: FolderBackupConfig) { schedules += config }
    override fun runFolderBackupNow() { runNowCalls++ }
}

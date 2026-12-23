package app.fieldtick.drive

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import app.fieldtick.data.FieldTickData
import app.fieldtick.data.backup.BackupArchive
import app.fieldtick.data.backup.BackupManifest
import app.fieldtick.data.backup.BackupState
import app.fieldtick.data.backup.RemoteBackup
import app.fieldtick.drive.api.DriveApi
import app.fieldtick.drive.api.DriveApiException
import app.fieldtick.drive.api.DriveFile
import app.fieldtick.drive.auth.AesGcmCipher
import app.fieldtick.drive.auth.AndroidKeystoreKeyProvider
import app.fieldtick.drive.auth.AuthStateStore
import app.fieldtick.drive.auth.DriveAuth
import app.fieldtick.drive.auth.DriveAuthException
import app.fieldtick.drive.auth.GoogleAuth
import app.fieldtick.drive.work.BackupScheduler
import app.fieldtick.drive.work.WorkManagerBackupScheduler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** Produces and stages backup archives (production: [app.fieldtick.data.backup.BackupSource]). */
interface ArchiveSource {
    suspend fun createArchive(dir: File): BackupArchive
    suspend fun stageRestore(zip: File): BackupManifest

    /**
     * True if the local data (database, photos) may have changed after [wallMs] — an archive snapshotted
     * then would be stale. Unknown → true.
     */
    suspend fun dataChangedSince(wallMs: Long): Boolean = true
}

/** Thrown by [DriveBackupManager] operations; [retryable] = may succeed later without user action. */
class DriveBackupException(
    message: String,
    val retryable: Boolean,
    cause: Throwable? = null,
    /** The user cancelled the operation ([DriveBackup.cancelRunning]). */
    val cancelled: Boolean = false,
) : Exception(message, cause)

/**
 * Google Drive implementation of [app.fieldtick.data.backup.BackupManager].
 *
 * Get the process singleton with [get] (or [install], which also assigns `FieldTickData.backupManager`).
 * All network work happens in the calling coroutine; [DriveBackupWorker][app.fieldtick.drive.work.DriveBackupWorker]
 * calls [runBackup] for scheduled runs. A single mutex keeps backups/restores from overlapping.
 */
class DriveBackupManager internal constructor(
    private val configResult: DriveClientConfig.ParseResult,
    private val auth: DriveAuth?,
    private val api: DriveApi?,
    private val archives: ArchiveSource,
    private val prefs: DrivePrefs,
    private val scheduler: BackupScheduler,
    private val workDir: File,
    private val appProperties: () -> Map<String, String>,
    /**
     * Random id of this installation (kept in noBackupFilesDir, so a device transfer doesn't clone it). Each
     * upload carries it, and pruning only deletes this installation's backups — two phones on one account
     * never delete each other's.
     */
    private val installId: () -> String,
    private val clock: () -> Long = System::currentTimeMillis,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) : DriveBackup {

    private val mutex = Mutex()

    private val drive: DriveApi get() = api ?: throw notConfigured()

    private val _driveState = MutableStateFlow(restingState())
    override val driveState: StateFlow<DriveBackupState> = _driveState.asStateFlow()

    private val _schedule = MutableStateFlow(prefs.schedule)
    override val schedule: StateFlow<DriveSchedule> = _schedule.asStateFlow()

    override val state: StateFlow<BackupState> =
        _driveState.map(::toBackupState).stateIn(scope, SharingStarted.Eagerly, toBackupState(_driveState.value))

    /** True if the build has a valid OAuth client id. */
    val isConfigured: Boolean get() = configResult is DriveClientConfig.ParseResult.Valid && auth != null && api != null

    val isSignedIn: Boolean get() = isConfigured && auth!!.isSignedIn

    /**
     * True when this build can do Drive backups (valid client id), even if no account is connected yet,
     * so generic UI shows the backup section; [state] then reports why a backup can't run.
     */
    override val isAvailable: Boolean get() = isConfigured

    /** Re-applies the periodic schedule (idempotent). Called on start-up so app updates keep it. */
    fun ensureScheduled() {
        if (isSignedIn) runCatching { scheduler.applyPeriodic(prefs.schedule) }.onFailure { Log.w(TAG, "Scheduling failed", it) }
    }

    // ------------------------------------------------------------------ account

    override fun createSignInIntent(): Intent {
        check(isConfigured) { (configResult as? DriveClientConfig.ParseResult.Invalid)?.reason ?: "Drive backup is not configured" }
        return auth!!.createSignInIntent()
    }

    override suspend fun handleSignInResult(data: Intent?): Result<Unit> {
        if (!isConfigured) return Result.failure(notConfigured())
        _driveState.value = DriveBackupState.Connecting
        return try {
            val email = auth!!.completeSignIn(data)
            prefs.clearAccount()
            prefs.accountEmail = email
            ensureScheduled()
            _driveState.value = restingState()
            Result.success(Unit)
        } catch (e: CancellationException) {
            _driveState.value = restingState()
            throw e
        } catch (e: Exception) {
            val msg = (e as? DriveAuthException)?.message ?: "Google sign-in failed: ${e.message}"
            _driveState.value = if (auth!!.isSignedIn) restingState() else DriveBackupState.SignedOut(msg)
            Result.failure(DriveBackupException(msg, retryable = (e as? DriveAuthException)?.retryable == true, cause = e))
        }
    }

    override suspend fun disconnect() {
        if (!isConfigured) return
        try { scheduler.cancelAll() } catch (e: Exception) { Log.w(TAG, "Cancelling scheduled backups failed", e) }
        activeJob?.cancel()
        auth!!.signOut()
        withContext(Dispatchers.IO) { discardPendingFiles() }
        prefs.clearAccount()
        _driveState.value = DriveBackupState.SignedOut(null)
    }

    // ------------------------------------------------------------------ backup

    override suspend fun backupNow(): Result<RemoteBackup> = runBackup(skipIfBusy = false, freshSince = clock()).map { it!!.toRemoteBackup() }

    /**
     * Creates an archive, uploads it to "FieldTick Backups", verifies the checksum and prunes old backups.
     * With [skipIfBusy], returns `Result.success(null)` immediately if another backup/restore is running.
     *
     * An interrupted upload is resumed instead of building a new archive — unless [freshSince] is set ("Backup
     * now", after a session: the request time), the archive was snapshotted before that, and the data changed
     * after the snapshot: then the stale upload is dropped and a fresh archive is made, so the backup the user
     * asked for contains the latest session. An archive made after the request is always resumed (retries
     * during a recording don't restart from 0). A resume also needs the upload's folder to still be the live
     * (not trashed) backup folder.
     */
    suspend fun runBackup(skipIfBusy: Boolean, freshSince: Long? = null): Result<DriveBackupInfo?> {
        val failure = precondition()
        if (failure != null) return Result.failure(failure)
        if (skipIfBusy) {
            if (!mutex.tryLock()) return Result.success(null)
        } else {
            mutex.lock()
        }
        var file: File? = null
        var keepForResume = false
        try {
            _driveState.value = DriveBackupState.Running(DriveBackupState.Phase.PREPARING, null)
            return userCancellable {
                // Resolved first: a pending upload is only resumed into the live (not trashed) folder it targeted.
                val folder = folderId()
                val resumable = resumablePending()?.takeIf { p ->
                    when {
                        p.folderId == null || p.folderId != folder -> {
                            Log.i(TAG, "Dropping interrupted upload: its folder is gone or trashed")
                            false
                        }
                        freshSince != null && snapshotAt(p) < freshSince && changedSinceSnapshot(p) -> {
                            Log.i(TAG, "Dropping interrupted upload: data changed since its snapshot")
                            false
                        }
                        else -> true
                    }
                }
                val md5: String
                val props: Map<String, String>
                val sessionUrl: String?
                if (resumable != null) {
                    file = File(resumable.path)
                    md5 = resumable.md5
                    props = decodeProps(resumable.propsJson)
                    sessionUrl = resumable.sessionUrl
                    keepForResume = true // may be interrupted again: keep it for yet another run
                    Log.i(TAG, "Resuming interrupted upload of ${file!!.name}")
                } else {
                    discardPending()
                    val archive = archives.createArchive(workDir)
                    file = archive.file
                    md5 = withContext(Dispatchers.IO) { md5Hex(archive.file) }
                    props = buildMap {
                        putAll(appProperties())
                        put(PROP_MARKER, "1")
                        put(PROP_SCHEMA, archive.manifest.dbVersion.toString())
                        put(PROP_FORMAT, archive.manifest.format.toString())
                        put(PROP_CREATED, archive.manifest.createdAt.toString())
                        put(PROP_SESSIONS, archive.manifest.sessions.toString())
                        put(PROP_FINDS, archive.manifest.finds.toString())
                        put(PROP_INSTALL, installId())
                    }.mapValues { (k, v) -> fitProperty(k, v) }
                    sessionUrl = null
                }
                val upload: File = file
                _driveState.value = DriveBackupState.Running(DriveBackupState.Phase.UPLOADING, 0f)
                var lastReported = -1f
                val uploaded = try {
                    drive.uploadResumable(
                        upload, upload.name, folder, props,
                        resumeSessionUrl = sessionUrl,
                        onSession = { url ->
                            // Persisted so a run stopped by the system (or a retry) continues where it left off.
                            prefs.pendingUpload = DrivePrefs.PendingUpload(upload.path, url, upload.length(), md5, clock(), encodeProps(props), folder)
                            keepForResume = true
                        },
                    ) { sent, total ->
                        val p = (sent.toFloat() / total).coerceIn(0f, 1f)
                        if (p - lastReported >= 0.01f || p >= 1f) {
                            lastReported = p
                            _driveState.value = DriveBackupState.Running(DriveBackupState.Phase.UPLOADING, p)
                        }
                    }
                } catch (e: DriveApiException) {
                    // Only a retryable network/server problem is worth resuming; anything else starts over.
                    if (!e.retryable || e.reason == "localFile") keepForResume = false
                    throw e
                } catch (e: DriveAuthException) {
                    if (!e.retryable) keepForResume = false
                    throw e
                }
                keepForResume = false
                if (uploaded.md5 != null && !uploaded.md5.equals(md5, ignoreCase = true)) {
                    try { drive.delete(uploaded.id) } catch (e: Exception) { Log.w(TAG, "Could not delete corrupt upload", e) }
                    throw DriveBackupException("The uploaded backup was corrupted in transit; it will be retried.", retryable = true)
                }
                _driveState.value = DriveBackupState.Running(DriveBackupState.Phase.CLEANING_UP, null)
                prune(folder, keepId = uploaded.id)
                val size = if (uploaded.sizeBytes >= 0) uploaded.sizeBytes else upload.length()
                // "Last backup" = when the data was snapshotted, not when a (possibly resumed) upload finished.
                prefs.recordBackup(props[PROP_CREATED]?.toLongOrNull() ?: clock(), size)
                _driveState.value = restingState()
                Result.success(uploaded.toInfo())
            }
        } catch (e: UserCancelledException) {
            keepForResume = false
            _driveState.value = restingState()
            return Result.failure(DriveBackupException("Backup cancelled.", retryable = false, cause = e, cancelled = true))
        } catch (e: CancellationException) {
            // Stopped by the system (e.g. JobScheduler time limit): keep the archive + session for the next run.
            _driveState.value = restingState()
            throw e
        } catch (e: Exception) {
            return Result.failure(fail(e, "Backup failed"))
        } finally {
            if (!keepForResume) {
                file?.delete()
                if (prefs.pendingUpload != null) prefs.pendingUpload = null
            }
            mutex.unlock()
        }
    }

    /** The persisted interrupted upload, if its archive is intact and its session is still young enough. */
    private fun resumablePending(): DrivePrefs.PendingUpload? {
        val p = prefs.pendingUpload ?: return null
        val f = File(p.path)
        // Age of the data in the archive (not of the upload session, which is renewed when it expires).
        val snapshotAt = decodeProps(p.propsJson)[PROP_CREATED]?.toLongOrNull() ?: p.startedAt
        val fresh = clock() - snapshotAt in 0..PENDING_MAX_AGE_MS
        return p.takeIf { fresh && p.sessionUrl != null && f.isFile && f.length() == p.size && f.parentFile == workDir }
    }

    /** The data changed after [p]'s archive was snapshotted (unknown or failing check → changed). */
    private fun snapshotAt(p: DrivePrefs.PendingUpload): Long = decodeProps(p.propsJson)[PROP_CREATED]?.toLongOrNull() ?: p.startedAt

    private suspend fun changedSinceSnapshot(p: DrivePrefs.PendingUpload): Boolean {
        return try {
            archives.dataChangedSince(snapshotAt(p))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            true
        }
    }

    private fun discardPendingFiles() {
        prefs.pendingUpload?.let { File(it.path).delete() }
        prefs.pendingUpload = null
    }

    /** Deletes a stale pending upload and any leftovers in [workDir]. */
    private fun discardPending() {
        prefs.pendingUpload?.let { File(it.path).delete() }
        prefs.pendingUpload = null
        workDir.listFiles()?.forEach { it.deleteRecursively() }
    }

    /** Thrown inside [userCancellable] when [cancelRunning] cancelled the operation. */
    private class UserCancelledException : Exception("Cancelled by the user")

    @Volatile private var activeJob: Job? = null

    /**
     * Runs [block] in a child job that [cancelRunning] can cancel. A user cancel surfaces as
     * [UserCancelledException]; cancellation of the caller (e.g. WorkManager stopping the worker) propagates.
     */
    private suspend fun <T> userCancellable(block: suspend CoroutineScope.() -> T): T = coroutineScope {
        val job = async { block() }
        activeJob = job
        try {
            job.await()
        } catch (e: CancellationException) {
            if (isActive) throw UserCancelledException() else throw e
        } finally {
            activeJob = null
        }
    }

    override suspend fun listBackups(): Result<List<RemoteBackup>> = listDetailed().map { l -> l.map { it.toRemoteBackup() } }

    override suspend fun listDetailed(): Result<List<DriveBackupInfo>> {
        precondition()?.let { return Result.failure(it) }
        return try {
            val folder = prefs.folderId?.takeIf { drive.folderExists(it) } ?: drive.findFolder()?.also { prefs.folderId = it }
            if (folder == null) {
                Result.success(emptyList())
            } else {
                Result.success(drive.listFolder(folder).filter(::isFieldTickBackup).map { it.toInfo() })
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(fail(e, "Cannot list backups", updateState = e.isAuthLoss()))
        }
    }

    override suspend fun delete(backupId: String): Result<Unit> {
        precondition()?.let { return Result.failure(it) }
        return try {
            drive.delete(backupId)
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(fail(e, "Cannot delete backup", updateState = e.isAuthLoss()))
        }
    }

    // ------------------------------------------------------------------ restore

    override suspend fun restore(backup: RemoteBackup): Result<BackupManifest> = restore(backup.id)

    override suspend fun restore(backupId: String): Result<BackupManifest> {
        precondition()?.let { return Result.failure(it) }
        mutex.lock()
        val tmp = File(workDir, "drive-restore-${clock()}.zip")
        try {
            _driveState.value = DriveBackupState.Running(DriveBackupState.Phase.DOWNLOADING, null)
            return userCancellable {
                val meta = drive.getFile(backupId)
                var lastReported = -1f
                drive.download(backupId, tmp, meta.sizeBytes) { done, total ->
                    if (total > 0) {
                        val p = (done.toFloat() / total).coerceIn(0f, 1f)
                        if (p - lastReported >= 0.01f || p >= 1f) {
                            lastReported = p
                            _driveState.value = DriveBackupState.Running(DriveBackupState.Phase.DOWNLOADING, p)
                        }
                    }
                }
                if (meta.md5 != null) {
                    val local = withContext(Dispatchers.IO) { md5Hex(tmp) }
                    if (!local.equals(meta.md5, ignoreCase = true)) {
                        throw DriveBackupException("The downloaded backup is corrupted (checksum mismatch). Try again.", retryable = true)
                    }
                }
                _driveState.value = DriveBackupState.Running(DriveBackupState.Phase.RESTORING, null)
                val manifest = archives.stageRestore(tmp)
                _driveState.value = restingState()
                Result.success(manifest)
            }
        } catch (e: UserCancelledException) {
            _driveState.value = restingState()
            return Result.failure(DriveBackupException("Restore cancelled.", retryable = false, cause = e, cancelled = true))
        } catch (e: CancellationException) {
            _driveState.value = restingState()
            throw e
        } catch (e: Exception) {
            return Result.failure(fail(e, "Restore failed"))
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                tmp.delete()
                File(tmp.path + ".part").delete()
            }
            mutex.unlock()
        }
    }

    // ------------------------------------------------------------------ scheduling

    override fun scheduleBackupNow() {
        if (isSignedIn) scheduler.enqueueNow()
    }

    override fun onSessionEnded() {
        val s = prefs.schedule
        if (s.backupAfterSession && isSignedIn) scheduler.enqueueAfterSession(s)
    }

    override fun updateSchedule(schedule: DriveSchedule) {
        val clean = schedule.copy(intervalHours = schedule.intervalHours.coerceIn(1, 24 * 30), keepCount = schedule.keepCount.coerceIn(1, 100))
        prefs.schedule = clean
        _schedule.value = clean
        if (isSignedIn) {
            scheduler.applyPeriodic(clean)
        }
    }

    /** Cancels queued one-off runs and the backup/restore running in this process (periodic schedule stays). */
    override fun cancelRunning() {
        scheduler.cancelOneOff()
        activeJob?.cancel()
    }

    // ------------------------------------------------------------------ internals

    private fun precondition(): DriveBackupException? = when {
        !isConfigured -> notConfigured()
        !auth!!.isSignedIn -> DriveBackupException(NOT_CONNECTED, retryable = false)
        else -> null
    }

    private fun notConfigured() = DriveBackupException(
        (configResult as? DriveClientConfig.ParseResult.Invalid)?.reason ?: "Drive backup is not configured", retryable = false,
    )

    private suspend fun folderId(): String {
        prefs.folderId?.let { cached -> if (drive.folderExists(cached)) return cached }
        return drive.findOrCreateFolder().also { prefs.folderId = it }
    }

    /**
     * Deletes **this installation's** FieldTick backups beyond the newest `keepCount`; never the one just
     * uploaded, never another phone's (or an older, untagged) backup in the same account. Best effort.
     */
    private suspend fun prune(folder: String, keepId: String) {
        val keep = prefs.schedule.keepCount.coerceAtLeast(1)
        try {
            val mine = installId()
            val backups = drive.listFolder(folder)
                .filter { isFieldTickBackup(it) && it.appProperties[PROP_INSTALL] == mine }
                .sortedByDescending { it.createdAt }
            for (old in backups.drop(keep)) {
                if (old.id == keepId) continue
                try {
                    drive.delete(old.id)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Could not delete old backup ${old.name}", e)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Pruning old backups failed", e)
        }
    }

    private fun fail(e: Exception, prefix: String, updateState: Boolean = true): DriveBackupException {
        val (message, retryable) = when (e) {
            is DriveBackupException -> e.message.orEmpty() to e.retryable
            is DriveAuthException -> e.message.orEmpty() to e.retryable
            is DriveApiException -> e.message.orEmpty() to e.retryable
            else -> "$prefix: ${e.message ?: e.javaClass.simpleName}" to false
        }
        Log.w(TAG, "$prefix: $message", e)
        if (updateState) {
            _driveState.value = if (e.isAuthLoss()) {
                prefs.clearAccount()
                DriveBackupState.SignedOut(message)
            } else {
                DriveBackupState.Error(message, retryable, prefs.accountEmail)
            }
        }
        return e as? DriveBackupException ?: DriveBackupException(message, retryable, e)
    }

    private fun Exception.isAuthLoss() = this is DriveAuthException && signedOut

    private fun restingState(): DriveBackupState = when {
        configResult is DriveClientConfig.ParseResult.Invalid -> DriveBackupState.NotConfigured(configResult.reason)
        auth == null || api == null -> DriveBackupState.NotConfigured("Drive backup is not configured")
        !auth.isSignedIn -> DriveBackupState.SignedOut(null)
        else -> DriveBackupState.Idle(prefs.lastBackupAt, prefs.lastBackupSize, prefs.accountEmail ?: auth.accountEmail())
    }

    private fun DriveFile.toInfo() = DriveBackupInfo(
        id = id, name = name, sizeBytes = sizeBytes,
        createdAt = appProperties[PROP_CREATED]?.toLongOrNull() ?: createdAt,
        md5 = md5,
        deviceModel = appProperties[PROP_DEVICE],
        appVersion = appProperties[PROP_APP_VERSION],
        schema = appProperties[PROP_SCHEMA]?.toIntOrNull(),
        sessions = appProperties[PROP_SESSIONS]?.toIntOrNull(),
        finds = appProperties[PROP_FINDS]?.toIntOrNull(),
    )

    companion object {
        private const val TAG = "DriveBackup"
        const val NOT_CONNECTED = "Not connected to Google Drive. Connect an account in Settings → Backup."

        /**
         * An interrupted upload is resumed only if its snapshot is younger than this; older archives are
         * replaced by a fresh backup so "last backup" never hides recent sessions. WorkManager re-runs
         * stopped/retried work within minutes to hours, well inside this window (and Drive's ~1 week session life).
         */
        const val PENDING_MAX_AGE_MS = 12L * 60 * 60 * 1000

        internal fun encodeProps(props: Map<String, String>): String = JsonObject(props.mapValues { JsonPrimitive(it.value) }).toString()

        internal fun decodeProps(json: String): Map<String, String> = runCatching {
            Json.parseToJsonElement(json).jsonObject.mapValues { it.value.jsonPrimitive.content }
        }.getOrDefault(mapOf(PROP_MARKER to "1"))
        const val PROP_MARKER = "fieldtick"
        const val PROP_DEVICE = "deviceModel"
        const val PROP_APP_VERSION = "appVersion"
        const val PROP_SCHEMA = "schema"
        const val PROP_FORMAT = "format"
        const val PROP_CREATED = "createdAt"
        const val PROP_SESSIONS = "sessions"
        const val PROP_FINDS = "finds"
        const val PROP_INSTALL = "installId"

        /** Drive limits each appProperty to 124 bytes (key + value, UTF-8). */
        internal fun fitProperty(key: String, value: String): String {
            val budget = 124 - key.toByteArray().size
            if (value.toByteArray().size <= budget) return value
            var v = value
            while (v.isNotEmpty() && v.toByteArray().size > budget) v = v.dropLast(1)
            return v
        }

        internal fun isFieldTickBackup(f: DriveFile): Boolean =
            f.appProperties[PROP_MARKER] == "1" && f.mimeType != DriveApi.FOLDER_MIME

        internal fun toBackupState(s: DriveBackupState): BackupState = when (s) {
            is DriveBackupState.NotConfigured -> BackupState.NotConfigured
            is DriveBackupState.SignedOut -> BackupState.Failed(s.reason ?: NOT_CONNECTED)
            DriveBackupState.Connecting -> BackupState.Running(null)
            is DriveBackupState.Idle -> if (s.lastBackupAt != null) BackupState.LastSuccess(s.lastBackupAt, s.lastBackupSize ?: 0) else BackupState.Idle
            is DriveBackupState.Running -> BackupState.Running(s.progress)
            is DriveBackupState.Error -> BackupState.Failed(s.message)
        }

        internal fun md5Hex(file: File): String {
            val md = MessageDigest.getInstance("MD5")
            file.inputStream().use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }

        private fun stamp(ms: Long): String = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.ROOT)
            .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date(ms))

        /** Reads (or creates) this installation's random id. */
        @Synchronized
        internal fun installIdIn(file: File): String {
            runCatching { file.readText().trim() }.getOrNull()?.takeIf { it.length >= 16 }?.let { return it }
            val id = java.util.UUID.randomUUID().toString()
            runCatching { file.parentFile?.mkdirs(); file.writeText(id) }.onFailure { Log.w(TAG, "Cannot store install id", it) }
            return id
        }

        @Volatile private var instance: DriveBackupManager? = null

        /** Replaces the process singleton (tests only). */
        @androidx.annotation.VisibleForTesting
        internal fun setInstanceForTests(manager: DriveBackupManager?) {
            instance = manager
        }

        /** The sign-in can only complete if the manifest routes the redirect URI back to AppAuth. */
        @SuppressLint("QueryPermissionsNeeded") // own package is always visible
        private fun checkRedirectHandler(context: Context, parsed: DriveClientConfig.ParseResult): DriveClientConfig.ParseResult {
            val config = (parsed as? DriveClientConfig.ParseResult.Valid)?.config ?: return parsed
            val probe = Intent(Intent.ACTION_VIEW, config.redirectUri).setPackage(context.packageName).addCategory(Intent.CATEGORY_BROWSABLE)
            val handled = runCatching { context.packageManager.queryIntentActivities(probe, 0).isNotEmpty() }.getOrDefault(true)
            return if (handled) {
                parsed
            } else {
                DriveClientConfig.ParseResult.Invalid(
                    "The app's manifest does not handle the redirect ${config.redirectScheme}:/oauth2redirect. Set the client id " +
                        "with the Gradle property (local.properties fieldtick.drive.clientId), not only as a string resource, and rebuild.",
                )
            }
        }

        /**
         * Process singleton. The client id comes from the `fieldtick_drive_client_id` string resource, generated
         * from the Gradle property `fieldtickDriveClientId` / local.properties `fieldtick.drive.clientId` (which
         * also sets the redirect scheme in the manifest). Cheap: no network, no WorkManager calls.
         */
        fun get(context: Context): DriveBackupManager = instance ?: synchronized(this) {
            instance ?: create(context.applicationContext).also { instance = it }
        }

        /** [get] + assigns `FieldTickData.backupManager` + re-applies the periodic schedule. Call from Application.onCreate. */
        fun install(context: Context): DriveBackupManager {
            val manager = get(context)
            FieldTickData.get(context).backupManager = manager
            manager.ensureScheduled()
            return manager
        }

        private fun create(context: Context): DriveBackupManager {
            val data = FieldTickData.get(context)
            val parsed = checkRedirectHandler(context, DriveClientConfig.parse(DriveConfig.clientIdFromResources(context)))
            val http = OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .writeTimeout(60, TimeUnit.SECONDS)
                .build()
            val auth = (parsed as? DriveClientConfig.ParseResult.Valid)?.let {
                GoogleAuth(
                    context, it.config,
                    AndroidKeystoreKeyProvider().let { keys ->
                        AuthStateStore(File(context.noBackupFilesDir, "drive/authstate.bin"), AesGcmCipher(keys), onKeyLost = { keys.delete() })
                    },
                    http,
                )
            }
            val appVersion = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()
            return DriveBackupManager(
                configResult = parsed,
                auth = auth,
                api = auth?.let { DriveApi(http, it) },
                archives = object : ArchiveSource {
                    override suspend fun createArchive(dir: File) =
                        data.backupSource.createBackup(File(dir, "fieldtick-backup-${stamp(System.currentTimeMillis())}.zip"))
                    override suspend fun stageRestore(zip: File) = data.backupSource.stageRestore(zip)
                    override suspend fun dataChangedSince(wallMs: Long) = data.backupSource.lastLocalChangeWallMs() > wallMs
                },
                prefs = DrivePrefs(context),
                scheduler = WorkManagerBackupScheduler(context),
                // Not cacheDir: an interrupted upload's archive must survive until the next run resumes it.
                workDir = File(context.noBackupFilesDir, "drive/staging").also { it.mkdirs() },
                appProperties = {
                    buildMap {
                        put(PROP_DEVICE, "${Build.MANUFACTURER} ${Build.MODEL}".trim())
                        appVersion?.let { put(PROP_APP_VERSION, it) }
                    }
                },
                installId = { installIdIn(File(context.noBackupFilesDir, "drive/install_id")) },
            )
        }
    }
}

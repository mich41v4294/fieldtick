package app.fieldtick.backup

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.fieldtick.FieldTickApp
import java.util.concurrent.TimeUnit

/**
 * One automatic backup into the folder picked in Settings › Backup. Folder problems that need the user
 * (permission lost, provider refuses) are stored in [BackupPrefs.folderProblem] and shown in Settings,
 * and the job is not retried; I/O failures are retried a few times.
 */
class FolderBackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext
        val prefs = BackupPrefsStore.get(app)
        val backups = (app as? FieldTickApp)?.let { a -> LocalBackups.create(a, { a.graph.dataAsync() }, LocalBackups.appVersion(a)) }
            ?: return Result.failure()
        return run(app, prefs, backups, runAttemptCount) { uri -> SafTreeFolder(app.contentResolver, uri) }
    }

    companion object {
        private const val TAG = "FolderBackupWorker"
        const val WORK_DAILY = "fieldtick-folder-backup-daily"
        const val WORK_AFTER_SESSION = "fieldtick-folder-backup-after-session"
        const val WORK_NOW = "fieldtick-folder-backup-now"
        const val TAG_WORK = "fieldtick-folder-backup"
        const val MAX_ATTEMPTS = 3
        private const val KEY_TRIGGER = "trigger"

        /** The worker body, separated for tests (fake folder, fake archive). */
        internal suspend fun run(
            context: Context,
            prefs: BackupPrefsStore,
            backups: LocalBackups,
            attempt: Int,
            nowWallMs: () -> Long = System::currentTimeMillis,
            hasPermission: (Uri) -> Boolean = { SafTreeFolder.hasPermission(context, it) },
            folderFor: (Uri) -> BackupFolder,
        ): Result {
            val p = prefs.current()
            val tree = p.folder.treeUri?.let(Uri::parse) ?: return Result.success() // turned off meanwhile
            if (!hasPermission(tree)) {
                prefs.update { it.copy(folderProblem = FolderProblem.ACCESS_LOST, folderError = null) }
                return Result.failure()
            }
            return when (val r = backups.runFolderBackup(folderFor(tree), p.folder.keep)) {
                is FolderRunResult.Done -> {
                    val now = nowWallMs()
                    prefs.update {
                        it.copy(
                            last = if ((it.last?.wallMs ?: Long.MIN_VALUE) > now) it.last else BackupRecord(now, r.sizeBytes, BackupKind.FOLDER, it.folder.folderName),
                            folderLastRunWallMs = now,
                            folderProblem = null,
                            folderError = null,
                        )
                    }
                    Log.i(TAG, "backup ${r.name} written, ${r.deleted.size} old removed")
                    Result.success()
                }
                is FolderRunResult.NeedsUser -> {
                    prefs.update { it.copy(folderProblem = r.problem, folderError = r.message) }
                    Result.failure()
                }
                is FolderRunResult.Failed -> {
                    Log.w(TAG, "folder backup failed: ${r.message}")
                    if (attempt + 1 < MAX_ATTEMPTS) {
                        Result.retry()
                    } else {
                        prefs.update { it.copy(folderProblem = FolderProblem.FAILED, folderError = r.message) }
                        Result.failure()
                    }
                }
            }
        }

        private fun constraints(config: FolderBackupConfig) = Constraints.Builder()
            .setRequiresBatteryNotLow(true)
            .setRequiresCharging(config.chargingOnly)
            .build()

        /** Applies [config]: daily job on/off (with its constraints). */
        fun apply(context: Context, config: FolderBackupConfig) {
            val wm = WorkManager.getInstance(context.applicationContext)
            if (!config.configured || !config.daily) {
                wm.cancelUniqueWork(WORK_DAILY)
            } else {
                val request = PeriodicWorkRequestBuilder<FolderBackupWorker>(24, TimeUnit.HOURS, 6, TimeUnit.HOURS)
                    .setConstraints(constraints(config))
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.MINUTES)
                    .setInputData(workDataOf(KEY_TRIGGER to "daily"))
                    .addTag(TAG_WORK)
                    .build()
                wm.enqueueUniquePeriodicWork(WORK_DAILY, ExistingPeriodicWorkPolicy.UPDATE, request)
            }
            if (!config.configured) {
                wm.cancelUniqueWork(WORK_AFTER_SESSION)
                wm.cancelUniqueWork(WORK_NOW)
            }
        }

        /** Backup a couple of minutes after a recording ended (debounced), if enabled. */
        fun onSessionEnded(context: Context, config: FolderBackupConfig) {
            if (!config.configured || !config.afterSession) return
            val request = OneTimeWorkRequestBuilder<FolderBackupWorker>()
                .setConstraints(constraints(config))
                .setInitialDelay(2, TimeUnit.MINUTES)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
                .setInputData(workDataOf(KEY_TRIGGER to "after_session"))
                .addTag(TAG_WORK)
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(WORK_AFTER_SESSION, ExistingWorkPolicy.REPLACE, request)
        }

        /** Runs a folder backup right away (after the folder was chosen, or "Back up to folder now"). */
        fun runNow(context: Context) {
            val request = OneTimeWorkRequestBuilder<FolderBackupWorker>()
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
                .setInputData(workDataOf(KEY_TRIGGER to "now"))
                .addTag(TAG_WORK)
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(WORK_NOW, ExistingWorkPolicy.KEEP, request)
        }
    }
}

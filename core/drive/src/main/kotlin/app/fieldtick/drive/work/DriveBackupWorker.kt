package app.fieldtick.drive.work

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.fieldtick.drive.DriveBackup
import app.fieldtick.drive.DriveBackupException
import app.fieldtick.drive.DriveBackupManager
import app.fieldtick.drive.DriveBackupState
import app.fieldtick.drive.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * Runs one Drive backup (periodic, "backup now" or "after session"). Progress is published with
 * [setProgress] under [KEY_PROGRESS] (0..1) and, for user-initiated runs, in a foreground notification.
 */
class DriveBackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    private val trigger: String get() = inputData.getString(KEY_TRIGGER) ?: TRIGGER_PERIODIC

    override suspend fun doWork(): Result {
        val manager = DriveBackupManager.get(applicationContext)
        if (!manager.isConfigured || !manager.isSignedIn) {
            Log.i(TAG, "Drive backup skipped: not configured / not signed in")
            return Result.failure(workDataOf(KEY_ERROR to applicationContext.getString(R.string.drive_worker_not_connected)))
        }
        if (trigger != TRIGGER_PERIODIC) {
            // Android 12+ refuses foreground starts from the background; then we simply run as a normal job.
            try {
                setForeground(foregroundInfo(applicationContext, null))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.i(TAG, "Running backup without foreground notification: ${e.message}")
            }
        }
        return coroutineScope {
            val progressJob = launch {
                var last = -1
                manager.driveState.collect { s ->
                    if (s is DriveBackupState.Running) {
                        val pct = s.progress?.let { (it * 100).toInt() } ?: -1
                        if (pct != last) {
                            last = pct
                            setProgress(workDataOf(KEY_PROGRESS to (s.progress ?: -1f), KEY_PHASE to s.phase.name))
                            updateNotification(applicationContext, s.progress)
                        }
                    }
                }
            }
            try {
                // "Backup now" / after a session: the backup must contain the data as of the request, not an older
                // resumed archive. Retries keep resuming an archive made after the request (no restart from 0).
                val requestedAt = inputData.getLong(KEY_REQUESTED_AT, 0L).takeIf { it > 0 }
                val result = manager.runBackup(
                    skipIfBusy = true,
                    freshSince = if (trigger != TRIGGER_PERIODIC) requestedAt ?: Long.MAX_VALUE else null,
                )
                result.fold(
                    onSuccess = { info ->
                        // null = another backup or a restore held the lock, nothing was uploaded. A periodic run just
                        // waits for its next period; "Backup now" / after a session must not report success for a
                        // backup that never ran (the session just recorded would stay off Drive): try again later.
                        if (info == null && trigger != TRIGGER_PERIODIC && runAttemptCount < MAX_ATTEMPTS) Result.retry()
                        else Result.success()
                    },
                    onFailure = { e ->
                        val retryable = (e as? DriveBackupException)?.retryable == true
                        val cancelled = (e as? DriveBackupException)?.cancelled == true
                        if (retryable && runAttemptCount < MAX_ATTEMPTS) {
                            Result.retry()
                        } else {
                            if (trigger != TRIGGER_NOW && !cancelled) notifyFailure(applicationContext, e.message ?: applicationContext.getString(R.string.drive_worker_failed))
                            Result.failure(workDataOf(KEY_ERROR to (e.message ?: applicationContext.getString(R.string.drive_worker_failed))))
                        }
                    },
                )
            } finally {
                progressJob.cancel()
            }
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = foregroundInfo(applicationContext, null)

    companion object {
        private const val TAG = "DriveBackupWorker"
        const val KEY_TRIGGER = "trigger"
        const val KEY_PROGRESS = "progress"
        const val KEY_PHASE = "phase"
        const val KEY_ERROR = "error"
        /** Wall time the one-off backup was requested (fresh-data requirement). */
        const val KEY_REQUESTED_AT = "requested_at"
        const val TRIGGER_PERIODIC = "periodic"
        const val TRIGGER_NOW = "now"
        const val TRIGGER_AFTER_SESSION = "after_session"
        const val MAX_ATTEMPTS = 5

        const val CHANNEL_ID = DriveBackup.NOTIFICATION_CHANNEL_ID
        const val NOTIFICATION_ID = 0x0D41
        const val FAILURE_NOTIFICATION_ID = 0x0D42

        /** Creates the low-importance "Backup" channel if it doesn't exist yet. */
        fun ensureChannel(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) != null) return
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, context.getString(R.string.drive_worker_channel), NotificationManager.IMPORTANCE_LOW).apply {
                    description = context.getString(R.string.drive_worker_channel_desc)
                    setShowBadge(false)
                },
            )
        }

        private fun progressNotification(context: Context, progress: Float?): Notification {
            ensureChannel(context)
            return NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_upload)
                .setContentTitle(context.getString(R.string.drive_worker_progress_title))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setCategory(NotificationCompat.CATEGORY_PROGRESS)
                .apply {
                    if (progress == null) setProgress(0, 0, true) else setProgress(100, (progress * 100).toInt(), false)
                }
                .build()
        }

        internal fun foregroundInfo(context: Context, progress: Float?): ForegroundInfo =
            ForegroundInfo(NOTIFICATION_ID, progressNotification(context, progress), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)

        private fun canNotify(context: Context): Boolean =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            } else {
                NotificationManagerCompat.from(context).areNotificationsEnabled()
            }

        private fun updateNotification(context: Context, progress: Float?) {
            if (!canNotify(context)) return
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            // Only refresh a notification that is already shown (i.e. we are running in the foreground).
            if (nm.activeNotifications.none { it.id == NOTIFICATION_ID }) return
            nm.notify(NOTIFICATION_ID, progressNotification(context, progress))
        }

        /** Background runs fail silently otherwise; tell the user once so backups don't stop unnoticed. */
        private fun notifyFailure(context: Context, message: String) {
            if (!canNotify(context)) return
            ensureChannel(context)
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
            val pi = launch?.let {
                android.app.PendingIntent.getActivity(context, 0, it, android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
            }
            nm.notify(
                FAILURE_NOTIFICATION_ID,
                NotificationCompat.Builder(context, CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.stat_notify_error)
                    .setContentTitle(context.getString(R.string.drive_worker_failed_title))
                    .setContentText(message)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(message))
                    .setAutoCancel(true)
                    .apply { pi?.let(::setContentIntent) }
                    .build(),
            )
        }
    }
}

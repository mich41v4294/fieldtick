package app.fieldtick.drive.work

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import app.fieldtick.drive.DriveSchedule
import java.util.concurrent.TimeUnit

/** Schedules backup runs. Kept behind an interface so the manager is testable without WorkManager. */
interface BackupScheduler {
    /** Enables/updates or cancels the periodic backup according to [schedule]. */
    fun applyPeriodic(schedule: DriveSchedule)

    /** One-off backup as soon as any network is available (foreground notification). */
    fun enqueueNow()

    /** One-off backup shortly after a recording session ended, honouring [schedule]'s network constraint. */
    fun enqueueAfterSession(schedule: DriveSchedule)

    fun cancelOneOff()
    fun cancelAll()
}

/** WorkManager implementation. Uses WorkManager's default (androidx.startup) initialisation. */
class WorkManagerBackupScheduler(context: Context) : BackupScheduler {
    private val appContext = context.applicationContext
    private val wm: WorkManager get() = WorkManager.getInstance(appContext)

    override fun applyPeriodic(schedule: DriveSchedule) {
        if (!schedule.periodicEnabled) {
            wm.cancelUniqueWork(WORK_PERIODIC)
            return
        }
        val hours = schedule.intervalHours.coerceAtLeast(MIN_INTERVAL_HOURS)
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (schedule.requireUnmetered) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .setRequiresCharging(schedule.requireCharging)
            .setRequiresBatteryNotLow(true)
            .build()
        val request = PeriodicWorkRequestBuilder<DriveBackupWorker>(hours, TimeUnit.HOURS, FLEX_HOURS.coerceAtMost(hours), TimeUnit.HOURS)
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.MINUTES)
            .setInputData(workDataOf(DriveBackupWorker.KEY_TRIGGER to DriveBackupWorker.TRIGGER_PERIODIC))
            .addTag(TAG)
            .build()
        // UPDATE keeps the current period's timing when only constraints/interval change.
        wm.enqueueUniquePeriodicWork(WORK_PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    override fun enqueueNow() {
        val request = OneTimeWorkRequestBuilder<DriveBackupWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
            .setInputData(workDataOf(DriveBackupWorker.KEY_TRIGGER to DriveBackupWorker.TRIGGER_NOW, DriveBackupWorker.KEY_REQUESTED_AT to System.currentTimeMillis()))
            .addTag(TAG)
            .build()
        wm.enqueueUniqueWork(WORK_NOW, ExistingWorkPolicy.KEEP, request)
    }

    override fun enqueueAfterSession(schedule: DriveSchedule) {
        val request = OneTimeWorkRequestBuilder<DriveBackupWorker>()
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(if (schedule.requireUnmetered) NetworkType.UNMETERED else NetworkType.CONNECTED)
                    .setRequiresBatteryNotLow(true)
                    .build(),
            )
            // Debounce: a session that is stopped and quickly resumed produces one backup.
            .setInitialDelay(AFTER_SESSION_DELAY_MIN, TimeUnit.MINUTES)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
            .setInputData(workDataOf(DriveBackupWorker.KEY_TRIGGER to DriveBackupWorker.TRIGGER_AFTER_SESSION, DriveBackupWorker.KEY_REQUESTED_AT to System.currentTimeMillis()))
            .addTag(TAG)
            .build()
        wm.enqueueUniqueWork(WORK_AFTER_SESSION, ExistingWorkPolicy.REPLACE, request)
    }

    override fun cancelOneOff() {
        wm.cancelUniqueWork(WORK_NOW)
        wm.cancelUniqueWork(WORK_AFTER_SESSION)
    }

    override fun cancelAll() {
        wm.cancelAllWorkByTag(TAG)
    }

    companion object {
        const val TAG = "fieldtick-drive-backup"
        const val WORK_PERIODIC = "fieldtick-drive-periodic"
        const val WORK_NOW = "fieldtick-drive-now"
        const val WORK_AFTER_SESSION = "fieldtick-drive-after-session"
        const val MIN_INTERVAL_HOURS = 1L
        const val FLEX_HOURS = 6L
        const val AFTER_SESSION_DELAY_MIN = 2L
    }
}

package app.fieldtick.ui.detectoradd

import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.fieldtick.R
import app.fieldtick.notify.NotificationChannels
import app.fieldtick.engine.android.AndroidAlarmNotifier
import java.util.concurrent.TimeUnit

/**
 * Daily housekeeping for "Save for later": deletes saved detector requests after 30 days and posts one quiet
 * reminder five days before that. Sends nothing anywhere; the worker cancels itself when nothing is saved.
 */
class SavedRequestWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val stash = SavedRequests.stash(applicationContext)
        val now = System.currentTimeMillis()
        // remindersDue() also purges what has expired.
        val due = stash.remindersDue().map(SavedRequests::of)
        if (due.isNotEmpty()) {
            post(applicationContext, due.size, SavedRequests.daysLeft(due.minBy { it.expiresAtMs }, now))
            due.forEach { stash.markReminded(it.id) }
        }
        if (stash.list().isEmpty()) cancel(applicationContext)
        return Result.success()
    }

    private fun post(context: Context, count: Int, days: Int) {
        val text = context.resources.getQuantityString(R.plurals.dreq_notif_text, count, count, days)
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_radiation)
            .setContentTitle(context.getString(R.string.dreq_notif_title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(AndroidAlarmNotifier.openApp(context))
            .build()
        AndroidAlarmNotifier.notifySafely(context, NOTIFICATION_ID, n)
    }

    companion object {
        const val WORK = "fieldtick-saved-detector-requests"
        const val CHANNEL = NotificationChannels.DETECTOR_REQUEST
        private const val NOTIFICATION_ID = 0xD2E0

        /** Starts the daily sweep (call after saving; a no-op when it is already scheduled). */
        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<SavedRequestWorker>(24, TimeUnit.HOURS, 6, TimeUnit.HOURS).build()
            WorkManager.getInstance(context.applicationContext)
                .enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, request)
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context.applicationContext).cancelUniqueWork(WORK)
        }
    }
}

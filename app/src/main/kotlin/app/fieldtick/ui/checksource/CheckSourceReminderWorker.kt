package app.fieldtick.ui.checksource

import android.content.Context
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.fieldtick.FieldTickApp
import app.fieldtick.R
import app.fieldtick.model.coroutines.runCatchingCancellable
import app.fieldtick.notify.NotificationChannels
import app.fieldtick.engine.android.AndroidAlarmNotifier
import app.fieldtick.prefs.UiPrefsStore
import app.fieldtick.signal.CheckSourceReminder
import java.util.concurrent.TimeUnit

/**
 * Opt-in reminder (Detector › Check source › Reminder): once a day it looks at the check-source log and, when the newest
 * run is older than the chosen interval (or there is a source but no run), posts one low-priority notification. It never
 * posts twice within the interval, never wakes a detector and sends nothing anywhere.
 */
class CheckSourceReminderWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? FieldTickApp ?: return Result.success()
        val store = UiPrefsStore.get(app)
        val prefs = store.current()
        if (!prefs.checkSourceReminder) return Result.success()
        val repo = runCatchingCancellable { app.graph.dataAsync().checkSources }.getOrElse {
            Log.w(TAG, "check-source data unavailable", it)
            return Result.retry()
        }
        if (!repo.hasSources()) return Result.success()
        val now = System.currentTimeMillis()
        val newest = repo.newestRunWallMs()
        val last = prefs.checkSourceReminderLast.takeIf { it > 0 }
        if (!CheckSourceReminder.due(newest, last, prefs.checkSourceReminderDays, now)) return Result.success()
        post(app, never = newest == null)
        store.update { it.copy(checkSourceReminderLast = now) }
        return Result.success()
    }

    private fun post(context: Context, never: Boolean) {
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_radiation)
            .setContentTitle(context.getString(R.string.ft_cs_notif_title))
            .setContentText(context.getString(if (never) R.string.ft_cs_notif_text_never else R.string.ft_cs_notif_text))
            .setStyle(NotificationCompat.BigTextStyle().bigText(context.getString(if (never) R.string.ft_cs_notif_text_never else R.string.ft_cs_notif_text)))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(AndroidAlarmNotifier.openApp(context))
            .build()
        AndroidAlarmNotifier.notifySafely(context, NOTIFICATION_ID, n)
    }

    companion object {
        private const val TAG = "CheckSourceReminder"
        const val WORK = "fieldtick-check-source-reminder"
        const val CHANNEL = NotificationChannels.CHECK_SOURCE
        private const val NOTIFICATION_ID = 0x5C52

        /** Schedules the daily check, or cancels it when the reminder is off. */
        fun apply(context: Context, enabled: Boolean) {
            val wm = WorkManager.getInstance(context.applicationContext)
            if (!enabled) {
                wm.cancelUniqueWork(WORK)
                return
            }
            val request = PeriodicWorkRequestBuilder<CheckSourceReminderWorker>(24, TimeUnit.HOURS, 6, TimeUnit.HOURS).build()
            wm.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.UPDATE, request)
        }
    }
}

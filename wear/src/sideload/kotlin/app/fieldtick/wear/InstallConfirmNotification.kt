package app.fieldtick.wear

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat

/**
 * Fallback for a phone-pushed update: the system's install confirmation is started from a broadcast
 * receiver, which background-activity-start rules may silently block. This tappable notification
 * opens the same confirmation screen.
 */
object InstallConfirmNotification {
    private const val TAG = "FieldTick"
    private const val ID = 22

    fun post(context: Context, confirm: Intent) {
        WatchNotifications.ensureChannels(context)
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val pi = PendingIntent.getActivity(context, ID, confirm, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(context, WatchNotifications.CHANNEL_SETUP)
            .setSmallIcon(R.drawable.ic_stat_radiation)
            .setContentTitle(context.getString(R.string.install_confirm_title))
            .setContentText(context.getString(R.string.install_confirm_text))
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setTimeoutAfter(10 * 60_000L)
            .build()
        runCatching { nm.notify(ID, n) }.onFailure { Log.w(TAG, "cannot post install prompt", it) }
    }

    fun cancel(context: Context) {
        context.getSystemService(NotificationManager::class.java)?.cancel(ID)
    }
}

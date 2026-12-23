package app.fieldtick.engine.android

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import app.fieldtick.FieldTickApp
import app.fieldtick.MainActivity
import app.fieldtick.R
import app.fieldtick.engine.AlarmNotifier
import app.fieldtick.model.AlarmLevel
import app.fieldtick.service.RadiacodeService

/** Alarm notifications on the high-importance channel, with an "Acknowledge" action. */
class AndroidAlarmNotifier(private val context: Context) : AlarmNotifier {

    override fun show(level: AlarmLevel, title: String, text: String, alert: Boolean, localOnly: Boolean) {
        val ack = PendingIntent.getService(
            context, 2, Intent(context, RadiacodeService::class.java).setAction(RadiacodeService.ACTION_ACK),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(context, FieldTickApp.CHANNEL_ALARM)
            .setSmallIcon(R.drawable.ic_stat_radiation)
            .setContentTitle(localizedTitle(level, title))
            .setContentText(text)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setOnlyAlertOnce(!alert)
            .setSilent(!alert)
            // The Data Layer already put the alarm on the watch: don't make a second card there.
            .setLocalOnly(localOnly)
            .setContentIntent(openApp(context))
            .addAction(0, context.getString(R.string.ft_notif_acknowledge), ack)
            .build()
        notifySafely(context, ALARM_NOTIF_ID, n)
    }

    /** The engine's titles are English; the level decides the localised headline. */
    private fun localizedTitle(level: AlarmLevel, fallback: String): String = runCatching {
        context.getString(
            when (level) {
                AlarmLevel.CONNECTION_LOST -> R.string.ft_notif_alarm_lost
                AlarmLevel.DANGER -> R.string.ft_notif_alarm_danger
                AlarmLevel.WARNING -> R.string.ft_notif_alarm_warning
                AlarmLevel.NOTICE -> R.string.ft_notif_alarm_notice
                AlarmLevel.NONE -> R.string.ft_notif_alarm_normal
            },
        )
    }.getOrDefault(fallback)

    override fun cancel() {
        NotificationManagerCompat.from(context).cancel(ALARM_NOTIF_ID)
    }

    companion object {
        const val ALARM_NOTIF_ID = 2

        fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
            context, 0, MainActivity.openLiveIntent(context),
            PendingIntent.FLAG_IMMUTABLE,
        )

        @android.annotation.SuppressLint("MissingPermission") // checked explicitly
        fun notifySafely(context: Context, id: Int, n: android.app.Notification) {
            // POST_NOTIFICATIONS exists from API 33; below that the platform check reports DENIED.
            if (android.os.Build.VERSION.SDK_INT >= 33 &&
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                android.util.Log.w("FieldTick", "notification $id not posted: POST_NOTIFICATIONS denied")
                return
            }
            try {
                NotificationManagerCompat.from(context).notify(id, n)
            } catch (e: SecurityException) {
                android.util.Log.w("FieldTick", "notification $id not posted", e)
            }
        }
    }
}

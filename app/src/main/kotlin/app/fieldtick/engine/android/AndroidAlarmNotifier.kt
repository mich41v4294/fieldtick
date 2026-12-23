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
            .setContentTitle(title)
            .setContentText(text)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setOnlyAlertOnce(!alert)
            .setSilent(!alert)
            // The Data Layer already put the alarm on the watch: don't make a second card there.
            .setLocalOnly(localOnly)
            .setContentIntent(openApp(context))
            .addAction(0, "Acknowledge", ack)
            .build()
        notifySafely(context, ALARM_NOTIF_ID, n)
    }

    override fun cancel() {
        NotificationManagerCompat.from(context).cancel(ALARM_NOTIF_ID)
    }

    companion object {
        const val ALARM_NOTIF_ID = 2

        fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )

        @android.annotation.SuppressLint("MissingPermission") // checked explicitly
        fun notifySafely(context: Context, id: Int, n: android.app.Notification) {
            if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
            try {
                NotificationManagerCompat.from(context).notify(id, n)
            } catch (_: SecurityException) {
            }
        }
    }
}

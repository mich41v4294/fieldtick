package app.fieldtick.engine.android

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import app.fieldtick.FieldTickApp
import app.fieldtick.MainActivity
import app.fieldtick.R
import app.fieldtick.engine.AlarmNotifier
import app.fieldtick.model.AlarmLevel
import app.fieldtick.service.RadiacodeService

/**
 * Decides whether a notification post may make noise (sound, vibration, heads-up). The alarm engine re-announces a
 * standing alarm every minute or so; re-posting each of those as a fresh alert made Android log "Muting recently
 * noisy app" and silence the real ones. So a post is noisy only for a new episode or a higher level, or as a reminder
 * after [reminderMs]; everything else just updates the same notification quietly (the audio alert path still repeats
 * in the earbuds / speaker, where the user chose it).
 */
class AlarmAlertGate(private val reminderMs: Long = REMINDER_MS) {
    private var lastLevel: AlarmLevel? = null
    private var lastAlertAtMs = 0L

    fun noisy(level: AlarmLevel, alert: Boolean, nowMs: Long): Boolean {
        if (!alert) return false
        val last = lastLevel
        val news = last == null || level.ordinal > last.ordinal || nowMs - lastAlertAtMs >= reminderMs
        if (news) {
            lastLevel = level
            lastAlertAtMs = nowMs
        }
        return news
    }

    /** The alarm is over (or the notification was cancelled): the next alarm is a new episode. */
    fun reset() {
        lastLevel = null
    }

    companion object {
        const val REMINDER_MS = 10 * 60_000L
    }
}

/** Alarm notifications on the high-importance channel, with an "Acknowledge" action. */
class AndroidAlarmNotifier(private val context: Context) : AlarmNotifier {
    /** The same notification also appears on a connected Android Auto screen (rate-limited, see carapp.CarAlertGate). */
    private val carNotifications = app.fieldtick.carapp.CarNotifications(context.applicationContext)
    private val gate = AlarmAlertGate()

    override fun show(level: AlarmLevel, title: String, text: String, alert: Boolean, localOnly: Boolean) {
        val noisy = gate.noisy(level, alert, android.os.SystemClock.elapsedRealtime())
        if (app.fieldtick.car.CarModeForeground.active) {
            // The car screen shows the alert itself (with Acknowledge); a heads-up would cover its Close/Mute buttons.
            NotificationManagerCompat.from(context).cancel(ALARM_NOTIF_ID)
            if (noisy) alertWithoutNotification()
            return
        }
        val ack = PendingIntent.getService(
            context, 2, Intent(context, RadiacodeService::class.java).setAction(RadiacodeService.ACTION_ACK),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(context, FieldTickApp.CHANNEL_ALARM)
            .setSmallIcon(R.drawable.ic_stat_radiation)
            .setContentTitle(title) // already localised (EngineTexts)
            .setContentText(text)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setOnlyAlertOnce(!noisy)
            .setSilent(!noisy)
            // The Data Layer already put the alarm on the watch: don't make a second card there.
            .setLocalOnly(localOnly)
            .setContentIntent(openApp(context))
            .addAction(0, context.getString(R.string.ft_notif_acknowledge), ack)
            .let { carNotifications.extend(it, level, noisy) }
        // Posted through CarNotificationManager, as the Car App Library requires for notifications extended with CarAppExtender.
        notifySafely(context, ALARM_NOTIF_ID, FieldTickApp.CHANNEL_ALARM) { id ->
            androidx.car.app.notification.CarNotificationManager.from(context).notify(id, n)
        }
    }

    /** Same sound and vibration the alarm channel would have made, without a heads-up card. */
    private fun alertWithoutNotification() {
        runCatching {
            val nm = context.getSystemService(android.app.NotificationManager::class.java)
            val ch = nm?.getNotificationChannel(FieldTickApp.CHANNEL_ALARM)
            if (ch != null && ch.importance == android.app.NotificationManager.IMPORTANCE_NONE) return
            val audio = context.getSystemService(android.media.AudioManager::class.java)
            if (audio?.ringerMode == android.media.AudioManager.RINGER_MODE_NORMAL && ch?.sound != null) {
                android.media.RingtoneManager.getRingtone(context, ch.sound)?.play()
            }
            if (audio?.ringerMode != android.media.AudioManager.RINGER_MODE_SILENT) {
                context.getSystemService(android.os.Vibrator::class.java)
                    ?.vibrate(android.os.VibrationEffect.createWaveform(longArrayOf(0, 250, 150, 250), -1))
            }
        }
    }

    override fun cancel() {
        gate.reset()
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
            notifySafely(context, id, n.channelId) { NotificationManagerCompat.from(context).notify(id, n) }
        }

        @android.annotation.SuppressLint("MissingPermission") // checked explicitly
        private fun notifySafely(context: Context, id: Int, channel: String?, post: (Int) -> Unit) {
            // App switch / POST_NOTIFICATIONS (API 33+) / the channel's own switch: respect what the user chose.
            val blocked = channel?.let { app.fieldtick.notify.NotificationChannels.blockOf(context, it) }
            if (blocked != null && blocked != app.fieldtick.notify.NotificationChannels.Block.NONE) {
                android.util.Log.w("FieldTick", "notification $id not posted: blocked ($blocked)")
                return
            }
            try {
                post(id)
            } catch (e: SecurityException) {
                android.util.Log.w("FieldTick", "notification $id not posted", e)
            }
        }
    }
}

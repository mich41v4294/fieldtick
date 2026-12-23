package app.fieldtick.wear

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import app.fieldtick.model.AlarmLevel

object WatchNotifications {
    private const val TAG = "FieldTick"

    /** Alarms: high importance for heads-up/full-screen; silent because [Haptics] owns vibration. */
    const val CHANNEL_ALARM = "alarms_v2"
    private const val ARM_PROMPT_TIMEOUT_MS = 5 * 60_000L
    const val CHANNEL_GUARD = "guard"
    const val CHANNEL_SETUP = "setup"
    private const val LEGACY_CHANNEL_ALARM = "alarm"

    const val ID_GUARD = 10
    const val ID_ALARM = 11
    const val ID_ARM_GUARD = 12
    const val ID_NOTICE = 13
    const val ID_TEST = 14
    const val ID_GUARD_STOPPED = 21

    fun ensureChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        nm.deleteNotificationChannel(LEGACY_CHANNEL_ALARM)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ALARM, context.getString(R.string.channel_alarms), NotificationManager.IMPORTANCE_HIGH).apply {
                enableVibration(false)
                setSound(null, null)
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_GUARD, context.getString(R.string.channel_guard), NotificationManager.IMPORTANCE_LOW),
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_SETUP, context.getString(R.string.channel_setup), NotificationManager.IMPORTANCE_DEFAULT).apply {
                enableVibration(false)
            },
        )
    }

    /** False on API 34+ when the user/system revoked "full-screen intents" for this app. */
    fun canUseFullScreenIntent(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 34) return true
        return context.getSystemService(NotificationManager::class.java)?.canUseFullScreenIntent() == true
    }

    fun openAppIntent(context: Context): PendingIntent = PendingIntent.getActivity(
        context, 0,
        Intent(context, WatchActivity::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun alarmScreenIntent(context: Context): PendingIntent = PendingIntent.getActivity(
        context, 1,
        Intent(context, AlarmActivity::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun ackIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, 2,
        Intent(context, AlarmAckReceiver::class.java).setAction(AlarmAckReceiver.ACTION_ACK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun alarmTitle(context: Context, level: AlarmLevel): String = context.getString(
        when (level) {
            AlarmLevel.NONE -> R.string.level_none
            AlarmLevel.NOTICE -> R.string.level_notice
            AlarmLevel.WARNING -> R.string.level_warning
            AlarmLevel.DANGER -> R.string.level_danger
            AlarmLevel.CONNECTION_LOST -> R.string.level_connection_lost
        },
    )

    /**
     * Serious alarm (WARNING/DANGER/CONNECTION_LOST): ongoing until acknowledged or cleared, with a
     * full-screen intent. Cancelled and re-posted each time so the full-screen intent fires again.
     */
    fun postAlarm(context: Context, a: ActiveAlarm) {
        ensureChannels(context)
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val title = alarmTitle(context, a.level)
        val b = NotificationCompat.Builder(context, CHANNEL_ALARM)
            .setSmallIcon(R.drawable.ic_stat_radiation)
            .setContentTitle(title)
            .setContentText(a.text.ifEmpty { title })
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setColor(levelArgb(a.level))
            .setColorized(true)
            .setWhen(a.wallMs)
            .setShowWhen(true)
            .setOngoing(true)
            .setAutoCancel(false)
            .setContentIntent(alarmScreenIntent(context))
            .addAction(R.drawable.ic_check, context.getString(R.string.action_acknowledge), ackIntent(context))
        if (canUseFullScreenIntent(context)) {
            b.setFullScreenIntent(alarmScreenIntent(context), true)
        } else {
            Log.w(TAG, "full-screen intent not allowed; alarm shown as heads-up only")
        }
        nm.cancel(ID_ALARM)
        runCatching { nm.notify(ID_ALARM, b.build()) }
            .onFailure { Log.w(TAG, "cannot post alarm notification", it) }
    }

    fun cancelAlarm(context: Context) {
        context.getSystemService(NotificationManager::class.java)?.cancel(ID_ALARM)
    }

    /** NOTICE level: heads-up only, separate from the serious alarm, times out by itself. */
    fun postNotice(context: Context, text: String, wallMs: Long) {
        ensureChannels(context)
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val title = alarmTitle(context, AlarmLevel.NOTICE)
        val n = NotificationCompat.Builder(context, CHANNEL_ALARM)
            .setSmallIcon(R.drawable.ic_stat_radiation)
            .setContentTitle(title)
            .setContentText(text.ifEmpty { title })
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setColor(levelArgb(AlarmLevel.NOTICE))
            .setWhen(wallMs)
            .setShowWhen(true)
            .setContentIntent(openAppIntent(context))
            .setAutoCancel(true)
            .setTimeoutAfter(60_000)
            .build()
        runCatching { nm.notify(ID_NOTICE, n) }.onFailure { Log.w(TAG, "cannot post notice", it) }
    }

    /**
     * The guard gave up after a very long phone silence ([app.fieldtick.wear.logic.AlarmMachine.AUTO_STOP_SILENT_MS]):
     * a heads-up that stays until dismissed, so the wearer knows phone-silent alarms are off.
     */
    fun postGuardStopped(context: Context) {
        ensureChannels(context)
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val title = context.getString(R.string.guard_auto_stopped_title)
        val n = NotificationCompat.Builder(context, CHANNEL_ALARM)
            .setSmallIcon(R.drawable.ic_stat_radiation)
            .setContentTitle(title)
            .setContentText(context.getString(R.string.guard_auto_stopped_text))
            .setStyle(NotificationCompat.BigTextStyle().bigText(context.getString(R.string.guard_auto_stopped_text)))
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setColor(levelArgb(AlarmLevel.CONNECTION_LOST))
            .setContentIntent(openAppIntent(context))
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify(ID_GUARD_STOPPED, n) }.onFailure { Log.w(TAG, "cannot post guard stopped", it) }
    }

    /** Settings test alarm: heads-up only, its own id, gone after a few seconds; no actions, no alarm screen. */
    fun postTest(context: Context, level: AlarmLevel, text: String) {
        ensureChannels(context)
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val title = context.getString(R.string.test_alarm_title, alarmTitle(context, level))
        val n = NotificationCompat.Builder(context, CHANNEL_ALARM)
            .setSmallIcon(R.drawable.ic_stat_radiation)
            .setContentTitle(title)
            .setContentText(text.ifEmpty { title })
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setColor(levelArgb(level))
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setTimeoutAfter(TEST_TIMEOUT_MS)
            .setContentIntent(openAppIntent(context))
            .build()
        runCatching { nm.notify(ID_TEST, n) }.onFailure { Log.w(TAG, "cannot post test alarm", it) }
    }

    private const val TEST_TIMEOUT_MS = 8_000L

    fun cancelNotice(context: Context) {
        context.getSystemService(NotificationManager::class.java)?.cancel(ID_NOTICE)
    }

    /**
     * The guard could not start from the background. A user tap on this notification (or its
     * action) is allowed to start the foreground service.
     */
    fun postArmGuard(context: Context, fullScreen: Boolean = false) {
        ensureChannels(context)
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (fullScreen && canUseFullScreenIntent(context)) {
            // The phone asked for the watch app (session start) and couldn't open it remotely: open it via a
            // full-screen intent (screen off) or a heads-up (screen on). The alarm channel is the high-importance
            // one; it has no sound/vibration of its own.
            val n = NotificationCompat.Builder(context, CHANNEL_ALARM)
                .setSmallIcon(R.drawable.ic_stat_radiation)
                .setContentTitle(context.getString(R.string.guard_refused_title))
                .setContentText(context.getString(R.string.guard_refused_text))
                .setStyle(NotificationCompat.BigTextStyle().bigText(context.getString(R.string.guard_refused_text)))
                .setContentIntent(openAppIntent(context))
                .setFullScreenIntent(openAppIntent(context), true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setTimeoutAfter(ARM_PROMPT_TIMEOUT_MS)
                .build()
            runCatching { nm.notify(ID_ARM_GUARD, n) }.onFailure { Log.w(TAG, "cannot post arm-guard prompt", it) }
            return
        }
        val arm = PendingIntent.getForegroundService(
            context, 3, Intent(context, WatchGuardService::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n: Notification = NotificationCompat.Builder(context, CHANNEL_SETUP)
            .setSmallIcon(R.drawable.ic_stat_radiation)
            .setContentTitle(context.getString(R.string.guard_refused_title))
            .setContentText(context.getString(R.string.guard_refused_text))
            .setStyle(NotificationCompat.BigTextStyle().bigText(context.getString(R.string.guard_refused_text)))
            .setContentIntent(openAppIntent(context))
            .addAction(R.drawable.ic_shield, context.getString(R.string.action_arm_guard), arm)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
            .build()
        runCatching { nm.notify(ID_ARM_GUARD, n) }.onFailure { Log.w(TAG, "cannot post arm-guard notification", it) }
    }

    fun cancelArmGuard(context: Context) {
        context.getSystemService(NotificationManager::class.java)?.cancel(ID_ARM_GUARD)
    }

    fun levelArgb(level: AlarmLevel): Int = when (level) {
        AlarmLevel.NONE -> 0xFF3DDC97.toInt()
        AlarmLevel.NOTICE -> 0xFFFFC531.toInt()
        AlarmLevel.WARNING -> 0xFFFF8A3D.toInt()
        AlarmLevel.DANGER -> 0xFFFF4040.toInt()
        AlarmLevel.CONNECTION_LOST -> 0xFFC9A0FF.toInt()
    }
}

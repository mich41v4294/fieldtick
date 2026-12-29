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

    /** Alarms: high importance for heads-up/full-screen (alarms only); silent because [Haptics] owns vibration. */
    const val CHANNEL_ALARM = "alarms_v2"
    private const val ARM_PROMPT_TIMEOUT_MS = 5 * 60_000L
    const val CHANNEL_GUARD = "guard"
    const val CHANNEL_SETUP = "setup"

    /**
     * Heads-up (high importance, own vibration) for non-alarm prompts such as "open FieldTick to arm the guard".
     * Never uses a full-screen intent: Google Play only allows those for alarms and calls.
     */
    const val CHANNEL_PROMPT = "prompt"
    private const val LEGACY_CHANNEL_ALARM = "alarm"

    const val ID_GUARD = 10
    const val ID_ALARM = 11
    const val ID_ARM_GUARD = 12
    const val ID_NOTICE = 13
    const val ID_TEST = 14
    const val ID_GUARD_STOPPED = 21
    const val ID_CRASH_HINT = 22

    /**
     * Application instance and locale whose channels exist already: creating them is 5 system calls, needed once
     * per process (and again after a language change, for the channel names).
     */
    @Volatile private var channelsReadyFor: String? = null

    fun ensureChannels(context: Context) {
        val key = "${System.identityHashCode(context.applicationContext ?: context)}/${context.resources.configuration.locales}"
        if (channelsReadyFor == key) return
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        nm.deleteNotificationChannel(LEGACY_CHANNEL_ALARM)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ALARM, context.getString(R.string.channel_alarms), NotificationManager.IMPORTANCE_HIGH).apply {
                description = context.getString(R.string.channel_alarms_desc)
                enableVibration(false)
                setSound(null, null)
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_GUARD, context.getString(R.string.channel_guard), NotificationManager.IMPORTANCE_LOW)
                .apply { description = context.getString(R.string.channel_guard_desc) },
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_PROMPT, context.getString(R.string.channel_prompts), NotificationManager.IMPORTANCE_HIGH)
                .apply { description = context.getString(R.string.channel_prompts_desc) },
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_SETUP, context.getString(R.string.channel_setup), NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = context.getString(R.string.channel_setup_desc)
                enableVibration(false)
            },
        )
        channelsReadyFor = key
    }

    /**
     * False on API 34+ when the user/system revoked "full-screen intents" for this app. Only genuine alarms
     * ([postAlarm]) ever use one; without the grant they degrade to a heads-up and the STATUS page offers the
     * system toggle (ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT).
     */
    fun canUseFullScreenIntent(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return true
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
     * This is the only place a full-screen intent is used (Play USE_FULL_SCREEN_INTENT policy: alarms only).
     * CONNECTION_LOST is kept here on purpose: it is the watch's own alarm for "no readings are arriving",
     * which the wearer must notice with the screen off, like a dose alarm.
     */
    fun postAlarm(context: Context, a: ActiveAlarm) {
        ensureChannels(context)
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val title = alarmTitle(context, a.level)
        val b = NotificationCompat.Builder(context, CHANNEL_ALARM)
            .setSmallIcon(R.drawable.ic_stat_radiation)
            .setContentTitle(title)
            .setContentText(app.fieldtick.wear.logic.SurfaceFormat.display(a.text.ifEmpty { title }))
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

    /**
     * "FieldTick on the watch closed unexpectedly": the records stay on the watch and the phone's Diagnostics pulls
     * them into a bug report on request. Quiet (no vibration); replaces an earlier hint instead of stacking.
     */
    fun postCrashHint(context: Context) {
        ensureChannels(context)
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val n = NotificationCompat.Builder(context, CHANNEL_SETUP)
            .setSmallIcon(R.drawable.ic_stat_radiation)
            .setContentTitle(context.getString(R.string.crash_hint_title))
            .setContentText(context.getString(R.string.crash_hint_text))
            .setStyle(NotificationCompat.BigTextStyle().bigText(context.getString(R.string.crash_hint_text)))
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppIntent(context))
            .build()
        runCatching { nm.notify(ID_CRASH_HINT, n) }.onFailure { Log.w(TAG, "cannot post crash hint", it) }
    }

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
        if (fullScreen) {
            // The phone asked for the watch app (session start) and couldn't open it remotely. This is a
            // reminder, not an alarm, so: a plain high-priority heads-up (no full-screen intent) plus a haptic
            // buzz from the caller. Tapping it opens the app.
            val n = NotificationCompat.Builder(context, CHANNEL_PROMPT)
                .setSmallIcon(R.drawable.ic_stat_radiation)
                .setContentTitle(context.getString(R.string.guard_refused_title))
                .setContentText(context.getString(R.string.guard_refused_text))
                .setStyle(NotificationCompat.BigTextStyle().bigText(context.getString(R.string.guard_refused_text)))
                .setContentIntent(openAppIntent(context))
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

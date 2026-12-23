package app.fieldtick.wear

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.wear.ongoing.OngoingActivity
import androidx.wear.ongoing.Status
import app.fieldtick.wearbridge.AlarmLevel
import app.fieldtick.wearbridge.AlarmMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Watch-side guard that runs while the phone reports an active session, independent of the
 * watch UI being visible: it vibrates when the phone goes silent (phone app killed, Bluetooth
 * dropped, out of range) and shows an Ongoing Activity so the reading is one tap away.
 */
class WatchGuardService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        WatchNotifications.ensureChannels(this)
        val builder = guardNotification("Monitoring")
        OngoingActivity.Builder(applicationContext, NOTIF_ID, builder)
            .setStaticIcon(R.drawable.ic_stat_radiation)
            .setTouchIntent(openApp(this))
            .setStatus(Status.Builder().addTemplate("FieldTick").build())
            .build()
            .apply(applicationContext)
        try {
            if (android.os.Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIF_ID, builder.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIF_ID, builder.build())
            }
        } catch (e: Exception) {
            Log.w("FieldTick", "guard cannot start in foreground", e)
            stopSelf()
            return
        }
        scope.launch { watch() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY

    private suspend fun watch() {
        var lastSilentAlarm = 0L
        while (scope.isActive) {
            delay(1_000)
            val f = LiveStore.frame.value
            if (!LiveStore.armed) { stopSelf(); return }
            val age = SystemClock.elapsedRealtime() - LiveStore.receivedAtElapsed
            val text = if (age > SILENT_MS) "Phone silent ${age / 1000}s" else f?.let {
                String.format(Locale.ROOT, "%.3f µSv/h · %d cps", it.doseRateMicroSvH, it.cps.toInt())
            } ?: "Monitoring"
            getSystemService(NotificationManager::class.java).notify(NOTIF_ID, guardNotification(text).build())
            if (age > SILENT_MS && SystemClock.elapsedRealtime() - lastSilentAlarm > REPEAT_MS) {
                lastSilentAlarm = SystemClock.elapsedRealtime()
                Haptics.play(this, AlarmLevel.CONNECTION_LOST)
                postAlarm(this, AlarmMessage(AlarmLevel.CONNECTION_LOST, "No data from phone"))
            }
        }
    }

    private fun guardNotification(text: String) = NotificationCompat.Builder(this, WatchNotifications.CHANNEL_GUARD)
        .setSmallIcon(R.drawable.ic_stat_radiation)
        .setContentTitle("FieldTick")
        .setContentText(text)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setCategory(NotificationCompat.CATEGORY_SERVICE)
        .setContentIntent(openApp(this))

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val NOTIF_ID = 10
        private const val ALARM_ID = 11
        const val SILENT_MS = 15_000L
        const val REPEAT_MS = 30_000L

        fun tryStart(context: Context) {
            try {
                context.startForegroundService(context.startGuardIntent())
            } catch (e: Exception) {
                // Background start can be refused; opening the watch app starts it instead.
                Log.w("FieldTick", "guard start refused: ${e.message}")
            }
        }

        fun postAlarm(context: Context, a: AlarmMessage) {
            WatchNotifications.ensureChannels(context)
            val nm = context.getSystemService(NotificationManager::class.java)
            if (a.level == AlarmLevel.NONE) { nm.cancel(ALARM_ID); return }
            val n: Notification = NotificationCompat.Builder(context, WatchNotifications.CHANNEL_ALARM)
                .setSmallIcon(R.drawable.ic_stat_radiation)
                .setContentTitle(a.text)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(openApp(context))
                .build()
            runCatching { nm.notify(ALARM_ID, n) }
        }

        private fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
            context, 0, Intent(context, WatchActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
    }
}

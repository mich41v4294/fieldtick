package app.fieldtick.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import app.fieldtick.FieldTickApp
import app.fieldtick.MainActivity
import app.fieldtick.R
import app.fieldtick.app
import app.fieldtick.session.SessionState
import app.fieldtick.wear.WearBridge
import app.fieldtick.wearbridge.AlarmLevel
import app.fieldtick.wearbridge.AlarmMessage
import app.fieldtick.wearbridge.LinkState
import app.fieldtick.wearbridge.LiveFrame
import app.fieldtick.wearbridge.WatchAction
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

/**
 * Foreground service (type connectedDevice) that keeps the detector session alive with the
 * screen off (partial wake lock), keeps the ongoing notification current and relays
 * readings/alarms to the watch.
 */
class RadiacodeService : LifecycleService() {

    private var wakeLock: PowerManager.WakeLock? = null
    private val loops = mutableListOf<Job>()
    private var started = false

    override fun onCreate() {
        super.onCreate()
        started = try {
            ServiceCompat.startForeground(this, NOTIF_ID, buildNotification(app.session.state.value), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            true
        } catch (e: Exception) {
            // e.g. ForegroundServiceStartNotAllowedException after a background restart, or a revoked
            // Bluetooth permission. Tell the user instead of crash-looping.
            app.session.log("cannot start foreground service: ${e.message}")
            postAlarmNotification("FieldTick stopped — tap to resume monitoring")
            false
        }
        if (!started) { stopSelf(); return }

        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FieldTick:session")
            .apply { setReferenceCounted(false); acquire(MAX_SESSION_MS) }

        val session = app.session
        WearBridge.onWatchAction = { a: Int -> session.log("watch action: ${WatchAction.entries.getOrNull(a)}") }

        loops += lifecycleScope.launch {
            // Alarms: local notification first, then the watch. Every change is delivered (no collectLatest).
            session.state.distinctUntilChangedBy { it.alarm }.drop(1).collect { s -> onAlarmChanged(s) }
        }
        loops += lifecycleScope.launch {
            // 1 Hz ongoing notification refresh (notifications are rate limited).
            while (isActive) {
                notifySafely(NOTIF_ID, buildNotification(session.state.value))
                delay(1_000)
            }
        }
        loops += lifecycleScope.launch {
            // 1 Hz watch relay, independent so a slow Data Layer can't freeze the notification.
            while (isActive) {
                val s = session.state.value
                if (s.link != LinkState.DISCONNECTED) withTimeoutOrNull(2_000) { app.wear.sendLive(s.toFrame()) }
                delay(1_000)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (!started) return START_NOT_STICKY
        when (intent?.action) {
            ACTION_STOP -> {
                loops.forEach { it.cancel() }
                app.session.stop()
                // Tell the watch the session ended so it disarms its own watchdog.
                val final = app.session.state.value.toFrame()
                app.appScope.launch { withTimeoutOrNull(3_000) { app.wear.sendLive(final) } }
                NotificationManagerCompat.from(this).cancel(ALARM_NOTIF_ID)
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            else -> {
                val target = app.savedTarget()
                if (target != null && !app.session.isActive) app.session.start(target)
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        loops.forEach { it.cancel() }
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        NotificationManagerCompat.from(this).cancel(NOTIF_ID)
        super.onDestroy()
    }

    private suspend fun onAlarmChanged(s: SessionState) {
        val text = alarmText(s)
        if (text == null) {
            NotificationManagerCompat.from(this).cancel(ALARM_NOTIF_ID)
        } else {
            postAlarmNotification(text)
        }
        withTimeoutOrNull(3_000) { app.wear.sendAlarm(AlarmMessage(s.alarm, text ?: "Back to normal")) }
    }

    private fun postAlarmNotification(text: String) {
        val n = NotificationCompat.Builder(this, FieldTickApp.CHANNEL_ALARM)
            .setSmallIcon(R.drawable.ic_stat_radiation)
            .setContentTitle(text)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(openApp())
            .build()
        notifySafely(ALARM_NOTIF_ID, n)
    }

    @SuppressLint("MissingPermission") // checked explicitly below
    private fun notifySafely(id: Int, n: Notification) {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        try { NotificationManagerCompat.from(this).notify(id, n) } catch (_: SecurityException) { }
    }

    private fun alarmText(s: SessionState): String? {
        val dr = s.reading?.doseRateMicroSvH?.let { formatDose(it) }
        return when (s.alarm) {
            AlarmLevel.NONE -> null
            AlarmLevel.NOTICE -> "Elevated: $dr µSv/h"
            AlarmLevel.WARNING -> "High: $dr µSv/h"
            AlarmLevel.DANGER -> "DANGER: $dr µSv/h"
            AlarmLevel.CONNECTION_LOST -> "Detector connection lost"
        }
    }

    private fun buildNotification(s: SessionState): Notification {
        val r = s.reading
        val (title, chip) = when {
            s.link == LinkState.CONNECTED && r != null ->
                "${formatDose(r.doseRateMicroSvH)} µSv/h · ${r.cps.toInt()} cps" to formatDose(r.doseRateMicroSvH)
            s.alarm == AlarmLevel.CONNECTION_LOST -> "Detector connection LOST" to "LOST"
            s.link == LinkState.NO_DATA -> "No data from detector" to "NO DATA"
            s.link == LinkState.RECONNECTING -> "Reconnecting…" to "…"
            s.link == LinkState.CONNECTING -> "Connecting…" to "…"
            else -> "Detector disconnected" to "OFF"
        }
        val stop = PendingIntent.getService(
            this, 1, Intent(this, RadiacodeService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        val b = NotificationCompat.Builder(this, FieldTickApp.CHANNEL_LIVE)
            .setSmallIcon(R.drawable.ic_stat_radiation)
            .setContentTitle(title)
            .setContentText(s.identity?.serial ?: "FieldTick")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(openApp())
            .addAction(0, "Stop", stop)
        if (Build.VERSION.SDK_INT >= 36) {
            // Android 16+ Live Update: status-bar chip, kept even (especially) when the link is in trouble.
            b.setRequestPromotedOngoing(true)
            b.setShortCriticalText(chip)
        }
        return b.build()
    }

    private fun openApp() = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE,
    )

    private fun SessionState.toFrame() = LiveFrame(
        timestampMs = reading?.receivedAtMs ?: 0,
        doseRateMicroSvH = reading?.doseRateMicroSvH?.toFloat() ?: Float.NaN,
        cps = reading?.cps?.toFloat() ?: Float.NaN,
        cpsErrPct = reading?.cpsErrPct?.toFloat() ?: Float.NaN,
        backgroundRatio = Float.NaN,
        link = link,
        alarm = alarm,
        deviceBatteryPct = batteryPct,
        muted = false,
    )

    companion object {
        const val NOTIF_ID = 1
        const val ALARM_NOTIF_ID = 2
        const val ACTION_STOP = "app.fieldtick.STOP"
        /** Safety cap for the CPU wake lock (sessions are ~4 h). */
        const val MAX_SESSION_MS = 10 * 60 * 60 * 1000L

        fun start(context: Context) {
            context.startForegroundService(Intent(context, RadiacodeService::class.java))
        }

        fun stop(context: Context) {
            context.startService(Intent(context, RadiacodeService::class.java).setAction(ACTION_STOP))
        }
    }
}

fun formatDose(uSvH: Double): String = when {
    uSvH.isNaN() -> "–"
    uSvH < 1 -> String.format(Locale.ROOT, "%.3f", uSvH)
    uSvH < 10 -> String.format(Locale.ROOT, "%.2f", uSvH)
    uSvH < 100 -> String.format(Locale.ROOT, "%.1f", uSvH)
    else -> String.format(Locale.ROOT, "%.0f", uSvH)
}

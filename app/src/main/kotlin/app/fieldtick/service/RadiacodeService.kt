package app.fieldtick.service

import app.fieldtick.model.coroutines.runCatchingCancellable
import app.fieldtick.session.SurveyResumeNotice
import android.Manifest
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
import app.fieldtick.notify.NotificationChannels
import app.fieldtick.app
import app.fieldtick.engine.AudioProblem
import app.fieldtick.engine.SurveyState
import app.fieldtick.engine.WatchProblem
import app.fieldtick.engine.android.AndroidAlarmNotifier
import app.fieldtick.live.LiveFormat
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.DisplayConfig
import app.fieldtick.model.HeroValue
import app.fieldtick.model.LinkState
import app.fieldtick.session.autoResumeAllowed
import app.fieldtick.widget.WidgetUpdater
import app.fieldtick.wear.WearBridge
import app.fieldtick.wearbridge.GuardStatus
import app.fieldtick.wearbridge.WearPaths
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale
import app.fieldtick.notify.AlarmVibration

/**
 * Foreground service that owns a survey: keeps the process (and the CPU, via a partial wake lock) alive
 * with the screen off, holds the FGS types the survey needs, and shows the ongoing notification with
 * an Android 16+ Live Update chip. All survey logic lives in [app.fieldtick.engine.SurveyEngine].
 *
 * FGS types: `connectedDevice` always; `location` additionally when fine location is granted **and** the
 * start came from a visible activity/user action ([EXTRA_USER_VISIBLE]) — Android forbids the location
 * type from background starts (sticky restart, CompanionDeviceManager presence) without background location.
 * If adding it fails, the service degrades to `connectedDevice` (GPS then only works while the app is visible).
 */
class RadiacodeService : LifecycleService() {

    private var wakeLock: PowerManager.WakeLock? = null
    private var notifJob: Job? = null
    private var inForeground = false
    private var locationTypeHeld = false
    private var microphoneTypeHeld = false
    private val stopGate = StopGate()
    /** Publishes the survey picture for the home-screen widget and Quick Settings tiles (throttled; see WidgetPushPolicy). */
    private val widgetUpdater by lazy { WidgetUpdater(this) }
    /** The newest start id delivered (every command, whatever its action). */
    private var latestStartId = 0

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        latestStartId = startId
        val engine = app.graph.engine
        when (intent?.action) {
            ACTION_STOP -> {
                stopSurvey()
                return START_NOT_STICKY
            }
            ACTION_ACK -> {
                AlarmVibration.cancel(this) // the high-alarm pattern plays a few times: stop it on Acknowledge
                engine.acknowledgeAlarms()
            }
            ACTION_TOGGLE_MUTE -> engine.toggleMute()
            ACTION_MARK_FIND -> lifecycleScope.launch {
                runCatchingCancellable { app.graph.commands.markFind() }
                    .onFailure { app.graph.session.log("notification find failed: ${it.message}") }
            }
            else -> {
                // A survey start: a stop still finishing must not take the service down after it.
                stopGate.onStartRequested()
                val userVisible = intent?.getBooleanExtra(EXTRA_USER_VISIBLE, false) == true
                val target = app.savedTarget()
                // A remembered driver simulator must not resurrect after developer mode was turned
                // off (developer mode is the only UI that exposes simulator drivers). On a sticky
                // restart the synced flag can briefly lag the pref; the safe failure is to skip.
                if (target == null || !target.autoResumeAllowed(app.graph.developerMode)) {
                    engine.stopSurvey()
                    abortStart()
                    return START_NOT_STICKY
                }
                app.graph.integrations.start()
                val isAudio = target is app.fieldtick.session.Target.Audio
                if (!goForeground(userVisible, isAudio)) {
                    abortStart()
                    return START_NOT_STICKY
                }
                engine.startSurvey(target, userVisible)
                // A null intent is the system restarting the service after it killed the process: tell the user once.
                if (intent == null) SurveyResumeNotice.onStickyRestart()
                return START_STICKY
            }
        }
        // Every command can be the one that lets a completed stop finish. In particular, mute/find commands
        // must not leave a foreground service alive after its survey has already ended.
        maybeFinishStop()
        if (!inForeground) stopSelf()
        return if (inForeground) START_STICKY else START_NOT_STICKY
    }

    /**
     * A start that was issued with startForegroundService() must call startForeground() within seconds even when the
     * service then decides not to run, or the system kills the app (ForegroundServiceDidNotStartInTimeException).
     * Enters a brief foreground state with the plain notification, then stops.
     */
    private fun abortStart() {
        if (!inForeground) {
            runCatching {
                ServiceCompat.startForeground(
                    this, NOTIF_ID, buildNotification(app.graph.state.value),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
                )
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            }
        }
        stopSelf()
    }

    /** Enters (or updates) the foreground state with the types this start is allowed to use. */
    private fun goForeground(userVisible: Boolean, isAudio: Boolean): Boolean {
        val plan = ForegroundTypePlan.decide(
            userVisible = userVisible, isAudio = isAudio,
            fineLocation = hasFineLocation(), recordAudio = hasRecordAudio(),
            locationHeld = locationTypeHeld, microphoneHeld = microphoneTypeHeld,
        )
        if (plan == null) {
            app.graph.session.log("audio FGS requires foreground start and RECORD_AUDIO permission")
            return false
        }
        val location = plan.location
        val wantMicrophone = plan.microphone
        val base = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or
            if (wantMicrophone) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
        val n = buildNotification(app.graph.state.value)
        if (location) {
            try {
                ServiceCompat.startForeground(this, NOTIF_ID, n, base or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
                onForeground(locationType = true, microphoneType = wantMicrophone)
                return true
            } catch (e: Exception) {
                app.graph.session.log("location FGS type refused (${e.javaClass.simpleName}); GPS only while visible")
            }
        }
        return try {
            ServiceCompat.startForeground(this, NOTIF_ID, n, base)
            onForeground(locationType = false, microphoneType = wantMicrophone)
            true
        } catch (e: Exception) {
            // e.g. ForegroundServiceStartNotAllowedException after a background restart, or a revoked
            // Bluetooth/microphone permission. Tell the user instead of crash-looping.
            app.graph.session.log("cannot start foreground service: ${e.message}")
            if (!inForeground) {
                val tap = AndroidAlarmNotifier.openApp(this)
                AndroidAlarmNotifier.notifySafely(
                    this, AndroidAlarmNotifier.ALARM_NOTIF_ID,
                    NotificationCompat.Builder(this, NotificationChannels.CONNECTION)
                        .setSmallIcon(R.drawable.ic_stat_radiation)
                        .setContentTitle(getString(R.string.ft_notif_stopped))
                        .setCategory(NotificationCompat.CATEGORY_ERROR)
                        .setAutoCancel(true)
                        .setContentIntent(tap)
                        .build(),
                )
            }
            inForeground
        }
    }

    private fun onForeground(locationType: Boolean, microphoneType: Boolean) {
        locationTypeHeld = locationType
        microphoneTypeHeld = microphoneType
        app.graph.engine.setLocationBackgroundCapable(locationType)
        if (inForeground) return
        inForeground = true
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FieldTick:session")
            .apply { setReferenceCounted(false); acquire(MAX_SESSION_MS) }
        val renewal = WakeLockRenewal(WAKELOCK_RENEW_MS, android.os.SystemClock.elapsedRealtime())
        notifJob = lifecycleScope.launch {
            // The reading follows the user's display choice (hero value and dose-rate unit), like the Live screen.
            launch { runCatchingCancellable { app.graph.settings.collect { display = it.display } } }
            // 1 Hz ongoing notification refresh (notifications are rate limited).
            while (isActive) {
                val s = app.graph.state.value
                AndroidAlarmNotifier.notifySafely(this@RadiacodeService, NOTIF_ID, buildNotification(s))
                runCatchingCancellable { widgetUpdater.onState(s, display, resources.configuration.locales[0] ?: Locale.getDefault()) }
                // The wake lock's timeout is only a leak cap: renew it while a survey runs.
                if (renewal.due(android.os.SystemClock.elapsedRealtime(), s.isRunning)) {
                    runCatching { wakeLock?.acquire(MAX_SESSION_MS) }
                }
                delay(1_000)
            }
        }
    }

    private fun hasFineLocation() =
        checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun hasRecordAudio() =
        checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun stopSurvey() {
        // A stop from the notification is a user decision: don't let CDM presence restart the survey.
        app.autoResume = false
        // Keep the foreground state (and the wake lock) until the engine has finished the recording and
        // delivered the session-ended frame to the watch — otherwise the CPU may freeze mid-way and the
        // watch raises a false "phone silent" alarm.
        stopGate.onStopRequested()
        val job = app.graph.engine.stopSurvey()
        job.invokeOnCompletion {
            mainHandler.post {
                stopGate.onStopCompleted()
                maybeFinishStop()
            }
        }
    }

    /**
     * Ends the service after a completed survey stop, unless a survey start arrived meanwhile. Uses the newest
     * delivered start id: a command issued but not delivered yet makes stopSelfResult fail, and its delivery
     * calls this again (an acknowledgement) or keeps the service (a start) — see [StopGate].
     */
    private fun maybeFinishStop() {
        if (!stopGate.shouldFinish(app.graph.engine.isRunning)) return
        if (stopSelfResult(latestStartId)) {
            stopGate.onFinished()
            notifJob?.cancel()
            app.graph.appScope.launch { runCatchingCancellable { widgetUpdater.onStopped() } }
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            inForeground = false
        }
    }

    private val mainHandler by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }

    override fun onDestroy() {
        // A destroyed FGS must not leave a survey running without its foreground service. The engine owns the
        // stop job (including recording finalisation and the final watch frame); presence/start paths can then
        // start a fresh service when auto-resume is still enabled.
        if (app.graph.engine.isRunning) app.graph.engine.stopSurvey()
        notifJob?.cancel()
        // The service is going away: the widget and tiles must not keep showing a running survey.
        app.graph.appScope.launch { runCatchingCancellable { widgetUpdater.onStopped() } }
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        NotificationManagerCompat.from(this).cancel(NOTIF_ID)
        app.graph.engine.setLocationBackgroundCapable(false)
        super.onDestroy()
    }

    @Volatile private var display = DisplayConfig()

    private fun buildNotification(s: SurveyState): Notification {
        val r = s.reading
        val link = s.link.state
        val (title, chip) = when {
            s.alarms.level == AlarmLevel.CONNECTION_LOST -> getString(R.string.ft_notif_connection_lost) to getString(R.string.ft_notif_chip_lost)
            // A reading older than the no-data warning is never shown as the current value.
            link == LinkState.CONNECTED && r != null && !s.link.readingStale ->
                notificationReading(r.doseRateMicroSvH, r.cps, r.smoothedRatio, display, resources.configuration.locales[0] ?: Locale.getDefault())
            link == LinkState.NO_DATA || s.link.readingStale -> getString(R.string.ft_notif_no_data) to getString(R.string.ft_notif_chip_no_data)
            link == LinkState.RECONNECTING -> getString(R.string.ft_notif_reconnecting) to "…"
            link == LinkState.CONNECTING -> getString(R.string.ft_notif_connecting) to "…"
            else -> getString(R.string.ft_notif_disconnected) to getString(R.string.ft_notif_chip_off)
        }
        val sub = notificationSubtitle(
            s,
            audioOffText = getString(R.string.ft_notif_audio_off),
            watchLostText = getString(R.string.ft_notif_watch_lost),
            watchGuardOffText = getString(R.string.ft_notif_watch_guard_off),
            recordingText = getString(R.string.ft_notif_recording),
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, RadiacodeService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        val mute = PendingIntent.getService(
            this, 4, Intent(this, RadiacodeService::class.java).setAction(ACTION_TOGGLE_MUTE), PendingIntent.FLAG_IMMUTABLE,
        )
        val find = PendingIntent.getService(
            this, 5, Intent(this, RadiacodeService::class.java).setAction(ACTION_MARK_FIND), PendingIntent.FLAG_IMMUTABLE,
        )
        val b = NotificationCompat.Builder(this, FieldTickApp.CHANNEL_LIVE)
            .setSmallIcon(R.drawable.ic_stat_radiation)
            .setContentTitle(title)
            .setContentText(sub.ifBlank { getString(R.string.app_name) })
            // Group mode: calm sync line under the reading while an outing runs ("Group X: 3 of 4 nearby").
            .apply { app.graph.groupNotificationLine.value?.let { setSubText(it) } }
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(AndroidAlarmNotifier.openApp(this))
            .addAction(0, getString(R.string.ft_notif_stop), stop)
            .addAction(0, getString(if (s.audio.muted) R.string.ft_notif_unmute else R.string.ft_notif_mute), mute)
            .addAction(0, getString(R.string.ft_notif_mark_find), find)
        if (s.audio.backgroundAudioBlocked || s.health.audio == AudioProblem.OUTPUT_DEAD) {
            // Via the activity: audio (and the location FGS type) may only start from a visible context. Also
            // restarts an output that died.
            val enable = PendingIntent.getActivity(
                this, 3,
                MainActivity.openLiveIntent(this).setAction(ACTION_ENABLE_AUDIO),
                PendingIntent.FLAG_IMMUTABLE,
            )
            b.addAction(0, getString(R.string.ft_notif_enable_audio), enable)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            // Android 16+ Live Update: status-bar chip, kept even (especially) when the link is in trouble.
            b.setRequestPromotedOngoing(true)
            b.setShortCriticalText(chip)
        }
        b.surveyWatchBridging(WearBridge.guardFlow.value?.status)
        return b.build()
    }

    companion object {
        const val NOTIF_ID = 1
        const val ACTION_STOP = "app.fieldtick.STOP"
        const val ACTION_ACK = "app.fieldtick.ACK_ALARMS"
        const val ACTION_TOGGLE_MUTE = "app.fieldtick.TOGGLE_MUTE"
        const val ACTION_MARK_FIND = "app.fieldtick.MARK_FIND"
        /** Activity action (from the notification): enable audio for a background-started survey. */
        const val ACTION_ENABLE_AUDIO = "app.fieldtick.ENABLE_AUDIO"
        /** The start comes from a visible activity or a user action (location type + audio allowed). */
        const val EXTRA_USER_VISIBLE = "app.fieldtick.USER_VISIBLE"
        /** Safety cap for the CPU wake lock (sessions are ~4 h); renewed every [WAKELOCK_RENEW_MS] while a survey runs. */
        const val MAX_SESSION_MS = 10 * 60 * 60 * 1000L
        const val WAKELOCK_RENEW_MS = 60 * 60 * 1000L

        /** Throws (e.g. ForegroundServiceStartNotAllowedException) when not allowed from the current state. */
        fun start(context: Context, userVisible: Boolean) {
            context.startForegroundService(
                Intent(context, RadiacodeService::class.java).putExtra(EXTRA_USER_VISIBLE, userVisible),
            )
        }

        fun stop(context: Context) {
            try {
                context.startService(Intent(context, RadiacodeService::class.java).setAction(ACTION_STOP))
            } catch (e: IllegalStateException) {
                // Background start not allowed (the service isn't running): stop the engine directly.
                context.app.graph.engine.stopSurvey()
            }
        }
    }
}

/**
 * Keeps the survey notification off a watch that runs the FieldTick watch app, which shows the same live value in
 * its own guard notification (Ongoing Activity). Live Updates are bridged to Wear OS although they are ongoing, so
 * the wrist would otherwise show two notifications that update every second.
 *
 * - The bridge tag lets the watch app switch bridging off for this notification only (`BridgingConfig` on the
 *   watch). A watch without the app has no such config: the notification is bridged as before.
 * - While the watch reports its guard running, the notification is also local-only, for bridges that ignore
 *   bridge tags.
 *
 * Alarms are separate notifications ([AndroidAlarmNotifier]) with their own bridging rule and are not affected.
 */
internal fun NotificationCompat.Builder.surveyWatchBridging(watchGuard: GuardStatus?): NotificationCompat.Builder =
    extend(NotificationCompat.WearableExtender().setBridgeTag(WearPaths.SURVEY_NOTIFICATION_BRIDGE_TAG))
        .setLocalOnly(surveyNotificationLocalOnly(watchGuard))

/** The watch's own guard notification is up (see [surveyWatchBridging]). */
internal fun surveyNotificationLocalOnly(watchGuard: GuardStatus?): Boolean = watchGuard == GuardStatus.RUNNING

/**
 * Status details for the ongoing notification. The detector serial is intentionally not an input:
 * this notification can be visible on the lock screen and should not expose the device identity.
 */
internal fun notificationSubtitle(
    s: SurveyState,
    audioOffText: String,
    watchLostText: String,
    watchGuardOffText: String,
    recordingText: String,
): String = buildList {
    if (s.alarms.level != AlarmLevel.NONE) s.alarms.top?.let { add(it.text) }
    // Silent failures of the outputs the user relies on with the phone in the pocket (see HealthInfo).
    if (s.health.audio != null) add(audioOffText)
    when (s.health.watch) {
        WatchProblem.NOT_CONNECTED -> add(watchLostText)
        WatchProblem.GUARD_NOT_ARMED -> add(watchGuardOffText)
        null -> Unit
    }
    if (s.recording.active) add(recordingText)
}.joinToString(" · ")

/**
 * Ongoing-notification title and Live Update chip for a reading: the hero value first, in the chosen unit and
 * the app's locale (decimal comma in Czech), e.g. "0,21 µSv/h · 16,0 cps · ×0,5" and chip "0,21".
 */
internal fun notificationReading(
    doseRateMicroSvH: Double,
    cps: Double,
    ratio: Double?,
    display: DisplayConfig,
    locale: Locale,
): Pair<String, String> {
    val dose = LiveFormat.doseRateText(doseRateMicroSvH, display.doseRateUnit, locale)
    val rate = LiveFormat.cps(cps, locale) + "\u00A0cps"
    val ratioText = ratio?.let { " · " + LiveFormat.ratio(it, locale) } ?: ""
    return if (display.hero == HeroValue.CPS) {
        "$rate · $dose$ratioText" to LiveFormat.cps(cps, locale)
    } else {
        "$dose · $rate$ratioText" to LiveFormat.doseRate(doseRateMicroSvH, display.doseRateUnit, locale)
    }
}

/** A dose-rate number (µSv/h, no unit) for the developer screens: the shared three-significant-digit rule. */
fun formatDose(uSvH: Double): String = app.fieldtick.model.DoseFormat.significant(uSvH, Locale.ROOT)

fun formatRatio(r: Double): String = when {
    !r.isFinite() -> "–"
    r < 10 -> String.format(Locale.ROOT, "%.1f", r)
    else -> String.format(Locale.ROOT, "%.0f", r)
}

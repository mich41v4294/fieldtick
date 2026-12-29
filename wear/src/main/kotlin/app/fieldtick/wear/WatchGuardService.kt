package app.fieldtick.wear

import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.wear.ongoing.OngoingActivity
import androidx.wear.ongoing.Status
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.UnitFormat
import app.fieldtick.wear.logic.AlarmMachine
import app.fieldtick.wear.audio.WatchAudio
import app.fieldtick.wear.logic.AlarmPolicy
import app.fieldtick.wear.logic.Fmt
import app.fieldtick.wear.logic.Freshness
import app.fieldtick.wear.logic.FreshnessRules
import app.fieldtick.wear.logic.HapticGeigerRate
import app.fieldtick.wear.logic.StatusThrottle
import app.fieldtick.wearbridge.WearPaths
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Watch-side guard that runs while the phone reports an active session, independent of the
 * watch UI being visible:
 *  - vibrates and raises a full-screen alarm when the phone goes silent (app killed, Bluetooth
 *    dropped, out of range), repeating every 30 s until acknowledged;
 *  - repeats unacknowledged WARNING/DANGER alarms from the phone;
 *  - shows an Ongoing Activity with the live value, one tap from the watch face;
 *  - drives the optional haptic Geiger.
 */
class WatchGuardService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var ongoing: OngoingActivity? = null
    private var builder: NotificationCompat.Builder? = null

    /**
     * Guards [builder]: [publishStatus] runs on a Default-dispatcher thread every second while [onStartCommand] (main
     * thread) rebuilds the same notification for startForeground(). NotificationCompat.Builder is not thread safe.
     */
    private val builderLock = Any()
    private val throttle = StatusThrottle(STATUS_MIN_INTERVAL_MS)
    private var wakeLock: PowerManager.WakeLock? = null
    private val powerManager by lazy { getSystemService(PowerManager::class.java) }
    @Volatile private var lastStartId = 0
    private val capabilityListener = CapabilityClient.OnCapabilityChangedListener { PhoneLink.onCapability(it) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        WatchNotifications.ensureChannels(this)
        val initial = getString(R.string.guard_status_monitoring)
        val b = guardNotification(initial)
        val oa = OngoingActivity.Builder(applicationContext, WatchNotifications.ID_GUARD, b)
            .setStaticIcon(R.drawable.ic_stat_radiation)
            .setTouchIntent(WatchNotifications.openAppIntent(this))
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setTitle(getString(R.string.app_name))
            .setStatus(status(initial))
            .build()
        oa.apply(applicationContext)
        builder = b
        ongoing = oa
        if (!enterForeground()) {
            builder = null
            stopSelf()
            return
        }
        LiveStore.guardState.value = GuardState.RUNNING
        WatchNotifications.cancelArmGuard(this)
        Log.i(TAG, "guard armed")
        // CPU must keep running while the phone is silent, or the "phone lost" alarm can't fire.
        wakeLock = getSystemService(PowerManager::class.java)
            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FieldTick:guard")
            ?.apply { setReferenceCounted(false); acquire(WAKELOCK_TIMEOUT_MS) }
        runCatching {
            Wearable.getCapabilityClient(this).addListener(capabilityListener, WearPaths.PHONE_CAPABILITY)
        }.onFailure { Log.w(TAG, "capability listener failed", it) }
        scope.launch { PhoneLink.refresh(applicationContext) }
        scope.launch { watch() }
        scope.launch { geiger() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        // Every startForegroundService() must be answered with startForeground() (idempotent).
        if (builder != null) enterForeground()
        return START_NOT_STICKY
    }

    private fun enterForeground(): Boolean {
        val b = builder ?: return false
        return try {
            val notification = synchronized(builderLock) { b.build() }
            ServiceCompat.startForeground(
                this, WatchNotifications.ID_GUARD, notification,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0,
            )
            true
        } catch (e: Exception) {
            Log.w(TAG, "guard start refused (startForeground): ${e.javaClass.simpleName}: ${e.message}")
            onRefused(this)
            false
        }
    }

    private suspend fun watch() {
        var lastWakeRenew = SystemClock.elapsedRealtime()
        while (scope.isActive) {
            delay(1_000)
            val now = SystemClock.elapsedRealtime()
            if (!LiveStore.armed) {
                Log.i(TAG, "guard disarmed (session ended or stopped)")
                if (stopGuard()) return
                continue // a new start arrived meanwhile: keep guarding
            }
            if (now - lastWakeRenew > WAKELOCK_TIMEOUT_MS / 2) {
                wakeLock?.acquire(WAKELOCK_TIMEOUT_MS)
                lastWakeRenew = now
            }
            val age = LiveStore.ageMs(now)
            val lost = LiveStore.phoneLost(now)
            if (lost) {
                // Once per silent episode; an acknowledged one is only snoozed (AlarmMachine.LOCAL_SNOOZE_MS).
                AlarmCenter.onPhoneLost(this)
                if (AlarmMachine.shouldAutoStop(age)) {
                    // Session probably ended out of range (final DISCONNECTED frame never arrived). Never silently:
                    // a distinct final buzz and a notification that stays.
                    Log.i(TAG, "guard auto-stopped: phone silent ${age / 1000}s")
                    LiveStore.disarm(GuardState.AUTO_STOPPED)
                    AlarmCenter.onSessionEnded(this)
                    Haptics.playGuardStopped(this)
                    WatchNotifications.postGuardStopped(this)
                    continue
                }
            }
            val active = AlarmCenter.active.value
            if (active != null && AlarmPolicy.shouldRepeat(active.level, active.acked, AlarmCenter.lastBuzzElapsed, now)) {
                AlarmCenter.buzz(this, active.level)
                runCatching { WatchAudio.onAlarmRepeat(this, active.level) }
                // Re-fire the full-screen intent in case the alarm screen was left or timed out.
                if (!AlarmActivity.visible) AlarmCenter.reshow(this)
            }
            val (text, kind) = statusText(age, lost)
            publishStatus(text, kind, now)
            runCatching { WatchAudio.onSecond(this) }.onFailure { Log.w(TAG, "watch audio failed", it) }
        }
    }

    /** What the guard notification says. Kinds are posted at once when they change (see [StatusThrottle]). */
    private enum class StatusKind { SILENT, VALUE, DETECTOR_OFFLINE, MONITORING }

    private fun statusText(age: Long, lost: Boolean): Pair<String, StatusKind> {
        if (lost) return getString(R.string.guard_status_silent, UnitFormat.age(age)) to StatusKind.SILENT
        val f = LiveStore.frame ?: return getString(R.string.guard_status_monitoring) to StatusKind.MONITORING
        return when (FreshnessRules.classify(f.link, age, readingAgeMs = LiveStore.readingAgeMs())) {
            Freshness.LIVE, Freshness.LAGGING ->
                getString(R.string.guard_status_value, app.fieldtick.wear.logic.SurfaceFormat.rate(f.doseRateMicroSvH).toString().replace(' ', '\u00A0'), Fmt.cps(f.cps)) to
                    StatusKind.VALUE
            Freshness.DETECTOR_OFFLINE -> getString(R.string.guard_status_detector_offline) to StatusKind.DETECTOR_OFFLINE
            else -> getString(R.string.guard_status_monitoring) to StatusKind.MONITORING
        }
    }

    private fun publishStatus(text: String, kind: StatusKind, now: Long) {
        // The text is read in the notification shade or recents, i.e. with the screen on: with it off, a new value is
        // re-posted once a minute instead of every 5 s (less system UI and watch-face work); the first tick after the
        // screen turns on catches up, and a change of state is posted at once either way.
        val posted = throttle.offer(text, now, kind) {
            if (powerManager?.isInteractive != false) STATUS_MIN_INTERVAL_MS else STATUS_SCREEN_OFF_INTERVAL_MS
        }
        if (!posted) return
        val b = builder ?: return
        val notification = synchronized(builderLock) {
            b.setContentText(text)
            // Re-apply the Ongoing Activity to the updated builder so the notification keeps its
            // ongoing-activity extras (posting a plain builder would strip them).
            OngoingActivity.Builder(applicationContext, WatchNotifications.ID_GUARD, b)
                .setStaticIcon(R.drawable.ic_stat_radiation)
                .setTouchIntent(WatchNotifications.openAppIntent(this))
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setTitle(getString(R.string.app_name))
                .setStatus(status(text))
                .build()
                .also { ongoing = it }
                .apply(applicationContext)
            b.build()
        }
        runCatching { getSystemService(NotificationManager::class.java)?.notify(WatchNotifications.ID_GUARD, notification) }
            .onFailure { Log.w(TAG, "guard notification update failed", it) }
    }

    /** Haptic Geiger: regular pulses whose rate follows σ, only with fresh data and no alarm. */
    private suspend fun geiger() {
        val prefs = WatchPrefs.get(this)
        while (scope.isActive) {
            val f = LiveStore.frame
            val now = SystemClock.elapsedRealtime()
            val fresh = f != null &&
                FreshnessRules.classify(f.link, LiveStore.ageMs(now), readingAgeMs = LiveStore.readingAgeMs(now)) == Freshness.LIVE
            val alarmBusy = AlarmCenter.needsScreen(AlarmCenter.active.value) || now < Haptics.alarmPlayingUntil
            if (!prefs.hapticGeiger.value || !prefs.ticksAllowed || !fresh || alarmBusy) {
                delay(1_000)
                continue
            }
            val hz = HapticGeigerRate.pulsesPerSecond(f.sigma, f.backgroundRatio)
            if (hz <= 0f) {
                delay(1_000)
                continue
            }
            Haptics.geigerPulse(this)
            delay(HapticGeigerRate.intervalMs(hz).coerceAtMost(2_000))
        }
    }

    private fun status(text: String) = Status.Builder()
        .addTemplate("#value#")
        .addPart("value", Status.TextPart(text))
        .build()

    private fun guardNotification(text: String) = NotificationCompat.Builder(this, WatchNotifications.CHANNEL_GUARD)
        .setSmallIcon(R.drawable.ic_stat_radiation)
        .setContentTitle(getString(R.string.app_name))
        .setContentText(text)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setSilent(true)
        .setCategory(NotificationCompat.CATEGORY_STATUS)
        .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        .setContentIntent(WatchNotifications.openAppIntent(this))

    /** Returns true if the service is stopping; false if a newer start request keeps it alive. */
    private fun stopGuard(): Boolean {
        if (!stopSelfResult(lastStartId)) {
            Log.i(TAG, "guard stop skipped: newer start request")
            return false
        }
        if (LiveStore.guardState.value == GuardState.RUNNING) {
            LiveStore.guardState.value = LiveStore.disarmReason ?: GuardState.IDLE
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        return true
    }

    override fun onDestroy() {
        scope.cancel()
        WatchAudio.stopAll()
        Wearable.getCapabilityClient(this).removeListener(capabilityListener)
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
        if (LiveStore.guardState.value == GuardState.RUNNING) LiveStore.guardState.value = GuardState.IDLE
        super.onDestroy()
    }

    companion object {
        private const val TAG = "FieldTick"
        private const val STATUS_MIN_INTERVAL_MS = 5_000L
        private const val STATUS_SCREEN_OFF_INTERVAL_MS = 60_000L
        private const val WAKELOCK_TIMEOUT_MS = 10 * 60_000L
        private const val RETRY_MS = 60_000L
        @Volatile private var lastAttempt = Long.MIN_VALUE / 2

        /**
         * Starts the guard. Starting a foreground service from the background (Data Layer
         * listener) may be refused on Android 12+; then the UI says "open FieldTick on the watch
         * to arm the guard" and a notification offers a one-tap arm (user taps may start FGS).
         *
         * @param force the phone explicitly asked (WearPaths.OPEN): skip the retry throttle and, if refused,
         *   prompt again with a full-screen intent that opens the app.
         */
        fun tryStart(context: Context, fromForeground: Boolean = false, force: Boolean = false) {
            val now = SystemClock.elapsedRealtime()
            if (!fromForeground && !force && now - lastAttempt < RETRY_MS && LiveStore.guardState.value == GuardState.REFUSED) return
            lastAttempt = now
            PhoneLink.startGuardReporting(context)
            try {
                context.startForegroundService(Intent(context, WatchGuardService::class.java))
            } catch (e: Exception) {
                Log.w(TAG, "guard start refused: ${e.javaClass.simpleName}: ${e.message}")
                onRefused(context, prompt = force)
            }
        }

        /**
         * Background FGS start refused: tell the wearer once (buzz + notification + STATUS page), or again
         * with a heads-up prompt (no full-screen intent: it is not an alarm) when the phone explicitly asked ([prompt]).
         */
        private fun onRefused(context: Context, prompt: Boolean = false) {
            val first = LiveStore.guardState.value != GuardState.REFUSED
            LiveStore.guardState.value = GuardState.REFUSED
            if (first || prompt) {
                WatchNotifications.postArmGuard(context, fullScreen = prompt)
                Haptics.play(context, AlarmLevel.NOTICE)
            }
            // The phone may be waiting for this to decide whether to open the watch app.
            if (!first) PhoneLink.reportGuard(context)
        }

        /** "Stop guard" from the watch UI while the phone is silent. */
        fun stopByUser(context: Context) {
            LiveStore.disarm(GuardState.STOPPED_BY_USER)
            AlarmCenter.acknowledge(context)
            context.stopService(Intent(context, WatchGuardService::class.java))
        }
    }
}

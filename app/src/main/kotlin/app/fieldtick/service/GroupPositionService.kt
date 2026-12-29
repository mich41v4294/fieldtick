package app.fieldtick.service

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import app.fieldtick.MainActivity
import app.fieldtick.notify.FieldTickNotification
import app.fieldtick.R
import app.fieldtick.notify.NotificationChannels
import app.fieldtick.app
import app.fieldtick.engine.android.AndroidAlarmNotifier
import app.fieldtick.group.GroupFeed
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * "Share my position with the group" for a member who has no detector running (design decision D8): a small
 * foreground service of type `location` (the type FieldTick already declares for surveys) that feeds the phone's
 * GPS fixes to the group while an outing is running. Strictly opt-in, started from the Group screen, with an ongoing
 * notification that has a Stop action. It ends by itself when the outing ends or this phone leaves it, and it stays
 * quiet while a survey runs (the survey already feeds the group).
 */
class GroupPositionService : LifecycleService() {
    private var started = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        // A start via startForegroundService() must enter the foreground state at once, even if it then stops.
        val ok = runCatching {
            ServiceCompat.startForeground(this, NOTIF_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        }.isSuccess
        val fine = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!ok || !fine) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!started) {
            started = true
            _active.value = true
            lifecycleScope.launch { feed() }
            lifecycleScope.launch { stopWhenOutingEnds() }
        }
        // Not sticky: a background restart could not hold the location type, and the user opted in for this outing only.
        return START_NOT_STICKY
    }

    private suspend fun feed() {
        val graph = app.graph
        graph.location.fixes().collect { fix ->
            if (graph.engine.isRunning) return@collect // the survey feeds the group
            (graph.groupCore as? GroupFeed)?.onFix(fix, null, null)
        }
    }

    private suspend fun stopWhenOutingEnds() {
        val core = app.graph.groupCore ?: return stopSelf()
        core.activeOuting.map { it?.participating == true }.distinctUntilChanged().collect { inOuting ->
            // The first value may still be loading right after a restart; only a settled "not in an outing" ends it.
            if (!inOuting) {
                kotlinx.coroutines.delay(2_000)
                if (core.activeOuting.value?.participating != true) stopSelf()
            }
        }
    }

    private fun notification(): Notification {
        val stop = PendingIntent.getService(
            this, 6, Intent(this, GroupPositionService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        return FieldTickNotification.base(this, NotificationChannels.GROUP_POSITION)
            .setContentTitle(getString(R.string.ft_grp_pos_notif_title))
            .setContentText(getString(R.string.ft_grp_pos_notif_text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(AndroidAlarmNotifier.openApp(this))
            .addAction(R.drawable.ic_widget_stop, getString(R.string.ft_grp_pos_notif_stop), stop)
            .build()
    }

    override fun onDestroy() {
        _active.value = false
        started = false
        super.onDestroy()
    }

    companion object {
        const val NOTIF_ID = 7
        const val ACTION_STOP = "app.fieldtick.GROUP_POSITION_STOP"
        private val _active = MutableStateFlow(false)

        /** True while the service shares the position. */
        val active: StateFlow<Boolean> = _active.asStateFlow()

        /**
         * Needs ACCESS_FINE_LOCATION and a visible app (the location type cannot start from the background). Without the permission
         * nothing is started (false): a service started with startForegroundService() whose startForeground(location) then throws
         * never enters the foreground, and the system kills the app with "did not call startForeground" (permission revoked between
         * the screen's check and the tap).
         */
        fun start(context: Context): Boolean {
            if (!locationHeld(context)) return false
            context.startForegroundService(Intent(context, GroupPositionService::class.java))
            return true
        }

        internal fun locationHeld(context: Context): Boolean =
            context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

        fun stop(context: Context) {
            context.startService(Intent(context, GroupPositionService::class.java).setAction(ACTION_STOP))
        }
    }
}

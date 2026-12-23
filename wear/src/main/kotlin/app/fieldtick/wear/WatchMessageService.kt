package app.fieldtick.wear

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import app.fieldtick.wearbridge.AlarmLevel
import app.fieldtick.wearbridge.AlarmMessage
import app.fieldtick.wearbridge.HapticPatterns
import app.fieldtick.wearbridge.LinkState
import app.fieldtick.wearbridge.LiveFrame
import app.fieldtick.wearbridge.WatchAction
import app.fieldtick.wearbridge.WearPaths
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.tasks.await

/** Latest data received from the phone. */
object LiveStore {
    private val _frame = MutableStateFlow<LiveFrame?>(null)
    val frame: StateFlow<LiveFrame?> = _frame.asStateFlow()
    /** [android.os.SystemClock.elapsedRealtime] of the last frame. */
    @Volatile var receivedAtElapsed: Long = 0
        private set
    @Volatile var phoneNodeId: String? = null
    private val _lastAlarm = MutableStateFlow<AlarmMessage?>(null)
    val lastAlarm: StateFlow<AlarmMessage?> = _lastAlarm.asStateFlow()

    /** True while the phone reports an active session; the watch watchdog is armed only then. */
    val armed: Boolean get() = _frame.value?.let { it.link != LinkState.DISCONNECTED } == true

    fun update(f: LiveFrame) { receivedAtElapsed = android.os.SystemClock.elapsedRealtime(); _frame.value = f }
    fun alarm(a: AlarmMessage?) { _lastAlarm.value = a }
}

object Haptics {
    /** Alarm-usage vibration: allowed from the background, unlike default-usage vibration. */
    fun play(context: Context, level: AlarmLevel) {
        val pattern = HapticPatterns.forLevel(level)
        if (pattern.isEmpty()) return
        val effect = VibrationEffect.createWaveform(pattern, -1)
        if (Build.VERSION.SDK_INT >= 33) {
            val vib = context.getSystemService(VibratorManager::class.java)?.defaultVibrator ?: return
            vib.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
        } else {
            @Suppress("DEPRECATION")
            val vib = context.getSystemService(Vibrator::class.java) ?: return
            @Suppress("DEPRECATION")
            vib.vibrate(effect, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
        }
    }
}

object WatchNotifications {
    const val CHANNEL_ALARM = "alarm"
    const val CHANNEL_GUARD = "guard"

    fun ensureChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL_ALARM, "Alarms", NotificationManager.IMPORTANCE_HIGH))
        nm.createNotificationChannel(NotificationChannel(CHANNEL_GUARD, "Monitoring", NotificationManager.IMPORTANCE_LOW))
    }
}

class WatchMessageService : WearableListenerService() {
    override fun onMessageReceived(event: MessageEvent) {
        LiveStore.phoneNodeId = event.sourceNodeId
        when (event.path) {
            WearPaths.LIVE -> LiveFrame.decode(event.data)?.let { f ->
                val wasArmed = LiveStore.armed
                LiveStore.update(f)
                if (!wasArmed && LiveStore.armed) WatchGuardService.tryStart(this)
            }
            WearPaths.ALARM -> AlarmMessage.decode(event.data)?.let {
                LiveStore.alarm(it)
                Haptics.play(this, it.level)
                WatchGuardService.postAlarm(this, it)
            }
            WearPaths.PING -> Wearable.getMessageClient(this).sendMessage(event.sourceNodeId, WearPaths.PONG, ByteArray(0))
        }
    }
}

suspend fun sendAction(context: Context, action: WatchAction): Boolean {
    val node = LiveStore.phoneNodeId
        ?: runCatching { Wearable.getNodeClient(context).connectedNodes.await().firstOrNull()?.id }.getOrNull()
        ?: return false
    return runCatching {
        Wearable.getMessageClient(context).sendMessage(node, WearPaths.ACTION, byteArrayOf(action.ordinal.toByte())).await()
    }.onFailure { Log.w("FieldTick", "action failed", it) }.isSuccess
}

fun Context.startGuardIntent() = Intent(this, WatchGuardService::class.java)

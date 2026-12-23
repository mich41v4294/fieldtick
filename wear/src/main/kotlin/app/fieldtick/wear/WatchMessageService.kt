package app.fieldtick.wear

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import app.fieldtick.model.LinkState
import app.fieldtick.wearbridge.AlarmMessage
import app.fieldtick.wearbridge.LiveFrame
import app.fieldtick.wearbridge.WearPaths
import com.google.android.gms.wearable.CapabilityInfo
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Node
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Receives phone → watch messages (live frames, alarms, ping) and phone capability changes.
 * Runs without any UI; GMS binds it per event.
 */
class WatchMessageService : WearableListenerService() {
    override fun onMessageReceived(event: MessageEvent) {
        PhoneLink.onMessageFrom(event.sourceNodeId)
        when (event.path) {
            WearPaths.LIVE -> LiveFrame.decode(event.data)?.let { onFrame(this, it) }
                ?: Log.w(TAG, "undecodable live frame (${event.data.size} B, v=${event.data.firstOrNull()})")
            WearPaths.ALARM -> AlarmMessage.decode(event.data)?.let { AlarmCenter.onPhoneAlarm(this, it) }
            WearPaths.PING -> Wearable.getMessageClient(this).sendMessage(event.sourceNodeId, WearPaths.PONG, ByteArray(0))
        }
    }

    override fun onCapabilityChanged(info: CapabilityInfo) {
        PhoneLink.onCapability(info)
    }

    override fun onPeerDisconnected(peer: Node) {
        // Best-effort hint; capability changes are the reliable signal.
        Log.i(TAG, "peer disconnected: ${peer.displayName}")
    }

    companion object {
        private const val TAG = "FieldTick"

        fun onFrame(context: Context, f: LiveFrame) {
            val wasLost = LiveStore.phoneLost()
            val wasArmed = LiveStore.armed
            LiveStore.update(f)
            LiveStore.phoneReachable.value = true
            if (wasLost || AlarmCenter.localAlarmActive) AlarmCenter.onPhoneBack(context)
            if (f.link == LinkState.DISCONNECTED) {
                // Session ended on the phone: the guard stops itself on its next tick.
                AlarmCenter.onSessionEnded(context)
                return
            }
            // Every frame carries the phone's alarm level: repairs a dropped AlarmMessage.
            AlarmCenter.onFrameLevel(context, f.alarm)
            if (!wasArmed || LiveStore.guardState.value != GuardState.RUNNING) {
                WatchGuardService.tryStart(context)
            }
        }
    }
}

/** "Acknowledge" action on the alarm notification. */
class AlarmAckReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_ACK) return
        AlarmCenter.acknowledge(context)
        // Keep the process alive until ACK_ALARM has been handed to the Data Layer.
        val pending = goAsync()
        AlarmCenter.scope.launch {
            try {
                withTimeoutOrNull(9_000) { AlarmCenter.lastAckJob?.join() }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_ACK = "app.fieldtick.wear.ACK_ALARM"
    }
}

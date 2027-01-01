package app.fieldtick.wear

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import app.fieldtick.model.LinkState
import app.fieldtick.wear.logic.FreshnessRules
import app.fieldtick.wearbridge.AlarmMessage
import app.fieldtick.wear.audio.WatchAudio
import app.fieldtick.wearbridge.LiveFrame
import app.fieldtick.wearbridge.WatchSettingsMessage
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
            WearPaths.ALARM -> AlarmMessage.decode(event.data)?.let { onAlarm(this, it) }
            WearPaths.ALARM_TEST -> AlarmMessage.decode(event.data)?.let { onTestAlarm(this, it) }
            WearPaths.PING -> Wearable.getMessageClient(this).sendMessage(event.sourceNodeId, WearPaths.PONG, ByteArray(0))
            WearPaths.OPEN -> onOpenRequest(this)
            WearPaths.CRASH_REQUEST, WearPaths.CRASH_DELETE ->
                WatchCrashResponder.onMessage(this, event.path, event.data, event.sourceNodeId)
            WearPaths.FACES_REQUEST -> WatchFacesResponder.onMessage(this, event.data, event.sourceNodeId)
            WearPaths.PINPOINT -> app.fieldtick.wearbridge.PinpointMessage.decode(event.data)?.let { PinpointStore.onMessage(this, it) }
            WearPaths.WATCH_SETTINGS -> WatchSettingsMessage.decode(event.data)?.let { WatchAudio.onPhoneSettings(this, it) }
            // The phone-pushed watch-app install (sideload builds); Google Play builds ignore these paths.
            else -> WatchApkHooks.onMessage(this, event.path, event.data, event.sourceNodeId)
        }
    }

    override fun onCapabilityChanged(info: CapabilityInfo) {
        PhoneLink.onCapability(info)
    }

    override fun onPeerDisconnected(peer: Node) {
        // Best-effort hint; capability changes are the reliable signal.
        Log.i(TAG, "peer disconnected: ${app.fieldtick.wearbridge.NodeLogLabel.of(peer.id, peer.displayName, PhoneLink.logDebuggable)}")
    }

    companion object {
        private const val TAG = "FieldTick"

        /**
         * The phone asks the watch to arm the guard (fallback for when it can't open the watch app remotely).
         * Try a start; if Android refuses a background FGS start, [WatchGuardService] posts the "open FieldTick
         * to arm the guard" notification (with a full-screen intent where allowed).
         */
        fun onOpenRequest(context: Context) {
            Log.i(TAG, "phone asked to arm the guard (state ${LiveStore.guardState.value})")
            if (LiveStore.guardState.value == GuardState.RUNNING) {
                PhoneLink.reportGuard(context)
                return
            }
            WatchGuardService.tryStart(context, fromForeground = false, force = true)
        }

        /** Applies an alarm only if its survey epoch is not older than the newest message seen. */
        fun onAlarm(context: Context, m: AlarmMessage) {
            val previousEpoch = LiveStore.currentSurveyEpoch
            if (!LiveStore.acceptEpoch(m.surveyEpoch)) return
            val epochChanged = previousEpoch != null && m.surveyEpoch != null && previousEpoch != m.surveyEpoch
            if (epochChanged) AlarmCenter.onSessionEnded(context)
            AlarmCenter.onPhoneAlarm(context, m)
        }

        /**
         * Settings "test alarm" on the phone: the level's haptic pattern plus a short-lived notification. Never
         * touches [AlarmCenter] (no alarm screen, no acknowledgement, no guard), and stays out of the way of a
         * real alarm that is already vibrating.
         */
        fun onTestAlarm(context: Context, m: AlarmMessage) {
            Log.i(TAG, "test alarm ${m.level}")
            // An acknowledged alarm is already silent and its screen may be dismissed; only an unacknowledged
            // alarm owns the vibrator and must suppress the settings test sound.
            if (AlarmCenter.testAlarmSuppressed(AlarmCenter.active.value)) return
            Haptics.play(context, m.level)
            WatchAudio.onTestAlarm(context, m.level)
            WatchNotifications.postTest(context, m.level, m.text)
        }

        fun onFrame(context: Context, f: LiveFrame) {
            val previousEpoch = LiveStore.currentSurveyEpoch
            if (!LiveStore.acceptEpoch(f.surveyEpoch)) return
            val epochChanged = previousEpoch != null && f.surveyEpoch != null && previousEpoch != f.surveyEpoch
            if (epochChanged) AlarmCenter.onSessionEnded(context)
            val wasLost = LiveStore.phoneLost()
            val wasArmed = LiveStore.armed
            val gapMs = LiveStore.ageMs()
            val sessionStarted = LiveStore.update(f)
            // Tile + complications (snapshot, rate-limited pushes). Before the DISCONNECTED early return below.
            app.fieldtick.wear.surfaces.Surfaces.onFrame(context, f)
            LiveStore.phoneReachable.value = true
            PhoneLink.startGuardReporting(context)
            // Frames (re)started while the guard already runs — e.g. a new session after the last one's final
            // frame was lost. The guard state doesn't change then, so tell the phone explicitly, or it would open
            // the watch app for nothing (WearBridge.openWatchApp).
            if ((sessionStarted || gapMs > FreshnessRules.LAG_MS) && LiveStore.guardState.value == GuardState.RUNNING) {
                PhoneLink.reportGuard(context)
            }
            if (wasLost || AlarmCenter.localAlarmActive) AlarmCenter.onPhoneBack(context)
            if (f.link == LinkState.DISCONNECTED) {
                // Session ended on the phone: the guard stops itself on its next tick.
                AlarmCenter.onSessionEnded(context)
                return
            }
            // Every frame carries the phone's alarm level (repairs a dropped AlarmMessage) and, from
            // revision-3 phones, whether it was acknowledged on the phone.
            AlarmCenter.onFrameLevel(context, f.alarm, f.alarmAcknowledged)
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

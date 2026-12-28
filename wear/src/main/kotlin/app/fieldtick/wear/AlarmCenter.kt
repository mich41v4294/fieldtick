package app.fieldtick.wear

import android.content.Context
import android.os.SystemClock
import android.util.Log
import app.fieldtick.model.AlarmLevel
import app.fieldtick.wear.audio.WatchAudio
import app.fieldtick.wear.logic.AlarmEffect
import app.fieldtick.wear.logic.AlarmEvent
import app.fieldtick.wear.logic.AlarmHistory
import app.fieldtick.wear.logic.AlarmMachine
import app.fieldtick.wear.logic.AlarmPolicy
import app.fieldtick.wear.logic.AlarmState
import app.fieldtick.wearbridge.AlarmMessage
import app.fieldtick.wearbridge.WatchAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** The alarm currently presented on the watch. Empty [text] = show only the level name. */
data class ActiveAlarm(
    val level: AlarmLevel,
    val text: String,
    val wallMs: Long,
    /** Raised by the watch itself (phone silent) rather than relayed from the phone. */
    val local: Boolean,
    val acked: Boolean = false,
)

/**
 * Single entry point for alarms, whether relayed by the phone or raised locally by the guard.
 * Decisions are made by the pure [AlarmMachine] under one lock; this object only executes the
 * resulting effects (haptics, notifications, history, ack to the phone).
 */
object AlarmCenter {
    private const val TAG = "FieldTick"

    /** Process-lifetime scope for fire-and-forget work (ack to the phone, UI actions). */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val lock = Any()
    private var state = AlarmState()

    private val _active = MutableStateFlow<ActiveAlarm?>(null)
    val active: StateFlow<ActiveAlarm?> = _active.asStateFlow()

    @Volatile private var history: AlarmHistory? = null
    private val _history = MutableStateFlow<List<AlarmEvent>>(emptyList())
    val historyFlow: StateFlow<List<AlarmEvent>> = _history.asStateFlow()

    /** The last ACK_ALARM send, so a BroadcastReceiver can wait for it (goAsync). */
    @Volatile var lastAckJob: Job? = null
        private set

    /** elapsedRealtime of the last alarm vibration, for the guard's repeat rule. */
    @Volatile var lastBuzzElapsed: Long = 0L
        private set

    private fun history(context: Context): AlarmHistory = history ?: synchronized(this) {
        history ?: AlarmHistory.decode(WatchPrefs.get(context).alarmHistory).also {
            _history.value = it.events
            history = it
        }
    }

    /** Loads persisted history so the STATUS page can show it. */
    fun load(context: Context) {
        history(context)
    }

    fun clearHistory(context: Context) {
        val h = history(context)
        synchronized(h) {
            h.clear()
            _history.value = emptyList()
            WatchPrefs.get(context).alarmHistory = null
        }
    }

    private fun dispatch(context: Context, reduce: (AlarmState) -> AlarmMachine.Result) {
        val app = context.applicationContext
        synchronized(lock) {
            val r = reduce(state)
            state = r.state
            val cur = r.state.current
            _active.value = cur?.let { ActiveAlarm(it.level, it.text, it.wallMs, r.state.currentIsLocal, it.acked) }
            for (e in r.effects) execute(app, e)
            // The optional watch speaker follows the same decisions (earcon + speech, or silence on ack).
            runCatching { WatchAudio.onAlarmEffects(app, r.effects) }.onFailure { Log.w(TAG, "watch audio failed", it) }
        }
    }

    private fun execute(context: Context, e: AlarmEffect) {
        when (e) {
            is AlarmEffect.Buzz -> buzz(context, e.level)
            is AlarmEffect.ShowSerious ->
                WatchNotifications.postAlarm(context, ActiveAlarm(e.slot.level, e.slot.text, e.slot.wallMs, e.local))
            AlarmEffect.CancelSerious -> WatchNotifications.cancelAlarm(context)
            is AlarmEffect.ShowNotice -> WatchNotifications.postNotice(context, e.text, e.wallMs)
            AlarmEffect.CancelNotice -> WatchNotifications.cancelNotice(context)
            AlarmEffect.StopVibration -> Haptics.cancel(context)
            is AlarmEffect.Record -> record(context, e.event)
            AlarmEffect.SendAck -> lastAckJob = scope.launch {
                val r = withTimeoutOrNull(9_000) { PhoneLink.send(context, WatchAction.ACK_ALARM) }
                Log.i(TAG, "ack alarm → phone: $r")
            }
        }
    }

    private fun record(context: Context, e: AlarmEvent) {
        val h = history(context)
        synchronized(h) {
            _history.value = h.add(e)
            WatchPrefs.get(context).alarmHistory = h.encode()
        }
    }

    private fun now() = SystemClock.elapsedRealtime()

    /** Alarm relayed by the phone. Level NONE means "back to normal". */
    fun onPhoneAlarm(context: Context, msg: AlarmMessage) =
        dispatch(context) { AlarmMachine.onPhoneMessage(it, msg.level, msg.text, System.currentTimeMillis(), now()) }

    /**
     * Alarm level carried by every live frame: repairs a dropped AlarmMessage. [phoneAcked] (revision-3
     * phones) mirrors an acknowledgement made on the phone, so the watch stops re-alerting too.
     */
    fun onFrameLevel(context: Context, level: AlarmLevel, phoneAcked: Boolean? = null) =
        dispatch(context) { AlarmMachine.onFrame(it, level, System.currentTimeMillis(), now(), phoneAcked) }

    /** Raised by the guard when the phone went silent while armed. */
    fun onPhoneLost(context: Context) = dispatch(context) {
        // Re-check under the lock: a frame may have arrived since the guard looked.
        if (!LiveStore.phoneLost()) {
            AlarmMachine.Result(it, emptyList())
        } else {
            AlarmMachine.onPhoneLost(it, context.getString(R.string.alarm_phone_silent), System.currentTimeMillis(), now())
        }
    }

    /** Data from the phone resumed. */
    fun onPhoneBack(context: Context) = dispatch(context) {
        AlarmMachine.onPhoneBack(it, context.getString(R.string.alarm_phone_back), System.currentTimeMillis())
    }

    /** The phone ended the session: its alarms no longer apply. */
    fun onSessionEnded(context: Context) = dispatch(context) { AlarmMachine.onSessionEnded(it) }

    /**
     * User acknowledged: stop vibrating, dismiss the alarm UI and tell the phone (which should
     * silence its own alarm audio for this level). A local ("phone silent") alarm is snoozed: it alerts again
     * after [AlarmMachine.LOCAL_SNOOZE_MS] while the phone stays silent.
     */
    fun acknowledge(context: Context) = dispatch(context) { AlarmMachine.onAck(it, now()) }

    /** Re-vibrates (guard loop) without adding history. */
    fun buzz(context: Context, level: AlarmLevel) {
        // The phone's sound profile / mute decides whether this alarm may buzz; the alarm still shows on screen.
        if (!WatchPrefs.get(context).alarmSoundAllowed(level)) return
        lastBuzzElapsed = now()
        Haptics.play(context, level)
    }

    /** Re-posts the serious notification so its full-screen intent fires again (guard repeat). */
    fun reshow(context: Context) {
        val a = _active.value ?: return
        if (needsScreen(a)) WatchNotifications.postAlarm(context, a)
    }

    /** True while the local "phone lost" alarm exists (acked or not). */
    val localAlarmActive: Boolean get() = synchronized(lock) { state.local != null }
    val localAlarmAcked: Boolean get() = synchronized(lock) { state.local?.acked == true }

    /** True when the alarm screen should be shown. */
    fun needsScreen(a: ActiveAlarm?): Boolean = a != null && !a.acked && AlarmPolicy.isSerious(a.level)

    /** A test alarm may share the vibrator with an acknowledged alarm, but not with one still awaiting acknowledgement. */
    internal fun testAlarmSuppressed(a: ActiveAlarm?): Boolean = a != null && !a.acked
}

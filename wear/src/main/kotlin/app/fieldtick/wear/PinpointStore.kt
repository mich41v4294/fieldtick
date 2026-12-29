package app.fieldtick.wear

import android.content.Context
import android.os.SystemClock
import app.fieldtick.wearbridge.PinpointMessage
import app.fieldtick.wearbridge.PinpointTrend
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** A pinpoint message and the monotonic time the watch received it. */
data class PinpointReceived(val message: PinpointMessage, val atElapsed: Long)

/**
 * The phone's pinpoint mode as last reported ([app.fieldtick.wearbridge.WearPaths.PINPOINT]). The screen shows while the
 * newest message is active and recent: a phone that goes silent leaves the mode by itself ([FRESH_MS]).
 */
object PinpointStore {
    /** The mode is shown only while the newest message is younger than this (the phone sends about once a second). */
    const val FRESH_MS = 6_000L

    private val _state = MutableStateFlow<PinpointReceived?>(null)
    val state: StateFlow<PinpointReceived?> = _state.asStateFlow()

    /** What to buzz for a change from [prev] to [next]; pure, so the rules are testable. */
    internal fun cue(prev: PinpointMessage?, next: PinpointMessage): PinpointCue? = when {
        !next.active || next.waiting -> null
        next.atPeak && prev?.atPeak != true -> PinpointCue.AT_PEAK
        next.trend == PinpointTrend.HOTTER && prev?.trend != PinpointTrend.HOTTER -> PinpointCue.HOTTER
        next.trend == PinpointTrend.COLDER && prev?.trend == PinpointTrend.HOTTER -> PinpointCue.COLDER
        else -> null
    }

    fun onMessage(context: Context, m: PinpointMessage, now: Long = SystemClock.elapsedRealtime()) {
        val epoch = m.surveyEpoch
        if (epoch != null && !LiveStore.acceptEpoch(epoch)) return
        val prev = _state.value?.message
        if (!m.active) {
            _state.value = null
            return
        }
        cue(prev, m)?.let { PinpointHaptics.play(context, it) }
        _state.value = PinpointReceived(m, now)
    }

    fun active(now: Long = SystemClock.elapsedRealtime()): PinpointReceived? =
        _state.value?.takeIf { now - it.atElapsed <= FRESH_MS }

    /** After the wearer left the mode on the watch: forget it at once (the phone is told by an action). */
    fun clear() { _state.value = null }

    internal fun resetForTest() { _state.value = null }
}

enum class PinpointCue { HOTTER, COLDER, AT_PEAK }

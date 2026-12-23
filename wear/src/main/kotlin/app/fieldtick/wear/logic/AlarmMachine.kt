package app.fieldtick.wear.logic

import app.fieldtick.model.AlarmLevel

/** One alarm "slot". [raisedElapsed] is monotonic time on the watch. Empty [text] = show the level name. */
data class AlarmSlot(
    val level: AlarmLevel,
    val text: String,
    val wallMs: Long,
    val raisedElapsed: Long,
    val acked: Boolean = false,
)

/**
 * Watch alarm state. The phone's alarm and the watch's own "phone lost" alarm live in separate
 * slots, so a phone-lost episode can't erase a phone DANGER that is still true when data resumes.
 */
data class AlarmState(
    /** Serious (WARNING/DANGER/CONNECTION_LOST) alarm reported by the phone, or null. */
    val phone: AlarmSlot? = null,
    /** Watch-raised CONNECTION_LOST (phone silent), or null. */
    val local: AlarmSlot? = null,
    /** Last time an AlarmMessage was applied (frames don't override it for a grace period). */
    val lastMessageElapsed: Long = Long.MIN_VALUE / 2,
    /** Consecutive frames whose alarm level disagrees with [phone]. */
    val mismatchFrames: Int = 0,
) {
    /** What the UI should present: an unacknowledged alarm first, local (phone lost) before phone. */
    val current: AlarmSlot?
        get() = when {
            local != null && !local.acked -> local
            phone != null && !phone.acked -> phone
            else -> local ?: phone
        }

    val currentIsLocal: Boolean get() = current != null && current === local

    /** An alarm that needs the full-screen UI and repeats until acknowledged. */
    val needsAttention: Boolean get() = current?.let { !it.acked && AlarmPolicy.isSerious(it.level) } == true
}

sealed interface AlarmEffect {
    data class Buzz(val level: AlarmLevel) : AlarmEffect
    /** Post/refresh the serious alarm notification (with full-screen intent) for [slot]. */
    data class ShowSerious(val slot: AlarmSlot, val local: Boolean) : AlarmEffect
    data object CancelSerious : AlarmEffect
    data class ShowNotice(val text: String, val wallMs: Long) : AlarmEffect
    data object CancelNotice : AlarmEffect
    data object StopVibration : AlarmEffect
    data class Record(val event: AlarmEvent) : AlarmEffect
    data object SendAck : AlarmEffect
}

/**
 * Pure alarm reducer: (state, event) → (state, effects). All decisions about raising, clearing,
 * acknowledging and reconciling alarms live here so they can be unit-tested.
 */
object AlarmMachine {
    /** After an AlarmMessage, frames may still carry the previous level for a moment. */
    const val MESSAGE_GRACE_MS = 3_000L
    /** Frames must disagree this many times in a row before the watch corrects its alarm. */
    const val MISMATCH_FRAMES = 2
    /** A repeated message for the same level within this window only updates the text. */
    const val DUPLICATE_MS = 10_000L

    data class Result(val state: AlarmState, val effects: List<AlarmEffect>)

    private fun rank(level: AlarmLevel) = when (level) {
        AlarmLevel.WARNING -> 1
        AlarmLevel.DANGER -> 2
        else -> 0
    }

    /** AlarmMessage from the phone (level change). */
    fun onPhoneMessage(s: AlarmState, level: AlarmLevel, text: String, wallMs: Long, nowElapsed: Long): Result {
        val base = s.copy(lastMessageElapsed = nowElapsed, mismatchFrames = 0)
        return applyPhoneLevel(base, level, text, wallMs, nowElapsed, fromFrame = false)
    }

    /** Alarm level carried by a live frame: repairs a dropped AlarmMessage. */
    fun onFrame(s: AlarmState, level: AlarmLevel, wallMs: Long, nowElapsed: Long): Result {
        val serious = AlarmPolicy.isSerious(level)
        val matches = if (serious) s.phone?.level == level else s.phone == null
        if (matches) return Result(if (s.mismatchFrames == 0) s else s.copy(mismatchFrames = 0), emptyList())
        if (nowElapsed - s.lastMessageElapsed < MESSAGE_GRACE_MS) return Result(s, emptyList())
        val n = s.mismatchFrames + 1
        if (n < MISMATCH_FRAMES) return Result(s.copy(mismatchFrames = n), emptyList())
        val base = s.copy(mismatchFrames = 0)
        // A NOTICE seen only in frames is not re-announced; it just means "no serious alarm".
        val effective = if (serious) level else AlarmLevel.NONE
        return applyPhoneLevel(base, effective, "", wallMs, nowElapsed, fromFrame = true)
    }

    private fun applyPhoneLevel(
        s: AlarmState,
        level: AlarmLevel,
        text: String,
        wallMs: Long,
        nowElapsed: Long,
        fromFrame: Boolean,
    ): Result {
        val fx = ArrayList<AlarmEffect>()
        val localActive = s.local != null && !s.local.acked
        val prev = s.phone
        when {
            level == AlarmLevel.NONE || level == AlarmLevel.NOTICE -> {
                if (prev != null) {
                    if (!localActive) fx += AlarmEffect.CancelSerious
                    if (!prev.acked && !localActive) fx += AlarmEffect.StopVibration
                }
                if (level == AlarmLevel.NOTICE) {
                    fx += AlarmEffect.Record(AlarmEvent(level, text, wallMs))
                    fx += AlarmEffect.Buzz(AlarmLevel.NOTICE)
                    fx += AlarmEffect.ShowNotice(text, wallMs)
                } else {
                    fx += AlarmEffect.CancelNotice
                    if (prev != null || !fromFrame) fx += AlarmEffect.Record(AlarmEvent(level, text, wallMs))
                }
                return Result(s.copy(phone = null), fx)
            }
            prev != null && prev.level == level && nowElapsed - prev.raisedElapsed < DUPLICATE_MS -> {
                // Same alarm seen again (frame first, then the message): keep state, update text.
                val updated = if (text.isNotEmpty()) prev.copy(text = text) else prev
                if (updated != prev && !updated.acked && !localActive) fx += AlarmEffect.ShowSerious(updated, local = false)
                return Result(s.copy(phone = updated), fx)
            }
            else -> {
                // Stepping down within an acknowledged episode (DANGER → WARNING) stays acknowledged.
                val inheritAck = prev != null && prev.acked && rank(level) in 1 until rank(prev.level)
                val slot = AlarmSlot(level, text, wallMs, nowElapsed, acked = inheritAck)
                fx += AlarmEffect.Record(AlarmEvent(level, text, wallMs))
                if (!inheritAck) {
                    fx += AlarmEffect.Buzz(level)
                    if (!localActive) fx += AlarmEffect.ShowSerious(slot, local = false)
                } else if (!localActive) {
                    fx += AlarmEffect.CancelSerious
                }
                return Result(s.copy(phone = slot), fx)
            }
        }
    }

    /** The guard decided the phone is lost. One alarm per silent episode. */
    fun onPhoneLost(s: AlarmState, text: String, wallMs: Long, nowElapsed: Long): Result {
        if (s.local != null) return Result(s, emptyList())
        val slot = AlarmSlot(AlarmLevel.CONNECTION_LOST, text, wallMs, nowElapsed)
        return Result(
            s.copy(local = slot),
            listOf(
                AlarmEffect.Record(AlarmEvent(slot.level, text, wallMs, local = true)),
                AlarmEffect.Buzz(slot.level),
                AlarmEffect.ShowSerious(slot, local = true),
            ),
        )
    }

    /** Frames resumed: the local alarm is over; a still-valid phone alarm comes back to the front. */
    fun onPhoneBack(s: AlarmState, text: String, wallMs: Long): Result {
        val local = s.local ?: return Result(s, emptyList())
        val fx = ArrayList<AlarmEffect>()
        fx += AlarmEffect.Record(AlarmEvent(AlarmLevel.NONE, text, wallMs, local = true))
        if (!local.acked) fx += AlarmEffect.StopVibration
        val phone = s.phone
        if (phone != null && !phone.acked) fx += AlarmEffect.ShowSerious(phone, local = false) else fx += AlarmEffect.CancelSerious
        return Result(s.copy(local = null), fx)
    }

    /** User acknowledged everything currently shown. */
    fun onAck(s: AlarmState): Result {
        val anyUnacked = (s.local != null && !s.local.acked) || (s.phone != null && !s.phone.acked)
        val ns = s.copy(local = s.local?.copy(acked = true), phone = s.phone?.copy(acked = true))
        val fx = mutableListOf<AlarmEffect>(AlarmEffect.StopVibration, AlarmEffect.CancelSerious)
        if (anyUnacked) fx += AlarmEffect.SendAck
        return Result(ns, fx)
    }

    /** The phone ended the session (LinkState.DISCONNECTED): nothing is alarming any more. */
    fun onSessionEnded(s: AlarmState): Result {
        if (s.phone == null && s.local == null) return Result(s, emptyList())
        val anyUnacked = (s.local != null && !s.local.acked) || (s.phone != null && !s.phone.acked)
        val fx = mutableListOf<AlarmEffect>(AlarmEffect.CancelSerious, AlarmEffect.CancelNotice)
        if (anyUnacked) fx += AlarmEffect.StopVibration
        return Result(AlarmState(lastMessageElapsed = s.lastMessageElapsed), fx)
    }
}

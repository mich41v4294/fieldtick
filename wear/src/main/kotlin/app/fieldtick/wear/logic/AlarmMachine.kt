package app.fieldtick.wear.logic

import app.fieldtick.model.AlarmLevel

/** One alarm "slot". [raisedElapsed] is monotonic time on the watch. Empty [text] = show the level name. */
data class AlarmSlot(
    val level: AlarmLevel,
    val text: String,
    val wallMs: Long,
    val raisedElapsed: Long,
    val acked: Boolean = false,
    /** Watch monotonic time of the acknowledgement (null = not acknowledged, or unknown). */
    val ackedElapsed: Long? = null,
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
    /**
     * The phone's acknowledgement of [phone] as last reported by a live frame (null = not reported yet for
     * this slot, or a revision-2 phone). Reset whenever [phone] is replaced, so only a true → false *edge*
     * within one slot counts as "the phone's acknowledgement lapsed".
     */
    val phoneAckSeen: Boolean? = null,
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
    /**
     * An acknowledged "phone silent" alarm is a snooze, not an off switch: while the phone stays silent it alerts
     * again after this long. It is the watch's only independent alarm — one accidental tap must not end it.
     */
    const val LOCAL_SNOOZE_MS = 2 * 60_000L
    /**
     * The guard gives up only after the phone has been silent this long (the session probably ended out of range
     * and its final frame never arrived) — with a final, distinct buzz and a notification ([shouldAutoStop]).
     */
    const val AUTO_STOP_SILENT_MS = 2 * 60 * 60_000L

    /** The guard should stop itself: the phone has been silent for [silentMs] (see [AUTO_STOP_SILENT_MS]). */
    fun shouldAutoStop(silentMs: Long): Boolean = silentMs > AUTO_STOP_SILENT_MS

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

    /**
     * Alarm level (and, from revision-3 phones, its acknowledgement) carried by a live frame: repairs a
     * dropped AlarmMessage and mirrors an acknowledgement made on the phone (UI, earbuds, notification).
     *
     * @param phoneAcked the frame's [app.fieldtick.wearbridge.LiveFrame.alarmAcknowledged]; null = unknown.
     */
    fun onFrame(s: AlarmState, level: AlarmLevel, wallMs: Long, nowElapsed: Long, phoneAcked: Boolean? = null): Result {
        val serious = AlarmPolicy.isSerious(level)
        val matches = if (serious) s.phone?.level == level else s.phone == null
        val inGrace = nowElapsed - s.lastMessageElapsed < MESSAGE_GRACE_MS
        if (matches) {
            val base = if (s.mismatchFrames == 0) s else s.copy(mismatchFrames = 0)
            // Frames sent just before a message may arrive after it and describe the previous alarm.
            if (!serious || phoneAcked == null || inGrace) return Result(base, emptyList())
            return reconcileAck(base, phoneAcked, wallMs, nowElapsed)
        }
        if (inGrace) return Result(s, emptyList())
        val n = s.mismatchFrames + 1
        if (n < MISMATCH_FRAMES) return Result(s.copy(mismatchFrames = n), emptyList())
        val base = s.copy(mismatchFrames = 0)
        // A NOTICE seen only in frames is not re-announced; it just means "no serious alarm".
        val effective = if (serious) level else AlarmLevel.NONE
        return applyPhoneLevel(base, effective, "", wallMs, nowElapsed, fromFrame = true, phoneAcked = phoneAcked)
    }

    /** Same serious level on both sides: follow the phone's acknowledgement. [AlarmState.phone] is non-null. */
    private fun reconcileAck(s: AlarmState, phoneAcked: Boolean, wallMs: Long, nowElapsed: Long): Result {
        val phone = s.phone ?: return Result(s, emptyList())
        val prevSeen = s.phoneAckSeen
        val ns = s.copy(phoneAckSeen = phoneAcked)
        val localActive = s.local != null && !s.local.acked
        return when {
            phoneAcked && !phone.acked -> {
                // Acknowledged on the phone: silence the watch too. No SendAck (the phone already knows).
                val fx = if (localActive) emptyList() else listOf(AlarmEffect.StopVibration, AlarmEffect.CancelSerious)
                Result(ns.copy(phone = phone.copy(acked = true)), fx)
            }
            !phoneAcked && prevSeen == true && phone.acked -> {
                // The phone's acknowledgement lapsed at the same level (DANGER/LOST snooze ended, or another rule
                // at this level was raised) and its re-alert message didn't arrive: alert again. If the message
                // comes later it lands within DUPLICATE_MS and only updates the text.
                val slot = AlarmSlot(phone.level, phone.text, wallMs, nowElapsed)
                val fx = ArrayList<AlarmEffect>()
                fx += AlarmEffect.Record(AlarmEvent(slot.level, slot.text, wallMs))
                fx += AlarmEffect.Buzz(slot.level)
                if (!localActive) fx += AlarmEffect.ShowSerious(slot, local = false)
                Result(ns.copy(phone = slot), fx)
            }
            else -> Result(ns, emptyList())
        }
    }

    private fun applyPhoneLevel(
        s: AlarmState,
        level: AlarmLevel,
        text: String,
        wallMs: Long,
        nowElapsed: Long,
        fromFrame: Boolean,
        phoneAcked: Boolean? = null,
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
                return Result(s.copy(phone = null, phoneAckSeen = null), fx)
            }
            prev != null && prev.level == level && nowElapsed - prev.raisedElapsed < DUPLICATE_MS -> {
                // Same alarm seen again (frame first, then the message): keep state, update text.
                val updated = if (text.isNotEmpty()) prev.copy(text = text) else prev
                if (updated != prev && !updated.acked && !localActive) fx += AlarmEffect.ShowSerious(updated, local = false)
                return Result(s.copy(phone = updated), fx)
            }
            else -> {
                // Stepping down within an acknowledged episode (DANGER → WARNING) stays acknowledged; so does an
                // alarm the phone reports as already acknowledged (e.g. the watch app restarted mid-episode).
                val stepDown = prev != null && prev.acked && rank(level) in 1 until rank(prev.level)
                val inheritAck = stepDown || (fromFrame && phoneAcked == true)
                val slot = AlarmSlot(level, text, wallMs, nowElapsed, acked = inheritAck)
                fx += AlarmEffect.Record(AlarmEvent(level, text, wallMs))
                if (!inheritAck) {
                    fx += AlarmEffect.Buzz(level)
                    if (!localActive) fx += AlarmEffect.ShowSerious(slot, local = false)
                } else if (!localActive) {
                    fx += AlarmEffect.CancelSerious
                }
                return Result(s.copy(phone = slot, phoneAckSeen = if (fromFrame) phoneAcked else null), fx)
            }
        }
    }

    /**
     * The guard decided the phone is lost (called every guard tick while it is). One alarm per silent episode;
     * once acknowledged it is snoozed for [LOCAL_SNOOZE_MS] and then raised again while the phone stays silent.
     */
    fun onPhoneLost(s: AlarmState, text: String, wallMs: Long, nowElapsed: Long): Result {
        val cur = s.local
        if (cur != null) {
            if (!cur.acked) return Result(s, emptyList())
            val since = cur.ackedElapsed ?: cur.raisedElapsed
            if (nowElapsed - since < LOCAL_SNOOZE_MS) return Result(s, emptyList())
        }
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

    /** User acknowledged everything currently shown at [nowElapsed] (watch monotonic time). */
    fun onAck(s: AlarmState, nowElapsed: Long): Result {
        val anyUnacked = (s.local != null && !s.local.acked) || (s.phone != null && !s.phone.acked)
        val ns = s.copy(local = s.local?.ackNow(nowElapsed), phone = s.phone?.ackNow(nowElapsed))
        val fx = mutableListOf<AlarmEffect>(AlarmEffect.StopVibration, AlarmEffect.CancelSerious)
        if (anyUnacked) fx += AlarmEffect.SendAck
        return Result(ns, fx)
    }

    /** Keeps the time of the first acknowledgement (a repeated tap doesn't extend the snooze). */
    private fun AlarmSlot.ackNow(nowElapsed: Long) = if (acked) this else copy(acked = true, ackedElapsed = nowElapsed)

    /** The phone ended the session (LinkState.DISCONNECTED): nothing is alarming any more. */
    fun onSessionEnded(s: AlarmState): Result {
        if (s.phone == null && s.local == null) return Result(s, emptyList())
        val anyUnacked = (s.local != null && !s.local.acked) || (s.phone != null && !s.phone.acked)
        val fx = mutableListOf<AlarmEffect>(AlarmEffect.CancelSerious, AlarmEffect.CancelNotice)
        if (anyUnacked) fx += AlarmEffect.StopVibration
        return Result(AlarmState(lastMessageElapsed = s.lastMessageElapsed), fx)
    }
}

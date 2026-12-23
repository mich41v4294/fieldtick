package app.fieldtick.wear.logic

import app.fieldtick.model.AlarmLevel

/** What the watch speaker does for one batch of [AlarmEffect]s. */
sealed interface AlarmSound {
    data object None : AlarmSound
    /** Silence the alarm sound and speech (acknowledged). */
    data object Stop : AlarmSound
    /** Stop whatever alarm sound plays, then play [level]'s earcon and speak it. */
    data class Play(val level: AlarmLevel, val local: Boolean) : AlarmSound
}

/**
 * Maps the [AlarmMachine]'s effects onto the speaker, so audio follows exactly the decisions that drive the
 * haptics (no second alarm state machine). Pure.
 *
 * - A buzz (new alarm, escalation, phone silent, re-alert after a lapsed ack) plays the level's earcon and speaks it.
 *   Its [AlarmEffect.Record] says whether it is the watch's own alarm.
 * - A recorded "back to normal" / "phone back" (level NONE) plays the resolving earcon and says so.
 * - A vibration stop with nothing new (acknowledged) silences the speaker too.
 *
 * Guard repeats of an unacknowledged alarm (every 30 s) don't come through here: the guard replays the earcon
 * only (no speech), see `WatchAudio.onAlarmRepeat`.
 */
object WatchAlarmSound {
    fun decide(effects: List<AlarmEffect>): AlarmSound {
        val records = effects.filterIsInstance<AlarmEffect.Record>()
        effects.firstOrNull { it is AlarmEffect.Buzz }?.let { b ->
            val level = (b as AlarmEffect.Buzz).level
            val local = records.firstOrNull { it.event.level == level }?.event?.local ?: false
            return AlarmSound.Play(level, local)
        }
        records.firstOrNull { it.event.level == AlarmLevel.NONE }?.let { return AlarmSound.Play(AlarmLevel.NONE, it.event.local) }
        if (effects.any { it == AlarmEffect.StopVibration }) return AlarmSound.Stop
        return AlarmSound.None
    }
}

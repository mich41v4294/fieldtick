package app.fieldtick.wear.logic

import app.fieldtick.model.AlarmSounds
import app.fieldtick.model.LinkState
import app.fieldtick.model.WatchSpeakerMode
import app.fieldtick.wearbridge.WatchSettingsMessage

/**
 * What the watch can hear about its surroundings, for [WatchSpeakerRules].
 * @property mode the speaker mode set on the watch (or mirrored from the phone).
 * @property phoneAudioOnHeadset from the live frame: the phone plays its ticks/speech in earbuds (null = unknown).
 * @property sessionLive the guard runs and frames are fresh (a live survey).
 * @property hasOutput the watch has a speaker or a connected Bluetooth headset.
 * @property quiet Do Not Disturb or the watch's sound mode is vibrate/mute: no ticks or readings.
 * @property theater theater mode: nothing audible at all (haptics still work).
 * @property phoneMuted the user muted the phone (applies to everything on the watch too).
 * @property ticksAllowed / [voiceAllowed] / [alarms] what the phone's sound profile (and mute) lets the watch play.
 */
data class SpeakerEnv(
    val mode: WatchSpeakerMode,
    val phoneAudioOnHeadset: Boolean?,
    val sessionLive: Boolean,
    val hasOutput: Boolean = true,
    val quiet: Boolean = false,
    val theater: Boolean = false,
    val phoneMuted: Boolean = false,
    val ticksAllowed: Boolean = true,
    val voiceAllowed: Boolean = true,
    val alarms: AlarmSounds = AlarmSounds.ALL,
)

/**
 * Pure rules for the watch speaker (PLAN §7, "Watch speaker").
 *
 * **Avoiding double audio**
 * - While the phone plays in earbuds (`phoneAudioOnHeadset == true`, sent in every frame) the watch is capped at
 *   ALARMS: the user already hears readings and ticks in the ears, and the wrist adds a second alarm channel.
 * - Otherwise the watch plays what its mode allows, and reports it to the phone (WatchStatus). A phone playing on
 *   its own speaker then leaves those parts to the watch (`PhoneWatchAudioRules` on the phone). Alarms always sound
 *   on both.
 *
 * **Battery:** ticks only in EVERYTHING, only during a live survey, never while quiet or muted; the tick stream is
 * stopped whenever [playsTicks] is false. Earcons use short-lived tracks.
 */
object WatchSpeakerRules {
    /** The mode actually in force: capped at ALARMS while the phone plays in earbuds. */
    fun effectiveMode(mode: WatchSpeakerMode, phoneAudioOnHeadset: Boolean?): WatchSpeakerMode =
        if (phoneAudioOnHeadset == true && mode > WatchSpeakerMode.ALARMS) WatchSpeakerMode.ALARMS else mode

    /** Alarm earcons (and alarm speech, with a voice): in every mode but OFF, also outside a live survey. */
    fun soundsAlarms(env: SpeakerEnv): Boolean =
        env.mode != WatchSpeakerMode.OFF && env.hasOutput && !env.theater && env.alarms != AlarmSounds.OFF && !env.phoneMuted

    /** Periodic readings are spoken (needs a working TTS voice, [ttsReady]). */
    fun speaksReadings(env: SpeakerEnv, ttsReady: Boolean): Boolean =
        ttsReady && env.voiceAllowed && !env.phoneMuted && audibleNonAlarm(env) && effectiveMode(env.mode, env.phoneAudioOnHeadset) >= WatchSpeakerMode.ALARMS_AND_READINGS

    /** Geiger ticks play. */
    fun playsTicks(env: SpeakerEnv): Boolean =
        audibleNonAlarm(env) && !env.phoneMuted && env.ticksAllowed && effectiveMode(env.mode, env.phoneAudioOnHeadset) == WatchSpeakerMode.EVERYTHING

    private fun audibleNonAlarm(env: SpeakerEnv) = env.sessionLive && env.hasOutput && !env.quiet && !env.theater

    /** A live survey: the phone's link is up and the last frame is fresh. */
    fun sessionLive(guardRunning: Boolean, link: LinkState?, freshness: Freshness?): Boolean =
        guardRunning && link == LinkState.CONNECTED && freshness == Freshness.LIVE

    /**
     * Applies the phone's mirrored mode (last writer wins). Returns the new (mode, changedAt), or null to keep the
     * watch's own setting — when the phone's change is older than the last change made on the watch, the phone never
     * changed it, or the phone sent a mode this build doesn't know.
     */
    fun mergePhoneMode(localChangedAtMs: Long, msg: WatchSettingsMessage): Pair<WatchSpeakerMode, Long>? {
        val phoneMode = msg.speaker ?: return null
        if (msg.speakerChangedAtMs <= 0L || msg.speakerChangedAtMs <= localChangedAtMs) return null
        return phoneMode to msg.speakerChangedAtMs
    }

    /** Next mode for the watch's one-tap toggle (OFF → ALARMS → + speech → all → OFF). */
    fun next(mode: WatchSpeakerMode): WatchSpeakerMode = WatchSpeakerMode.entries[(mode.ordinal + 1) % WatchSpeakerMode.entries.size]
}

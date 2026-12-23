package app.fieldtick.wear.logic

import app.fieldtick.audio.AlertKind
import app.fieldtick.audio.AudioAlert
import app.fieldtick.audio.synth.Earcon
import app.fieldtick.audio.speech.PhraseBuilder
import app.fieldtick.model.AlarmLevel

/**
 * What the watch says and plays for an alarm. Pure.
 *
 * The phone's [app.fieldtick.wearbridge.AlarmMessage] carries a level and a display text in the *phone's* app
 * language, which the watch's voice may not speak. So the watch builds its own short phrase in the language its
 * voice actually has: the level word plus the current dose rate ("Warning, two point five micro sieverts per
 * hour"), or a fixed phrase for link problems. The two local alarms (phone silent / phone back) come from the
 * watch's string resources instead (null here).
 */
object WatchPhrases {
    /** Spoken text for a phone alarm at [level]; null for the watch's own (local) alarms. */
    fun alarm(level: AlarmLevel, local: Boolean, doseRateMicroSvH: Double?, builder: PhraseBuilder): String? {
        if (local) return null
        val dose = doseRateMicroSvH?.takeIf { it.isFinite() && it >= 0 }
        val alert = when (level) {
            AlarmLevel.NONE -> AudioAlert(AlertKind.BACK_TO_NORMAL, AlarmLevel.NONE, doseRateMicroSvH = dose)
            AlarmLevel.CONNECTION_LOST -> AudioAlert(AlertKind.CONNECTION_LOST, level)
            else -> AudioAlert(AlertKind.DOSE_RATE, level, doseRateMicroSvH = dose)
        }
        return builder.alert(alert)
    }

    /** Earcon for an alarm at [level] (local NONE = the phone is back). */
    fun earcon(level: AlarmLevel, local: Boolean): Earcon = when (level) {
        AlarmLevel.NONE -> if (local) Earcon.CONNECTION_RESTORED else Earcon.BACK_TO_NORMAL
        AlarmLevel.NOTICE -> Earcon.NOTICE
        AlarmLevel.WARNING -> Earcon.WARNING
        AlarmLevel.DANGER -> Earcon.DANGER
        AlarmLevel.CONNECTION_LOST -> Earcon.CONNECTION_LOST
    }
}

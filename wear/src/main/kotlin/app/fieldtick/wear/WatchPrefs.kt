package app.fieldtick.wear

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.AlarmSounds
import app.fieldtick.model.AnnounceItem
import app.fieldtick.model.SoundProfiles
import app.fieldtick.model.DoseRateUnit
import app.fieldtick.model.WatchSpeakerMode
import app.fieldtick.wear.logic.SparkWindow
import app.fieldtick.wear.logic.WatchSpeakerRules
import app.fieldtick.wearbridge.WatchSettingsMessage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Small watch-local preferences (the phone owns the real settings). */
class WatchPrefs private constructor(private val sp: SharedPreferences) {
    private val _heroCps = MutableStateFlow(sp.getBoolean(KEY_HERO_CPS, false))
    /** LIVE hero shows cps instead of µSv/h (PLAN §15.1: µSv/h first, switchable). */
    val heroCps: StateFlow<Boolean> = _heroCps.asStateFlow()

    private val _hapticGeiger = MutableStateFlow(sp.getBoolean(KEY_HAPTIC_GEIGER, false))
    val hapticGeiger: StateFlow<Boolean> = _hapticGeiger.asStateFlow()

    private val _sparkWindow = MutableStateFlow(SparkWindow.fromOrdinal(sp.getInt(KEY_SPARK_WINDOW, SparkWindow.DEFAULT.ordinal)))
    val sparkWindow: StateFlow<SparkWindow> = _sparkWindow.asStateFlow()

    fun setHeroCps(v: Boolean) { _heroCps.value = v; sp.edit { putBoolean(KEY_HERO_CPS, v) } }
    fun setHapticGeiger(v: Boolean) { _hapticGeiger.value = v; sp.edit { putBoolean(KEY_HAPTIC_GEIGER, v) } }
    fun setSparkWindow(v: SparkWindow) { _sparkWindow.value = v; sp.edit { putInt(KEY_SPARK_WINDOW, v.ordinal) } }

    private val _speaker = MutableStateFlow(
        WatchSpeakerMode.entries.getOrElse(sp.getInt(KEY_SPEAKER, 0)) { WatchSpeakerMode.OFF },
    )
    /** Watch speaker mode (see `WatchSpeakerRules`). Set on the watch or mirrored from the phone. */
    val speaker: StateFlow<WatchSpeakerMode> = _speaker.asStateFlow()

    /** Wall-clock time of the last speaker-mode change (either side), for last-writer-wins mirroring. */
    val speakerChangedAtMs: Long get() = sp.getLong(KEY_SPEAKER_AT, 0L)

    /** Changed on the watch. */
    fun setSpeaker(v: WatchSpeakerMode, nowWallMs: Long = System.currentTimeMillis()) {
        _speaker.value = v
        sp.edit { putInt(KEY_SPEAKER, v.ordinal); putLong(KEY_SPEAKER_AT, nowWallMs) }
    }

    /** What the phone asked to be announced (interval 0 = no periodic readings), in its dose-rate unit. */
    data class Announce(val intervalS: Int, val minChangePct: Int, val items: Set<AnnounceItem>, val unit: DoseRateUnit)

    @Volatile var announce: Announce = Announce(
        sp.getInt(KEY_ANN_INTERVAL, 60), sp.getInt(KEY_ANN_CHANGE, 20),
        AnnounceItem.entries.filter { sp.getInt(KEY_ANN_ITEMS, 0b1101) and (1 shl it.ordinal) != 0 }.toSet(),
        DoseRateUnit.entries.getOrElse(sp.getInt(KEY_ANN_UNIT, 0)) { DoseRateUnit.MICRO_SV_H },
    )
        private set

    /** What the phone's sound profile and mute allow (mirrored; everything until the phone says otherwise). */
    @Volatile var ticksAllowed: Boolean = sp.getBoolean(KEY_ALLOW_TICKS, true)
        private set
    @Volatile var voiceAllowed: Boolean = sp.getBoolean(KEY_ALLOW_VOICE, true)
        private set
    @Volatile var alarmSounds: AlarmSounds = AlarmSounds.fromCode(sp.getString(KEY_ALLOW_ALARMS, null)?.firstOrNull())
        private set

    /** Whether an alarm of [level] may sound or buzz on the watch under the phone's profile / mute. */
    fun alarmSoundAllowed(level: AlarmLevel): Boolean = SoundProfiles.allows(alarmSounds, level)

    /** Settings mirrored from the phone ([WatchSettingsMessage]): the mode only if newer, the rest always. */
    fun applyPhone(m: WatchSettingsMessage) {
        ticksAllowed = m.ticks; voiceAllowed = m.voice; alarmSounds = m.alarms
        sp.edit { putBoolean(KEY_ALLOW_TICKS, m.ticks); putBoolean(KEY_ALLOW_VOICE, m.voice); putString(KEY_ALLOW_ALARMS, m.alarms.code.toString()) }
        WatchSpeakerRules.mergePhoneMode(speakerChangedAtMs, m)?.let { (mode, at) ->
            _speaker.value = mode
            sp.edit { putInt(KEY_SPEAKER, mode.ordinal); putLong(KEY_SPEAKER_AT, at) }
        }
        val a = Announce(m.announceIntervalS, m.announceMinChangePct, m.announceItems, m.unit)
        announce = a
        var bits = 0
        for (i in a.items) bits = bits or (1 shl i.ordinal)
        sp.edit {
            putInt(KEY_ANN_INTERVAL, a.intervalS); putInt(KEY_ANN_CHANGE, a.minChangePct)
            putInt(KEY_ANN_ITEMS, bits); putInt(KEY_ANN_UNIT, a.unit.ordinal)
        }
    }

    /** Wall-clock time until which the notification rationale is not shown again ("Not now"); 0 = not snoozed. */
    var notificationRationaleSnoozedUntilMs: Long
        get() = sp.getLong(KEY_NOTIF_RATIONALE_UNTIL, 0L)
        set(v) = sp.edit { putLong(KEY_NOTIF_RATIONALE_UNTIL, v) }

    var alarmHistory: String?
        get() = sp.getString(KEY_ALARM_HISTORY, null)
        set(v) = sp.edit { putString(KEY_ALARM_HISTORY, v) }

    companion object {
        private const val KEY_HERO_CPS = "hero_cps"
        private const val KEY_HAPTIC_GEIGER = "haptic_geiger"
        private const val KEY_SPARK_WINDOW = "spark_window"
        private const val KEY_ALARM_HISTORY = "alarm_history"
        private const val KEY_NOTIF_RATIONALE_UNTIL = "notif_rationale_until"
        private const val KEY_SPEAKER = "speaker_mode"
        private const val KEY_SPEAKER_AT = "speaker_changed_at"
        private const val KEY_ANN_INTERVAL = "announce_interval_s"
        private const val KEY_ANN_CHANGE = "announce_min_change_pct"
        private const val KEY_ANN_ITEMS = "announce_items"
        private const val KEY_ANN_UNIT = "announce_unit"
        private const val KEY_ALLOW_TICKS = "allow_ticks"
        private const val KEY_ALLOW_VOICE = "allow_voice"
        private const val KEY_ALLOW_ALARMS = "allow_alarms"

        @Volatile private var instance: WatchPrefs? = null

        fun get(context: Context): WatchPrefs = instance ?: synchronized(this) {
            instance ?: WatchPrefs(
                context.applicationContext.getSharedPreferences("watch_prefs", Context.MODE_PRIVATE),
            ).also { instance = it }
        }
    }
}

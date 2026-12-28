package app.fieldtick.model

/** Ids of the built-in quick sound profiles. Stored in settings: never rename. */
object SoundProfileIds {
    const val SILENT = "silent"
    const val ALERTS = "alerts"
    const val TICKS = "ticks"
    const val TICKS_VOICE = "ticks_voice"

    /** Default order of the picker. */
    val builtIn: List<String> = listOf(SILENT, ALERTS, TICKS, TICKS_VOICE)
}

/** Which alarms may sound in the app's audio under a profile. Persisted by [code]. */
enum class AlarmSounds(val code: Char) {
    /** No alarm sound from the app (visible banners, notifications and the watch still alert). Explicit opt-in only. */
    OFF('0'),
    /** Only danger-level alarms and a lost detector link break through. */
    CRITICAL('1'),
    /** Every alarm: earcon plus spoken alert (the app's normal behaviour). */
    ALL('2'),
    ;

    companion object {
        fun fromCode(c: Char?): AlarmSounds = entries.firstOrNull { it.code == c } ?: ALL
    }
}

/**
 * One quick sound profile, picked from the Live screen like a navigation app's "Alerts / Mute" switch.
 *
 * A profile is an **overlay**: it only says which components may sound. What they sound like (tick style, volume,
 * announcement interval and items, speech language) stays in the Sound settings and is never overwritten, so
 * switching "Silent" and back loses nothing. See [SoundProfiles.effective].
 *
 * @property name custom display name; blank = the localised built-in name.
 * @property ticks Geiger ticks / variometer tones (in the style chosen in Settings). Off forces the tick style to OFF.
 * @property voice routine voice: periodic readings. Off turns periodic announcements off. A reading asked for by tapping
 *   Announce (button, earbud, watch) is still spoken: the user asked for it.
 * @property alarms alarm sounds: the alarm earcon and the spoken alarm in the app's audio. The alarm notification's own
 *   sound and vibration (Settings > Notifications), banners and the watch are not affected. **Safety: every default
 *   profile keeps at least the critical alarms** (danger level, lost link); only an explicit edit turns them off, and the
 *   Live screen then warns while that profile is active.
 */
data class SoundProfile(
    val id: String,
    val name: String = "",
    val ticks: Boolean,
    val voice: Boolean,
    val alarms: AlarmSounds = AlarmSounds.ALL,
    val hidden: Boolean = false,
)

/** The profile list, its compact persisted form and the mapping to [AudioConfig]. Pure; unit-tested. */
object SoundProfiles {
    const val MAX_NAME = 24

    fun defaults(): List<SoundProfile> = listOf(
        SoundProfile(SoundProfileIds.SILENT, ticks = false, voice = false, alarms = AlarmSounds.CRITICAL),
        SoundProfile(SoundProfileIds.ALERTS, ticks = false, voice = false),
        SoundProfile(SoundProfileIds.TICKS, ticks = true, voice = false),
        SoundProfile(SoundProfileIds.TICKS_VOICE, ticks = true, voice = true),
    )

    /**
     * Compact persisted form: one line per profile, `id|ticks|voice|alarms|hidden|name` (flags `0`/`1`, alarms `0`/`1`/`2`), in picker
     * order. Empty when the list equals the defaults, so an untouched install stores nothing.
     */
    fun encode(list: List<SoundProfile>): String {
        val clean = normalize(list)
        if (clean == defaults()) return ""
        return clean.joinToString("\n") { p ->
            listOf(p.id, p.ticks.bit(), p.voice.bit(), p.alarms.code.toString(), p.hidden.bit(), sanitizeName(p.name)).joinToString("|")
        }
    }

    /** Never fails: unknown ids are dropped, missing built-ins come back at their defaults, at least one stays visible. */
    fun decode(raw: String): List<SoundProfile> {
        if (raw.isBlank()) return defaults()
        val parsed = raw.lines().mapNotNull { line ->
            val f = line.split('|', limit = 6)
            if (f.size < 5 || f[0] !in SoundProfileIds.builtIn) return@mapNotNull null
            SoundProfile(
                id = f[0], ticks = f[1] == "1", voice = f[2] == "1", alarms = AlarmSounds.fromCode(f[3].firstOrNull()), hidden = f[4] == "1",
                name = sanitizeName(f.getOrElse(5) { "" }),
            )
        }
        return normalize(parsed)
    }

    /** Unique ids, every built-in present (missing ones appended at their defaults), at least one visible. */
    fun normalize(list: List<SoundProfile>): List<SoundProfile> {
        val seen = LinkedHashMap<String, SoundProfile>()
        for (p in list) if (p.id in SoundProfileIds.builtIn && p.id !in seen) seen[p.id] = p.copy(name = sanitizeName(p.name))
        for (d in defaults()) if (d.id !in seen) seen[d.id] = d
        val out = seen.values.toList()
        return if (out.all { it.hidden }) out.map { if (it.id == SoundProfileIds.TICKS_VOICE) it.copy(hidden = false) else it } else out
    }

    fun sanitizeName(name: String): String =
        name.filter { it != '|' && it != '\n' && it != '\r' && it != '\t' }.trim().take(MAX_NAME)

    /** All profiles of [config] in picker order, hidden ones included. */
    fun all(config: AudioConfig): List<SoundProfile> = decode(config.soundProfiles)

    /** The profiles the picker lists: the visible ones, plus the active one if it was hidden afterwards. */
    fun picker(config: AudioConfig): List<SoundProfile> {
        val active = config.soundProfile
        return all(config).filter { !it.hidden || it.id == active }
    }

    /** The active profile; an unknown id falls back to "Ticks + voice", which is how the app always sounded. */
    fun resolve(config: AudioConfig): SoundProfile {
        val list = all(config)
        return list.firstOrNull { it.id == config.soundProfile } ?: list.first { it.id == SoundProfileIds.TICKS_VOICE }
    }

    /**
     * What the audio layer actually plays: [config] masked by the active profile. Ticks off -> tick style OFF; voice
     * off -> no periodic announcements. Everything else is untouched, and an enabled component stays as restrictive
     * as the Sound settings (tick style "Off" stays silent under "Ticks"). With the default profile this is the
     * identity, so existing installs sound exactly as before.
     */
    fun effective(config: AudioConfig): AudioConfig {
        val p = resolve(config)
        return config.copy(
            soundMode = if (p.ticks) config.soundMode else SoundMode.OFF,
            announceEnabled = config.announceEnabled && p.voice,
        )
    }

    /** True when the active profile mutes every alarm sound (only reachable by an explicit edit). */
    fun alarmsSilenced(config: AudioConfig): Boolean = resolve(config).alarms == AlarmSounds.OFF

    /** True when the active profile lets some alarms through only (Silent by default). */
    fun alarmsCriticalOnly(config: AudioConfig): Boolean = resolve(config).alarms == AlarmSounds.CRITICAL

    /**
     * Whether an alarm of [level] may sound in the app's audio under [sounds]. A lost link ([AlarmLevel.CONNECTION_LOST])
     * and danger-level alarms always pass [AlarmSounds.CRITICAL].
     */
    fun allows(sounds: AlarmSounds, level: AlarmLevel): Boolean = when (sounds) {
        AlarmSounds.ALL -> true
        AlarmSounds.CRITICAL -> level >= AlarmLevel.DANGER
        AlarmSounds.OFF -> false
    }

    /** Replaces one profile, returning the settings fields to store. */
    fun update(config: AudioConfig, list: List<SoundProfile>): AudioConfig = config.copy(soundProfiles = encode(list))

    private fun Boolean.bit() = if (this) "1" else "0"
}

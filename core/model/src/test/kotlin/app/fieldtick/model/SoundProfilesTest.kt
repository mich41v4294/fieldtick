package app.fieldtick.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SoundProfilesTest {
    private fun cfg(profile: String = SoundProfileIds.TICKS_VOICE, edits: String = "", mode: SoundMode = SoundMode.MIXED, announce: Boolean = true) =
        AudioConfig(soundMode = mode, announceEnabled = announce, soundProfile = profile, soundProfiles = edits)

    @Test
    fun `default profile is the identity so existing installs sound as before`() {
        val c = AudioConfig()
        assertThat(c.soundProfile).isEqualTo(SoundProfileIds.TICKS_VOICE)
        assertThat(SoundProfiles.effective(c)).isEqualTo(c)
        // Also with a customised tick style and announcements switched off by the user.
        val custom = cfg(mode = SoundMode.VARIO, announce = false)
        assertThat(SoundProfiles.effective(custom)).isEqualTo(custom)
    }

    @Test
    fun `silent and alerts only switch ticks and voice off without touching the settings`() {
        for (id in listOf(SoundProfileIds.SILENT, SoundProfileIds.ALERTS)) {
            val c = cfg(id, mode = SoundMode.GEIGER)
            val e = SoundProfiles.effective(c)
            assertThat(e.soundMode).isEqualTo(SoundMode.OFF)
            assertThat(e.announceEnabled).isFalse()
            // The underlying settings are untouched: leaving the profile brings the Geiger style back.
            assertThat(SoundProfiles.effective(c.copy(soundProfile = SoundProfileIds.TICKS_VOICE)).soundMode).isEqualTo(SoundMode.GEIGER)
        }
    }

    @Test
    fun `ticks profile keeps ticks but no voice, and never forces a component on`() {
        assertThat(SoundProfiles.effective(cfg(SoundProfileIds.TICKS)).soundMode).isEqualTo(SoundMode.MIXED)
        assertThat(SoundProfiles.effective(cfg(SoundProfileIds.TICKS)).announceEnabled).isFalse()
        // Tick style "Off" in the settings stays silent under a profile that allows ticks.
        assertThat(SoundProfiles.effective(cfg(SoundProfileIds.TICKS, mode = SoundMode.OFF)).soundMode).isEqualTo(SoundMode.OFF)
        // Voice allowed, but announcements are off in the settings: still off.
        assertThat(SoundProfiles.effective(cfg(announce = false)).announceEnabled).isFalse()
    }

    @Test
    fun `safety - every default profile still plays alarms, silent only the critical ones`() {
        val defaults = SoundProfiles.defaults()
        assertThat(defaults.map { it.alarms }).containsExactly(AlarmSounds.CRITICAL, AlarmSounds.ALL, AlarmSounds.ALL, AlarmSounds.ALL).inOrder()
        assertThat(defaults.none { it.alarms == AlarmSounds.OFF }).isTrue()
        assertThat(SoundProfiles.alarmsSilenced(cfg(SoundProfileIds.SILENT))).isFalse()
        assertThat(SoundProfiles.alarmsCriticalOnly(cfg(SoundProfileIds.SILENT))).isTrue()
        // Critical lets danger and a lost link through, not the lower levels.
        assertThat(SoundProfiles.allows(AlarmSounds.CRITICAL, AlarmLevel.DANGER)).isTrue()
        assertThat(SoundProfiles.allows(AlarmSounds.CRITICAL, AlarmLevel.CONNECTION_LOST)).isTrue()
        assertThat(SoundProfiles.allows(AlarmSounds.CRITICAL, AlarmLevel.WARNING)).isFalse()
        assertThat(SoundProfiles.allows(AlarmSounds.ALL, AlarmLevel.NOTICE)).isTrue()
        assertThat(SoundProfiles.allows(AlarmSounds.OFF, AlarmLevel.DANGER)).isFalse()
    }

    @Test
    fun `alarms can only be silenced by an explicit edit`() {
        val edited = SoundProfiles.defaults().map { if (it.id == SoundProfileIds.SILENT) it.copy(alarms = AlarmSounds.OFF) else it }
        val c = cfg(SoundProfileIds.SILENT, edits = SoundProfiles.encode(edited))
        assertThat(SoundProfiles.alarmsSilenced(c)).isTrue()
        // Other profiles are not affected by that edit.
        assertThat(SoundProfiles.alarmsSilenced(c.copy(soundProfile = SoundProfileIds.ALERTS))).isFalse()
    }

    @Test
    fun `encoding round trips edits, names, order and hidden`() {
        val list = SoundProfiles.defaults().reversed().map {
            if (it.id == SoundProfileIds.TICKS) it.copy(name = "Walk", voice = true, hidden = true) else it
        }
        val back = SoundProfiles.decode(SoundProfiles.encode(list))
        assertThat(back).isEqualTo(list)
        assertThat(SoundProfiles.encode(SoundProfiles.defaults())).isEmpty()
        assertThat(SoundProfiles.decode("")).isEqualTo(SoundProfiles.defaults())
    }

    @Test
    fun `decoding is forgiving - garbage, unknown ids, missing built-ins, all hidden`() {
        assertThat(SoundProfiles.decode("nonsense\n||||")).isEqualTo(SoundProfiles.defaults())
        val partial = SoundProfiles.decode("ticks|1|1|2|0|Mine\nunknown|1|1|2|0|X")
        assertThat(partial.map { it.id }).containsExactly("ticks", "silent", "alerts", "ticks_voice").inOrder()
        assertThat(partial.first().name).isEqualTo("Mine")
        val allHidden = SoundProfiles.decode(SoundProfileIds.builtIn.joinToString("\n") { "$it|1|1|2|1|" })
        assertThat(allHidden.any { !it.hidden }).isTrue()
        // An alarms flag that is not 0/1/2 falls back to the safe value (all alarms).
        assertThat(SoundProfiles.decode("silent|0|0|x|0|").first { it.id == "silent" }.alarms).isEqualTo(AlarmSounds.ALL)
    }

    @Test
    fun `names are sanitised and cannot break the encoding`() {
        val p = SoundProfiles.defaults().map { if (it.id == "ticks") it.copy(name = "a|b\nc\td" + "x".repeat(40)) else it }
        val name = SoundProfiles.decode(SoundProfiles.encode(p)).first { it.id == "ticks" }.name
        assertThat(name).doesNotContain("|")
        assertThat(name).doesNotContain("\n")
        assertThat(name.length).isAtMost(SoundProfiles.MAX_NAME)
    }

    @Test
    fun `unknown active id falls back to ticks plus voice and picker keeps the hidden active profile`() {
        assertThat(SoundProfiles.resolve(cfg("gone")).id).isEqualTo(SoundProfileIds.TICKS_VOICE)
        val hiddenTicks = SoundProfiles.defaults().map { if (it.id == "ticks") it.copy(hidden = true) else it }
        val edits = SoundProfiles.encode(hiddenTicks)
        assertThat(SoundProfiles.picker(cfg(edits = edits)).map { it.id }).doesNotContain("ticks")
        assertThat(SoundProfiles.picker(cfg("ticks", edits)).map { it.id }).contains("ticks")
    }

    @Test
    fun `a profile saved by a later version with a missing field is read safely (migration of the old no-profile state)`() {
        // Old installs have neither key: defaults apply and the app sounds as before.
        val old = AudioConfig(soundMode = SoundMode.GEIGER)
        assertThat(SoundProfiles.resolve(old).id).isEqualTo(SoundProfileIds.TICKS_VOICE)
        assertThat(SoundProfiles.picker(old).map { it.id }).containsExactlyElementsIn(SoundProfileIds.builtIn).inOrder()
    }
}

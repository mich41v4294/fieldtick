package app.fieldtick.data.settings

import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import app.fieldtick.model.AlarmSounds
import app.fieldtick.model.AppSettings
import app.fieldtick.model.AudioConfig
import app.fieldtick.model.SoundProfileIds
import app.fieldtick.model.SoundProfiles
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The quick sound profiles in the DataStore codec and in the settings backup. */
@RunWith(RobolectricTestRunner::class)
class SoundProfilePersistenceTest {
    private val edited = SoundProfiles.defaults().map {
        if (it.id == SoundProfileIds.SILENT) it.copy(name = "Quiet", alarms = AlarmSounds.OFF, hidden = true) else it
    }
    private val custom = AppSettings(
        audio = AudioConfig(soundProfile = SoundProfileIds.ALERTS, soundProfiles = SoundProfiles.encode(edited)),
    )

    @Test fun `legacy preferences without profile keys keep the old sound`() {
        val s = SettingsCodec.readSettings(emptyPreferences())
        assertThat(s.audio.soundProfile).isEqualTo(SoundProfileIds.TICKS_VOICE)
        assertThat(s.audio.soundProfiles).isEmpty()
        assertThat(SoundProfiles.effective(s.audio)).isEqualTo(s.audio)
    }

    @Test fun `profile choice and edits round trip through the codec`() {
        val p = mutablePreferencesOf()
        SettingsCodec.writeSettings(p, custom)
        assertThat(SettingsCodec.readSettings(p)).isEqualTo(custom)
    }

    @Test fun `garbage in the store falls back instead of crashing`() {
        val p = mutablePreferencesOf(
            stringPreferencesKey("audio.soundProfile") to "disco",
            stringPreferencesKey("audio.soundProfiles") to "\u0000|||\nfoo",
        )
        val a = SettingsCodec.readSettings(p).audio
        assertThat(a.soundProfile).isEqualTo(SoundProfileIds.TICKS_VOICE)
        assertThat(SoundProfiles.all(a)).isEqualTo(SoundProfiles.defaults())
    }

    @Test fun `backup file round trips profiles and reports them in a diff`() {
        val json = AppSettingsJson.encode(custom, createdAtWallMs = 1_735_000_000_000L, appVersion = "0.1.0")
        val decoded = AppSettingsJson.decode(json).settings
        assertThat(decoded.audio).isEqualTo(custom.audio)
        assertThat(AppSettingsJson.diff(custom, decoded)).isEmpty()
        assertThat(AppSettingsJson.diff(AppSettings(), custom).map { it.key }).containsAtLeast("soundProfile", "soundProfiles")
    }

    @Test fun `an old backup without profiles restores to the defaults`() {
        val json = AppSettingsJson.encode(AppSettings(), createdAtWallMs = 1L, appVersion = "0.1.0")
        val root = org.json.JSONObject(json)
        val audio = root.getJSONObject("settings").getJSONObject("audio")
        audio.remove("soundProfile"); audio.remove("soundProfiles")
        val stripped = root.toString()
        assertThat(stripped).doesNotContain("soundProfile")
        val a = AppSettingsJson.decode(stripped).settings.audio
        assertThat(a.soundProfile).isEqualTo(SoundProfileIds.TICKS_VOICE)
        assertThat(SoundProfiles.all(a)).isEqualTo(SoundProfiles.defaults())
    }
}

package app.fieldtick.data.settings

import app.fieldtick.model.AlarmConfig
import app.fieldtick.model.AppearanceMode
import app.fieldtick.model.AppSettings
import app.fieldtick.model.AudioConfig
import app.fieldtick.model.DisplayConfig
import app.fieldtick.model.DoseRateUnit
import app.fieldtick.model.MapStyle
import app.fieldtick.model.SoundMode
import app.fieldtick.model.WatchSpeakerMode
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AppSettingsJsonTest {

    @Test
    fun roundTrip_preservesAllSettings() {
        val original = AppSettings(
            alarm = AlarmConfig(doseRateNotice = 2.5, doseRateWarning = 15.0, doseRateDanger = 120.0, hotspotSigma = 5.0),
            audio = AudioConfig(soundMode = SoundMode.VARIO, volume = 0.45f, announceIntervalS = 120, ttsLanguageTag = "cs-CZ"),
            display = DisplayConfig(doseRateUnit = DoseRateUnit.NANO_SV_H, sunlightMode = true, gloveMode = true, appearance = AppearanceMode.DARK),
            watch = app.fieldtick.model.WatchConfig(hapticGeiger = true, relayHz = 4, speaker = WatchSpeakerMode.ALARMS),
            map = app.fieldtick.model.MapConfig(style = MapStyle.SATELLITE, heatCellMeters = 8, recordTrack = false),
            sharing = app.fieldtick.model.SharingConfig(privateByDefault = true, sharePrivateFindsViaMqtt = true, blurMeters = 1000, observerName = "Alex"),
        )
        val json = AppSettingsJson.encode(original, createdAtWallMs = 1_735_000_000_000L, appVersion = "0.1.0")
        assertThat(AppSettingsJson.matches(json)).isTrue()
        val decoded = AppSettingsJson.decode(json)

        assertThat(decoded.version).isEqualTo(1)
        assertThat(decoded.appVersion).isEqualTo("0.1.0")
        assertThat(decoded.settings).isEqualTo(original)
        assertThat(decoded.ignoredKeys).isEmpty()
        assertThat(AppSettingsJson.diff(original, decoded.settings)).isEmpty()
    }

    @Test
    fun privateFindsMqttSharingDefaultsOffForLegacyJsonAndRoundTrips() {
        val legacy = """
            {"schema":"fieldtick.app-settings","version":1,"settings":{}}
        """.trimIndent()
        assertThat(AppSettingsJson.decode(legacy).settings.sharing.sharePrivateFindsViaMqtt).isFalse()

        val original = AppSettings(
            sharing = app.fieldtick.model.SharingConfig(sharePrivateFindsViaMqtt = true),
        )
        val json = AppSettingsJson.encode(original, createdAtWallMs = 1L, appVersion = "test")
        assertThat(AppSettingsJson.decode(json).settings.sharing.sharePrivateFindsViaMqtt).isTrue()
    }

    @Test
    fun ignoresSecrets_andComputesDiffOnPartialImport() {
        val base = AppSettings()
        val incoming = """
            {
              "schema": "fieldtick.app-settings",
              "version": 1,
              "oauthToken": "super-secret-value",
              "settings": {
                "display": {
                  "gloveMode": true,
                  "doseRateUnit": "MICRO_R_H"
                },
                "deviceAddress": "AA:BB:CC:DD:EE:FF",
                "alarm": {
                  "doseRateWarning": 25.0,
                  "apiKey": "never-import"
                }
              }
            }
        """.trimIndent()

        val decoded = AppSettingsJson.decode(incoming, base = base)
        assertThat(decoded.settings.display.gloveMode).isTrue()
        assertThat(decoded.settings.display.doseRateUnit).isEqualTo(DoseRateUnit.MICRO_R_H)
        assertThat(decoded.settings.alarm.doseRateWarning).isEqualTo(25.0)
        // Unspecified fields keep base values
        assertThat(decoded.settings.alarm.doseRateDanger).isEqualTo(base.alarm.doseRateDanger)
        assertThat(decoded.ignoredKeys).containsAtLeast("oauthToken", "settings.deviceAddress", "alarm.apiKey")

        val diffs = AppSettingsJson.diff(base, decoded.settings)
        assertThat(diffs.map { "${it.section}.${it.key}" })
            .containsExactly("alarm.doseRateWarning", "display.doseRateUnit", "display.gloveMode")
    }
}

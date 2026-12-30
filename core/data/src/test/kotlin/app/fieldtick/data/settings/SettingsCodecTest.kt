package app.fieldtick.data.settings

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import app.fieldtick.model.AlarmConfig
import app.fieldtick.model.AppearanceMode
import app.fieldtick.model.AnnounceItem
import app.fieldtick.model.AppSettings
import app.fieldtick.model.AudioConfig
import app.fieldtick.model.DisplayConfig
import app.fieldtick.model.DoseRateUnit
import app.fieldtick.model.HeroValue
import app.fieldtick.model.MapConfig
import app.fieldtick.model.MapStyle
import app.fieldtick.model.SharingConfig
import app.fieldtick.model.SoundMode
import app.fieldtick.model.WatchConfig
import app.fieldtick.model.WatchSpeakerMode
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SettingsCodecTest {
    private val custom = AppSettings(
        alarm = AlarmConfig(
            doseRateNotice = 0.5, doseRateWarning = 5.0, doseRateDanger = 50.0, relativeEnabled = false,
            relativeInteresting = 2.5, relativeHot = 8.0, hotspotEnabled = false, hotspotSigma = 5.0,
            sessionDoseEnabled = false, sessionDoseMicroSv = 20.0, noDataWarnMs = 3_000, noDataAlarmMs = 9_000,
            detectorBatteryWarnPct = 30, detectorBatteryCriticalPct = 5, phoneBatteryWarnPct = 25,
            phoneBatteryCriticalPct = 7, writeDeviceAlarms = false, peakLocatorAvailable = false,
            connectionAlertsEnabled = false, connectionAlertsOnWatch = false, connectionReAlertMs = 300_000, announceReconnect = false,
        ),
        audio = AudioConfig(
            soundMode = SoundMode.VARIO, volume = 0.3f, announceEnabled = false, announceIntervalS = 30,
            announceMinChangePct = 10, announceItems = setOf(AnnounceItem.CPS, AnnounceItem.SESSION_DOSE),
            headsetButtonAnnounces = false, alarmsOnPhoneSpeaker = true, ttsLanguageTag = "cs-CZ", speechRate = 1.3f,
        ),
        display = DisplayConfig(HeroValue.CPS, DoseRateUnit.NANO_SV_H, sunlightMode = true, gloveMode = true, keepScreenOn = true, dynamicColor = false, appearance = AppearanceMode.DARK, pictureInPicture = false, valueDisplay = app.fieldtick.model.ValueDisplay.DETECTOR),
        watch = WatchConfig(hapticGeiger = true, relayHz = 2, speaker = WatchSpeakerMode.ALARMS_AND_READINGS, speakerChangedAtMs = 1_766_000_000_000),
        map = MapConfig(MapStyle.SATELLITE, heatCellMeters = 8, recordTrack = false, spectraAlongWalk = false, spectraIntervalS = 40),
        sharing = SharingConfig(privateByDefault = false, sharePrivateFindsViaMqtt = true, blurMeters = 100, observerName = "Alex N.", trimStartEndMeters = 250, trimStartEndMinutes = 10),
        doseLog = app.fieldtick.model.DoseLogConfig(startDate = "2026-01-15", includeImported = true, backgroundMicroSvH = 0.12, dayLevelMicroSv = 5.0, monthLevelMicroSv = 100.0, yearLevelMicroSv = 1_000.0),
    )

    @Test fun emptyPreferencesGiveDefaults() {
        assertThat(SettingsCodec.readSettings(emptyPreferences())).isEqualTo(AppSettings())
        assertThat(SettingsCodec.readDevice(emptyPreferences())).isEqualTo(DeviceMemory())
    }

    @Test fun legacyPreferencesDefaultToAutoAppearance() {
        val legacy = mutablePreferencesOf(booleanPreferencesKey("display.dynamicColor") to false)
        val settings = SettingsCodec.readSettings(legacy)
        assertThat(settings.display.appearance).isEqualTo(AppearanceMode.AUTO)
        assertThat(settings.display.dynamicColor).isFalse()
    }

    @Test fun privateFindsMqttSharingDefaultsOffAndRoundTrips() {
        assertThat(SettingsCodec.readSettings(emptyPreferences()).sharing.sharePrivateFindsViaMqtt).isFalse()

        val p = mutablePreferencesOf()
        val enabled = AppSettings(sharing = SharingConfig(sharePrivateFindsViaMqtt = true))
        SettingsCodec.writeSettings(p, enabled)
        assertThat(SettingsCodec.readSettings(p).sharing.sharePrivateFindsViaMqtt).isTrue()

        SettingsCodec.writeSettings(p, enabled.copy(sharing = enabled.sharing.copy(sharePrivateFindsViaMqtt = false)))
        assertThat(SettingsCodec.readSettings(p).sharing.sharePrivateFindsViaMqtt).isFalse()
    }

    @Test fun unknownAppearanceFallsBackToAuto() {
        val p = mutablePreferencesOf(stringPreferencesKey("display.appearance") to "SEPIA")
        assertThat(SettingsCodec.readSettings(p).display.appearance).isEqualTo(AppearanceMode.AUTO)
    }

    @Test fun roundTripAllFields() {
        val p = mutablePreferencesOf()
        SettingsCodec.writeSettings(p, custom)
        assertThat(SettingsCodec.readSettings(p)).isEqualTo(custom)
    }

    @Test fun emptyAnnounceSetRoundTrips() {
        val s = AppSettings(audio = AudioConfig(announceItems = emptySet()))
        val p = mutablePreferencesOf()
        SettingsCodec.writeSettings(p, s)
        assertThat(SettingsCodec.readSettings(p).audio.announceItems).isEmpty()
    }

    @Test fun nullTtsLanguageRemovesKey() {
        val p = mutablePreferencesOf()
        SettingsCodec.writeSettings(p, custom)
        SettingsCodec.writeSettings(p, custom.copy(audio = custom.audio.copy(ttsLanguageTag = null)))
        assertThat(SettingsCodec.readSettings(p).audio.ttsLanguageTag).isNull()
    }

    @Test fun unknownEnumsAndWrongTypesFallBack() {
        val p = mutablePreferencesOf(
            stringPreferencesKey("audio.soundMode") to "QUANTUM",
            stringPreferencesKey("display.doseRateUnit") to "MILLI_REM",
            stringSetPreferencesKey("audio.announceItems") to setOf("CPS", "FUTURE_ITEM"),
            intPreferencesKey("alarm.doseRateNotice") to 5, // wrong type (was Double)
            stringPreferencesKey("some.future.key") to "ignored",
        )
        val s = SettingsCodec.readSettings(p)
        assertThat(s.audio.soundMode).isEqualTo(SoundMode.MIXED)
        assertThat(s.display.doseRateUnit).isEqualTo(DoseRateUnit.MICRO_SV_H)
        assertThat(s.audio.announceItems).containsExactly(AnnounceItem.CPS)
        assertThat(s.alarm.doseRateNotice).isEqualTo(1.0)
        // writing keeps unknown keys
        SettingsCodec.writeSettings(p, s)
        assertThat(p[stringPreferencesKey("some.future.key")]).isEqualTo("ignored")
    }

    @Test fun invalidNumbersAreSanitised() {
        val p = mutablePreferencesOf(
            doublePreferencesKey("alarm.doseRateWarning") to Double.NaN,
            doublePreferencesKey("alarm.hotspotSigma") to -3.0,
            floatPreferencesKey("audio.volume") to 7f,
            intPreferencesKey("watch.relayHz") to 0,
            intPreferencesKey("audio.announceIntervalS") to -1,
        )
        val s = SettingsCodec.readSettings(p)
        assertThat(s.alarm.doseRateWarning).isEqualTo(10.0)
        assertThat(s.alarm.hotspotSigma).isEqualTo(4.0)
        assertThat(s.audio.volume).isEqualTo(1f)
        assertThat(s.watch.relayHz).isEqualTo(1)
        assertThat(s.audio.announceIntervalS).isEqualTo(60)
    }

    @Test fun deviceMemoryRoundTrip() {
        val d = DeviceMemory(
            lastDeviceAddress = "AA:BB:CC:DD:EE:FF", lastDeviceName = "RC-110-001234", autoResume = false,
            backgrounds = mapOf("RC-110-001234" to DeviceBackground(18.5, 0.24, 1_766_000_000_000), "RC-103-9" to DeviceBackground(7.0, 0.23, 5, cpsSigma = 0.12, captureDurationS = 487.5)),
        )
        val p = mutablePreferencesOf()
        SettingsCodec.writeDevice(p, d)
        assertThat(SettingsCodec.readDevice(p)).isEqualTo(d)
        // removing a background removes its key
        SettingsCodec.writeDevice(p, d.copy(backgrounds = d.backgrounds - "RC-103-9", lastDeviceName = null))
        val back = SettingsCodec.readDevice(p)
        assertThat(back.backgrounds.keys).containsExactly("RC-110-001234")
        assertThat(back.lastDeviceName).isNull()
        // settings and device memory don't interfere
        assertThat(SettingsCodec.readSettings(p)).isEqualTo(AppSettings())
    }

    @Test fun deviceDriverIdRoundTrip() {
        // Stored before the driver layer: no key → null (reads as "radiacode").
        val legacy = mutablePreferencesOf()
        SettingsCodec.writeDevice(legacy, DeviceMemory(lastDeviceAddress = "AA:BB:CC:DD:EE:FF", lastDeviceName = "RC-110-1"))
        val read = SettingsCodec.readDevice(legacy)
        assertThat(read.lastDeviceDriverId).isNull()
        assertThat(read.lastDeviceDriverIdOrDefault).isEqualTo("radiacode")
        assertThat(legacy.asMap().keys.map { it.name }).doesNotContain("device.lastDriverId")

        val d = DeviceMemory(lastDeviceAddress = "11:22:33:44:55:66", lastDeviceName = "SC-1", lastDeviceDriverId = "scinticore")
        val p = mutablePreferencesOf()
        SettingsCodec.writeDevice(p, d)
        assertThat(SettingsCodec.readDevice(p)).isEqualTo(d)
        assertThat(SettingsCodec.readDevice(p).lastDeviceDriverIdOrDefault).isEqualTo("scinticore")

        // Forgetting the address forgets the driver too.
        SettingsCodec.writeDevice(p, d.copy(lastDeviceAddress = null, lastDeviceName = null))
        assertThat(SettingsCodec.readDevice(p)).isEqualTo(DeviceMemory())
    }

    @Test fun garbledBackgroundIgnored() {
        assertThat(SettingsCodec.decodeBackground("1,5;2;3")).isNull()
        assertThat(SettingsCodec.decodeBackground("NaN;2;3")).isNull()
        assertThat(SettingsCodec.decodeBackground("1;2")).isNull()
        assertThat(SettingsCodec.decodeBackground("1.5;0.2;9")).isEqualTo(DeviceBackground(1.5, 0.2, 9))
        assertThat(SettingsCodec.decodeBackground("1.5;0.2;9;-1;60")).isEqualTo(DeviceBackground(1.5, 0.2, 9, captureDurationS = 60.0))
        assertThat(SettingsCodec.decodeBackground("1.5;0.2;9;abc;NaN")).isEqualTo(DeviceBackground(1.5, 0.2, 9))
    }

    @Test fun backgroundCodecIsBackwardAndForwardCompatible() {
        // Values stored by v1 of the codec (3 fields) still decode, σ and duration unknown.
        val old = SettingsCodec.decodeBackground("18.5;0.24;1766000000000")!!
        assertThat(old).isEqualTo(DeviceBackground(18.5, 0.24, 1_766_000_000_000))
        assertThat(old.cpsSigma).isNull()
        assertThat(old.captureDurationS).isNull()
        // New fields round-trip; unknown ones are written empty.
        val full = DeviceBackground(18.5, 0.24, 7, cpsSigma = 0.19, captureDurationS = 512.0)
        assertThat(SettingsCodec.decodeBackground(SettingsCodec.encodeBackground(full))).isEqualTo(full)
        assertThat(SettingsCodec.encodeBackground(DeviceBackground(1.0, 0.1, 2))).isEqualTo("1.0;0.1;2;;")
        assertThat(SettingsCodec.decodeBackground("1.0;0.1;2;;")).isEqualTo(DeviceBackground(1.0, 0.1, 2))
        assertThat(SettingsCodec.decodeBackground("1.0;0.1;2;;30")).isEqualTo(DeviceBackground(1.0, 0.1, 2, captureDurationS = 30.0))
        // A future writer appending more fields must not lose what we understand.
        assertThat(SettingsCodec.decodeBackground("1.0;0.1;2;0.5;30;future")).isEqualTo(DeviceBackground(1.0, 0.1, 2, 0.5, 30.0))
    }
}

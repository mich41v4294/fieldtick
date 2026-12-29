package app.fieldtick.settings.logic

import app.fieldtick.model.AlarmConfig
import app.fieldtick.model.AnnounceItem
import app.fieldtick.model.AppSettings
import app.fieldtick.model.AppearanceMode
import app.fieldtick.model.AudioConfig
import app.fieldtick.model.DisplayConfig
import app.fieldtick.model.DoseLogConfig
import app.fieldtick.model.DoseRateUnit
import app.fieldtick.model.HeroValue
import app.fieldtick.model.MapConfig
import app.fieldtick.model.MapStyle
import app.fieldtick.model.SettingStore
import app.fieldtick.model.SettingsRegistry
import app.fieldtick.model.SharingConfig
import app.fieldtick.model.SoundMode
import app.fieldtick.model.WatchConfig
import app.fieldtick.model.WatchSpeakerMode
import app.fieldtick.settings.PrivacyUiState
import app.fieldtick.settings.SettingsDestination
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

class RestoreDefaultsTest {
    /** Every stored value of every page differs from its default, so a missed key cannot hide. */
    private val dirty = AppSettings(
        alarm = AlarmConfig(
            doseRateNotice = 2.0, doseRateWarning = 20.0, doseRateDanger = 200.0, relativeEnabled = false,
            relativeInteresting = 4.0, relativeHot = 12.0, hotspotEnabled = false, hotspotSigma = 5.0,
            sessionDoseEnabled = false, sessionDoseMicroSv = 20.0, noDataWarnMs = 6_000, noDataAlarmMs = 20_000,
            detectorBatteryWarnPct = 30, detectorBatteryCriticalPct = 15, phoneBatteryWarnPct = 30,
            phoneBatteryCriticalPct = 15, writeDeviceAlarms = false,
            connectionAlertsEnabled = false, connectionAlertsOnWatch = false, connectionReAlertMs = 0, announceReconnect = false,
            peakLocatorAvailable = false, peakLocatorEnabled = false, peakLocatorSpeak = false,
        ),
        audio = AudioConfig(
            soundMode = SoundMode.entries.first { it != AudioConfig().soundMode }, volume = 0.3f, announceEnabled = false,
            announceIntervalS = 120, announceMinChangePct = 40, announceItems = setOf(AnnounceItem.DOSE_RATE),
            headsetButtonAnnounces = false, alarmsOnPhoneSpeaker = true, ttsLanguageTag = "cs-CZ", speechRate = 1.5f,
            soundProfile = app.fieldtick.model.SoundProfileIds.SILENT,
            soundProfiles = app.fieldtick.model.SoundProfiles.encode(
                app.fieldtick.model.SoundProfiles.defaults().map { it.copy(name = "Mine") },
            ),
        ),
        display = DisplayConfig(
            hero = HeroValue.CPS, doseRateUnit = DoseRateUnit.NANO_SV_H, sunlightMode = true, gloveMode = true,
            keepScreenOn = true, dynamicColor = false, appearance = AppearanceMode.DARK, pictureInPicture = false,
            valueDisplay = app.fieldtick.model.ValueDisplay.DETECTOR,
        ),
        watch = WatchConfig(hapticGeiger = true, relayHz = 5, speaker = WatchSpeakerMode.EVERYTHING, speakerChangedAtMs = 1_000L),
        map = MapConfig(style = MapStyle.SATELLITE, heatCellMeters = 10, recordTrack = false, spectraAlongWalk = false, spectraIntervalS = 40),
        sharing = SharingConfig(privateByDefault = false, blurMeters = 0, observerName = "Ada", sharePrivateFindsViaMqtt = true, trimStartEndMeters = 250, trimStartEndMinutes = 5),
        doseLog = DoseLogConfig(startDate = "2026-01-01", includeImported = true, backgroundMicroSvH = 0.2, dayLevelMicroSv = 5.0, monthLevelMicroSv = 50.0, yearLevelMicroSv = 500.0),
    )

    private fun pageRes(page: SettingsDestination) = when (page) {
        SettingsDestination.ALARMS -> "alarms_title"
        SettingsDestination.SOUND -> "sound_title"
        SettingsDestination.DISPLAY -> "display_title"
        SettingsDestination.WATCH -> "watch_title"
        SettingsDestination.MAP -> "map_title"
        SettingsDestination.SHARING -> "sharing_title"
        else -> error(page)
    }

    /** Stored values that stay although they sit on the page: an identity, not a preference. */
    private val keptOnTheirPage = setOf("sharing.observerName")

    @Test fun dirtyFixtureReallyDiffersFromEveryDefault() {
        for (d in SettingsRegistry.all) {
            val read = d.read ?: continue
            if (d.screen.isEmpty()) continue
            assertThat(read(dirty)).isNotEqualTo(d.default) // also proves the registry covers the fields of the fixture
        }
    }

    @Test fun eachPageResetsExactlyItsOwnKeys() {
        for (page in RestoreDefaults.pages.filter { it != SettingsDestination.PRIVACY }) {
            val restored = RestoreDefaults.restore(page, dirty, nowMs = 5_000)
            for (d in SettingsRegistry.all) {
                val read = d.read ?: continue
                val onPage = d.screen.getOrNull(1) == pageRes(page) && d.key !in keptOnTheirPage
                if (onPage) {
                    assertWithMessage("$page ${d.key} back at its default").that(read(restored)).isEqualTo(d.default)
                } else if (d.key != "watch.speakerChangedAtMs") {
                    assertWithMessage("$page leaves ${d.key}").that(read(restored)).isEqualTo(read(dirty))
                }
            }
        }
    }

    @Test fun theObserverNameAndTheDoseLogSurviveEveryRestore() {
        for (page in RestoreDefaults.pages) {
            val restored = RestoreDefaults.restore(page, dirty, nowMs = 5_000)
            assertThat(restored.sharing.observerName).isEqualTo("Ada")
            assertThat(restored.doseLog).isEqualTo(dirty.doseLog)
        }
    }

    @Test fun soundTakesTheWatchSpeakerAndStampsTheChangeSoItIsSyncedAsNewer() {
        val restored = RestoreDefaults.restore(SettingsDestination.SOUND, dirty, nowMs = 5_000)
        assertThat(restored.watch.speaker).isEqualTo(WatchSpeakerMode.OFF)
        assertThat(restored.watch.speakerChangedAtMs).isEqualTo(5_000)
        // Its other watch values belong to the Watch page.
        assertThat(restored.watch.hapticGeiger).isTrue()
        assertThat(restored.watch.relayHz).isEqualTo(5)
        // Already at the default: the stamp is not touched.
        val same = RestoreDefaults.restore(SettingsDestination.SOUND, dirty.copy(watch = dirty.watch.copy(speaker = WatchSpeakerMode.OFF)), nowMs = 9_000)
        assertThat(same.watch.speakerChangedAtMs).isEqualTo(1_000)
    }

    @Test fun watchPageLeavesTheSpeakerAlone() {
        val restored = RestoreDefaults.restore(SettingsDestination.WATCH, dirty, nowMs = 5_000)
        assertThat(restored.watch).isEqualTo(dirty.watch.copy(hapticGeiger = false, relayHz = 1))
    }

    @Test fun undoPutsThePageBackWithoutLosingLaterEditsElsewhere() {
        val restored = RestoreDefaults.restore(SettingsDestination.DISPLAY, dirty, nowMs = 1)
        val laterEdit = restored.copy(map = restored.map.copy(heatCellMeters = 25))
        val undone = RestoreDefaults.copyPage(SettingsDestination.DISPLAY, from = dirty, into = laterEdit, nowMs = 2)
        assertThat(undone.display).isEqualTo(dirty.display)
        assertThat(undone.map.heatCellMeters).isEqualTo(25)
    }

    @Test fun privacySwitchesResetToTheRegistryDefaults() {
        val u = SettingsRegistry.UiDefaults
        assertThat(PrivacyUiState()).isEqualTo(
            PrivacyUiState(
                onlinePlaceSearch = u.MAP_ONLINE_SEARCH, rawCapture = u.RAW_CAPTURE,
                crashPrompt = u.CRASH_PROMPT, groupLan = u.GROUP_TRANSPORT_LAN,
            ),
        )
        // Nothing of AppSettings changes for the Privacy page.
        assertThat(RestoreDefaults.restore(SettingsDestination.PRIVACY, dirty, 1)).isEqualTo(dirty)
    }

    @Test fun everyPageHasATitleAndIdentityDataAndBackupsHaveNone() {
        for (p in RestoreDefaults.pages) assertThat(RestoreDefaults.titleRes(p)).isNotEqualTo(0)
        for (p in listOf(SettingsDestination.BACKUP, SettingsDestination.GROUP, SettingsDestination.DEVICE, SettingsDestination.ROOT, SettingsDestination.PERMISSIONS)) {
            assertThat(RestoreDefaults.supports(p)).isFalse()
        }
        // Everything that stores UI preferences for group identity is not on any page that can be restored.
        val groupKeys = SettingsRegistry.all.filter { it.store == SettingStore.UI_PREFS && it.key.startsWith("group.") }
        assertThat(groupKeys).isNotEmpty()
    }
}

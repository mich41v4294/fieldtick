package app.fieldtick.detector

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class FeaturesTest {
    private val alarmSpec = DeviceAlarmSpec(
        levels = 2,
        doseRateMicroSvH = AlarmRange(0.01, 400.0, 0.01),
        doseMicroSv = AlarmRange(0.01, 1e7, 0.01),
        countRateCps = AlarmRange(0.1, 5e4, 0.1),
    )

    /** RadiaCode-like: levels, per-event sources, sound and vibration switches. */
    private val full = Capabilities(
        supported = setOf(
            Capability.LIVE_COUNT_RATE, Capability.DEVICE_ALARM_LEVELS, Capability.ALERT_SOURCES, Capability.SOUND_CONTROL,
            Capability.VIBRATION_CONTROL, Capability.BATTERY, Capability.SPECTRUM,
        ),
        nominalReadingIntervalMs = 500, spectrum = SpectrumInfo(1024), deviceAlarmLevels = 2,
        alertSources = AlertSource.entries.toSet(), deviceAlarms = alarmSpec,
        display = DisplaySpec(0..9, listOf(5, 10), listOf(DisplayOrientation.AUTO), screenSwitch = true), deviceLanguages = listOf("en", "ru"),
    )

    /** Alarm levels only (no per-event masks, no switches). */
    private val levelsOnly = Capabilities(
        supported = setOf(Capability.LIVE_COUNT_RATE, Capability.DEVICE_ALARM_LEVELS, Capability.BATTERY),
        nominalReadingIntervalMs = 1000, deviceAlarmLevels = 2, deviceAlarms = DeviceAlarmSpec(2, doseRateMicroSvH = AlarmRange(0.1, 100.0, 0.1)),
    )

    /** A counter that only reports cps. */
    private val cpsOnly = Capabilities(setOf(Capability.LIVE_COUNT_RATE), nominalReadingIntervalMs = 1000)

    @Test fun backupAlarmAvailability() {
        assertThat(DetectorFeatures.support(DetectorFeature.BACKUP_ALARMS, full).availability).isEqualTo(Availability.AVAILABLE)
        val partial = DetectorFeatures.support(DetectorFeature.BACKUP_ALARMS, levelsOnly)
        assertThat(partial.availability).isEqualTo(Availability.PARTIAL)
        assertThat(partial.supported).containsExactly(FeaturePart.DOSE_RATE_LEVELS)
        assertThat(partial.missing).containsExactly(FeaturePart.CLICKS_OFF, FeaturePart.ALARM_SOUND, FeaturePart.ALARM_VIBRATION).inOrder()
        assertThat(DetectorFeatures.support(DetectorFeature.BACKUP_ALARMS, cpsOnly).availability).isEqualTo(Availability.UNSUPPORTED)
        assertThat(DetectorFeatures.support(DetectorFeature.BACKUP_ALARMS, null).availability).isEqualTo(Availability.UNKNOWN)
        assertThat(DetectorFeatures.support(DetectorFeature.DETECTOR_BATTERY_ALARM, cpsOnly).availability).isEqualTo(Availability.UNSUPPORTED)
        assertThat(DetectorFeatures.support(DetectorFeature.SPECTRUM, full).availability).isEqualTo(Availability.AVAILABLE)
        // A level-spec without dose-rate levels (e.g. count-rate alarms only) can't hold the dose-rate backup.
        val crOnly = levelsOnly.copy(deviceAlarms = DeviceAlarmSpec(2, countRateCps = AlarmRange(1.0, 100.0, 1.0)))
        assertThat(DetectorFeatures.support(DetectorFeature.BACKUP_ALARMS, crOnly).availability).isEqualTo(Availability.UNSUPPORTED)
    }

    @Test fun backupPlanWritesOnlyWhatTheDetectorSupports() {
        val p = BackupAlarms.plan(0.5, 2.0, full)!!
        assertThat(p.doseRateLevelsMicroSvH).containsExactly(0.5, 2.0).inOrder()
        assertThat(p.soundSources).isEqualTo(BackupAlarms.ALARMS_ONLY)
        assertThat(p.vibrationSources).doesNotContain(AlertSource.CLICKS)
        assertThat(p.soundOn).isTrue()
        val q = BackupAlarms.plan(0.05, 200.0, levelsOnly)!!
        // Clamped into the detector's range; no masks or switches it doesn't have.
        assertThat(q.doseRateLevelsMicroSvH).containsExactly(0.1, 100.0).inOrder()
        assertThat(q.soundSources).isNull()
        assertThat(q.vibrationSources).isNull()
        assertThat(q.soundOn).isNull()
        assertThat(q.vibrationOn).isNull()
        assertThat(BackupAlarms.plan(0.5, 2.0, cpsOnly)).isNull()
        val oneLevel = levelsOnly.copy(deviceAlarms = DeviceAlarmSpec(1, doseRateMicroSvH = AlarmRange(0.1, 100.0, 0.1)))
        assertThat(BackupAlarms.plan(0.5, 2.0, oneLevel)!!.doseRateLevelsMicroSvH).containsExactly(0.5)
    }

    @Test fun capabilitiesRoundTripByName() {
        for (c in listOf(full, levelsOnly, cpsOnly)) assertThat(CapabilitiesJson.decode(CapabilitiesJson.encode(c))).isEqualTo(c)
        // Unknown (renamed/removed) names are dropped, not an error.
        val old = CapabilitiesJson.encode(cpsOnly).replace("\"LIVE_COUNT_RATE\"", "\"LIVE_COUNT_RATE\",\"SETTINGS_RESTORE\"")
        assertThat(CapabilitiesJson.decode(old)).isEqualTo(cpsOnly)
        assertThat(CapabilitiesJson.decode("nope")).isNull()
    }
}

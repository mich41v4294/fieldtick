package app.fieldtick.detector

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.junit.Test

class SettingsApiTest {
    private val id = DetectorIdentity("radiacode", "RadiaCode", "RC-110", "RC-110-000042", listOf(FirmwareComponent("application", "4.15", "Oct 15 2026")), storageKey = "RC-110-000042")

    private val full = DetectorSettings(
        displayBrightness = 5, displayAutoOffS = 120, displayOrientation = DisplayOrientation.LEFT, displayOn = true, backlightOn = false,
        soundOn = true, vibrationOn = false,
        soundSources = setOf(AlertSource.DOSE_RATE_ALARM_2, AlertSource.BUTTONS), vibrationSources = emptySet(),
        doseRateAlarmsMicroSvH = listOf(0.4, 1.2), doseAlarmsMicroSv = listOf(9999999.99, 10000000.0), countRateAlarmsCps = listOf(20.0, 60.5),
        doseUnit = DoseUnit.ROENTGEN, countRateUnit = CountRateUnit.CPM, language = "en",
        energyCalibration = listOf(5.578719615936279, 2.339699506759644, 3.706000081729144E-4),
        vendorValues = mapOf("reg.SOUND_VOL" to "3"),
    )

    @Test
    fun settingsRoundTripThroughCanonicalValues() {
        val v = full.toValues()
        assertThat(v["display.auto_off_s"]).isEqualTo("120")
        assertThat(v["sound.sources"]).isEqualTo("BUTTONS,DOSE_RATE_ALARM_2") // ordinal order
        assertThat(v["vibration.sources"]).isEqualTo("")
        assertThat(v["alarm.dose_rate.1"]).isEqualTo("0.4")
        assertThat(v["alarm.dose.2"]).isEqualTo("10000000") // plain, no exponent
        assertThat(v["calibration.a2"]).isEqualTo("0.0003706000081729144")
        assertThat(DetectorSettings.fromValues(v)).isEqualTo(full)
        assertThat(SettingKeys.groupOf("display.on")).isEqualTo(SettingGroup.STATE)
        assertThat(SettingKeys.groupOf("reg.SOUND_VOL")).isEqualTo(SettingGroup.VENDOR)
        assertThat(SettingKeys.groupOf("calibration.a0")).isEqualTo(SettingGroup.CALIBRATION)
    }

    @Test
    fun restorePlanComparesCanonicallyAndSkipsStateVendorAndUnsupported() {
        val current = full.toValues()
        val snap = LinkedHashMap(current).apply {
            put("display.brightness", "7")
            put("alarm.dose_rate.1", "0.40") // same number, different text
            put("sound.sources", "DOSE_RATE_ALARM_2,BUTTONS") // same set, other order
            put("display.on", "false") // live state: never restored
            put("reg.SOUND_VOL", "9") // vendor: never restored
            put("units.dose", "FURLONG") // malformed
            put("alarm.count_rate.3", "100") // the detector has no level 3
            put("calibration.a0", "0") // not included
        }
        val plan = SettingsRestore.plan(current, snap, SettingGroup.RESTORABLE).associateBy { it.key }
        assertThat(plan.keys).containsNoneOf("display.on", "reg.SOUND_VOL", "calibration.a0")
        assertThat(plan.getValue("display.brightness").action).isEqualTo(RestoreAction.WRITE)
        assertThat(plan.getValue("alarm.dose_rate.1").action).isEqualTo(RestoreAction.UNCHANGED)
        assertThat(plan.getValue("sound.sources").action).isEqualTo(RestoreAction.UNCHANGED)
        assertThat(plan.getValue("units.dose").action).isEqualTo(RestoreAction.SKIP)
        assertThat(plan.getValue("alarm.count_rate.3").note).contains("not supported")
        val withCal = SettingsRestore.plan(current, snap, SettingGroup.RESTORABLE + SettingGroup.CALIBRATION)
        assertThat(withCal.single { it.key == "calibration.a0" }.action).isEqualTo(RestoreAction.WRITE)
    }

    @Test
    fun restoreCommandOnlyIncludesCalibrationWhenAskedAndNeedsConfirmation() {
        val snap = DeviceSettingsSnapshot(id, 1, full.toValues())
        val plain = DetectorCommand.RestoreSettings(snap, include = SettingGroup.entries.toSet())
        assertThat(plain.effectiveGroups).containsExactlyElementsIn(SettingGroup.RESTORABLE)
        assertThat(plain.requires).doesNotContain(Capability.ENERGY_CALIBRATION_WRITE)
        assertThat(plain.needsConfirmation).isFalse()
        val cal = DetectorCommand.RestoreSettings(snap, includeCalibration = true)
        assertThat(cal.effectiveGroups).contains(SettingGroup.CALIBRATION)
        assertThat(cal.requires).contains(Capability.ENERGY_CALIBRATION_WRITE)
        assertThat(cal.needsConfirmation).isTrue()
        assertThat(cal.confirmed).isFalse()
    }

    @Test
    fun snapshotJsonRoundTripsAndCanLeaveTheSerialOut() {
        val snap = DeviceSettingsSnapshot(id, 1_798_027_200_000L, full.toValues())
        val json = snap.toJson()
        assertThat(json).contains("\"format\": \"fieldtick.detector-settings\"")
        val back = DeviceSettingsSnapshot.fromJson(json)
        assertThat(back.values).isEqualTo(snap.values)
        assertThat(back.values.keys.toList()).isEqualTo(snap.values.keys.toList())
        assertThat(back.identity.serial).isEqualTo("RC-110-000042")
        assertThat(back.identity.model).isEqualTo("RC-110")
        assertThat(back.identity.firmware.single().build).isEqualTo("Oct 15 2026")
        assertThat(back.takenAtWallMs).isEqualTo(1_798_027_200_000L)
        assertThat(back.settings).isEqualTo(full)
        val anon = snap.toJson(includeSerial = false)
        assertThat(anon).doesNotContain("000042")
        assertThat(DeviceSettingsSnapshot.fromJson(anon).identity.serial).isEmpty()
        assertThat(runCatching { DeviceSettingsSnapshot.fromJson("{\"format\":\"other\"}") }.exceptionOrNull()).isInstanceOf(IllegalArgumentException::class.java)
        assertThat(runCatching { DeviceSettingsSnapshot.fromJson("nope") }.exceptionOrNull()).isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun confirmableCommandsAreRefusedBeforeReachingTheDriver() = runTest {
        val c = Confirming()
        c.handshake()
        assertThat(runCatching { c.execute(DetectorCommand.PowerOff()) }.exceptionOrNull()).isInstanceOf(ConfirmationRequiredException::class.java)
        assertThat(runCatching { c.execute(DetectorCommand.WriteRegister(0x0511, 1)) }.exceptionOrNull()).isInstanceOf(ConfirmationRequiredException::class.java)
        assertThat(c.performed).isEmpty()
        c.execute(DetectorCommand.PowerOff(confirm = true))
        assertThat(c.performed).containsExactly("PowerOff")
        // after a power-off every command fails as a state error, not as a lost link
        assertThat(runCatching { c.execute(DetectorCommand.WriteRegister(0x0511, 1, confirm = true)) }.exceptionOrNull())
            .isInstanceOf(DetectorStateException::class.java)
    }

    @Test
    fun alarmRangeIncludesItsEndsWithinHalfAStep() {
        val r = AlarmRange(0.01, 400.0, 0.01)
        assertThat(0.01 in r).isTrue()
        assertThat(400.004 in r).isTrue()
        assertThat(400.02 in r).isFalse()
        assertThat(Double.NaN in r).isFalse()
    }

    @Test
    fun destructiveSamplesAreAllConfirmable() {
        assertThat(DetectorCommand.destructiveSamples().all { it is ConfirmableCommand && it.needsConfirmation && !it.confirmed }).isTrue()
        assertThat(DetectorCommand.samples().none { it is ConfirmableCommand && it.needsConfirmation }).isTrue()
    }
}

private class Confirming : BaseDetectorConnection("fake", DriverEnvironment()) {
    val performed = ArrayList<String>()
    override suspend fun doHandshake() = HandshakeResult(
        DetectorIdentity("fake", "V", "M", "S", emptyList(), storageKey = "fake:S"),
        Capabilities(setOf(Capability.POWER_OFF, Capability.REGISTER_WRITE), 1000),
        DetectorProfile(10.0),
    )
    @Suppress("UNCHECKED_CAST")
    override suspend fun <R> perform(command: DetectorCommand<R>): R {
        performed += command.name
        if (command is DetectorCommand.PowerOff) { markPoweredOff(); return PowerOffResult(true) as R }
        return RegisterWriteResult(0, "", 4, null, 0, null, false) as R
    }
    override fun events(): Flow<DetectorEvent> = emptyFlow()
}

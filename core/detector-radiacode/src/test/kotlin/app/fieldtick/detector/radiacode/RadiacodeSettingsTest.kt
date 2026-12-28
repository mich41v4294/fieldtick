package app.fieldtick.detector.radiacode

import app.fieldtick.detector.AlertSource
import app.fieldtick.detector.ConfirmationRequiredException
import app.fieldtick.detector.CountRateUnit
import app.fieldtick.detector.Capability
import app.fieldtick.detector.DetectorClock
import app.fieldtick.detector.DetectorCommand
import app.fieldtick.detector.DetectorEvent
import app.fieldtick.detector.DetectorRejectedException
import app.fieldtick.detector.DetectorStateException
import app.fieldtick.detector.DeviceAlarmSettings
import app.fieldtick.detector.DeviceSettingsSnapshot
import app.fieldtick.detector.DisplayOrientation
import app.fieldtick.detector.DoseUnit
import app.fieldtick.detector.DriverEnvironment
import app.fieldtick.detector.RestoreStatus
import app.fieldtick.detector.SettingKeys
import app.fieldtick.detector.SettingGroup
import app.fieldtick.detector.SettingVerifyException
import app.fieldtick.protocol.Cmd
import app.fieldtick.protocol.Vsfr
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** The writable settings of the RadiaCode driver against the byte-level simulator. */
class RadiacodeSettingsTest {
    private fun TestScope.clock() = object : DetectorClock {
        override fun elapsedMs() = testScheduler.currentTime
        override fun wallMs() = 1_798_027_200_000L + testScheduler.currentTime
    }

    /** The bundled 4.15 configuration with the menu labelled in English and Russian, as bilingual firmware does. */
    private val bilingualConfig: String = app.fieldtick.protocol.DeviceConfig.bundled415().rawText.replace(
        Regex("VSFR_DISP_OFF_TIME=.*"),
        "VSFR_DISP_OFF_TIME=5 s|5 с;10 s|10 с;15 s|15 с;30 s|30 с;2 min|2 мин;5 min|5 мин",
    )

    private suspend fun TestScope.connect(bilingual: Boolean = true): Pair<RadiacodeSimulatedDetector, RadiacodeConnection> {
        val d = RadiacodeSimulatedDetector(clock(), 40.0)
        if (bilingual) d.sim.configurationText = bilingualConfig
        val c = RadiacodeDriver().create(d.transport, DriverEnvironment(clock())) as RadiacodeConnection
        c.handshake()
        d.sim.writeLog.clear()
        return d to c
    }

    private fun RadiacodeSimulatedDetector.writes(): List<Pair<Int, Int?>> = sim.writeLog.toList()

    /** The last WR_VIRT_SFR request on the wire for [id]: `[u32 len][u16 cmd][u8 0][u8 seq][u32 id][u32 value]`. */
    private fun RadiacodeSimulatedDetector.lastWireWrite(id: Int): ByteArray = transport.writes.map { it.second }.last { b ->
        b.size >= 12 && (b[4].toInt() and 0xFF) or ((b[5].toInt() and 0xFF) shl 8) == Cmd.WR_VIRT_SFR &&
            ((b[8].toInt() and 0xFF) or ((b[9].toInt() and 0xFF) shl 8)) == id
    }

    private fun ByteArray.hex() = joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    @Test
    fun capabilitiesComeFromTheDeviceConfiguration() = runTest {
        val (_, c) = connect()
        val caps = c.capabilities!!
        assertThat(caps.display!!.autoOffChoicesS).containsExactly(5, 10, 15, 30, 120, 300).inOrder()
        assertThat(caps.display!!.brightnessLevels).isEqualTo(0..9)
        assertThat(caps.display!!.orientations).containsExactly(DisplayOrientation.AUTO, DisplayOrientation.RIGHT, DisplayOrientation.LEFT)
        val a = caps.deviceAlarms!!
        assertThat(a.doseRateMicroSvH!!.min).isWithin(1e-9).of(0.01) // DR_AlarmMin_rem_h = 1e-6 → 1 µR/h
        assertThat(a.doseRateMicroSvH!!.max).isWithin(1e-9).of(400.0) // 4e-2 rem/h
        assertThat(a.doseRateMicroSvH!!.defaults).containsExactly(0.4, 1.2).inOrder()
        assertThat(a.doseMicroSv!!.max).isWithin(1e-3).of(1e7)
        assertThat(a.countRateCps!!.min).isWithin(1e-9).of(0.1)
        assertThat(a.countRateCps!!.max).isWithin(1e-9).of(50_000.0)
        assertThat(a.countRateCps!!.defaults).containsExactly(20.0, 60.0).inOrder()
        assertThat(caps.deviceLanguages).containsExactly("en", "ru")
        assertThat(Capability.DEVICE_LANGUAGE in caps.supported).isTrue()
    }

    @Test
    fun englishOnlyFirmwareOffersNoLanguageChoice() = runTest {
        // fw 4.15 as shipped: "5 s;10 s;…" and Language=English. The register exists but a write doesn't stick
        // (owner report, RC-103 4.15: wrote en, read back ru), so the option is not offered and not restored.
        val (d, c) = connect(bilingual = false)
        val caps = c.capabilities!!
        assertThat(caps.deviceLanguages).isEmpty()
        assertThat(Capability.DEVICE_LANGUAGE in caps.supported).isFalse()
        assertThat(caps.display!!.autoOffChoicesS).containsExactly(5, 10, 15, 30, 120, 300).inOrder()
        assertThat(runCatching { c.execute(DetectorCommand.SetDeviceLanguage("en")) }.exceptionOrNull())
            .isInstanceOf(app.fieldtick.detector.UnsupportedCapabilityException::class.java)
        assertThat(c.execute(DetectorCommand.ReadDeviceSettings).language).isNull()
        assertThat(d.writes()).isEmpty()
    }

    @Test
    fun displayCommandsUseCdumpEncodings() = runTest {
        val (d, c) = connect()
        c.execute(DetectorCommand.SetDisplay(brightness = 7, autoOffS = 30, orientation = DisplayOrientation.LEFT, on = false, backlightOn = false))
        assertThat(d.writes()).containsExactly(
            Vsfr.DISP_BRT to 7, Vsfr.DISP_OFF_TIME to 3, Vsfr.DISP_DIR to 2, Vsfr.DISP_ON to 0, Vsfr.DISP_BACKLT_ON to 0,
        ).inOrder()
        // WR_VIRT_SFR 0x0825: [len=12][25 08][00][seq][15 05 00 00][02 00 00 00]
        val wire = d.lastWireWrite(Vsfr.DISP_DIR)
        assertThat(wire.copyOfRange(0, 6).hex()).isEqualTo("0c0000002508")
        assertThat(wire.copyOfRange(8, 16).hex()).isEqualTo("1505000002000000")
        d.sim.writeLog.clear()
        c.execute(DetectorCommand.SetDisplay(autoOffS = 120, orientation = DisplayOrientation.RIGHT))
        c.execute(DetectorCommand.SetDisplay(autoOffS = 300))
        assertThat(d.writes()).containsExactly(Vsfr.DISP_OFF_TIME to 4, Vsfr.DISP_DIR to 1, Vsfr.DISP_OFF_TIME to 5).inOrder()
        val s = c.execute(DetectorCommand.ReadDeviceSettings)
        assertThat(s.displayBrightness).isEqualTo(7)
        assertThat(s.displayAutoOffS).isEqualTo(300)
        assertThat(s.displayOrientation).isEqualTo(DisplayOrientation.RIGHT)
        assertThat(s.displayOn).isFalse()
        assertThat(s.backlightOn).isFalse()
    }

    @Test
    fun unchangedValuesAreNotWrittenAgain() = runTest {
        val (d, c) = connect()
        c.execute(DetectorCommand.SetDisplay(brightness = 4))
        c.execute(DetectorCommand.SetDisplay(brightness = 4))
        c.execute(DetectorCommand.SetSoundEnabled(true)) // factory: on
        assertThat(d.writes()).containsExactly(Vsfr.DISP_BRT to 4)
    }

    @Test
    fun unitsLanguageAndAlertSources() = runTest {
        val (d, c) = connect()
        c.execute(DetectorCommand.SetDeviceUnits(dose = DoseUnit.ROENTGEN, countRate = CountRateUnit.CPM))
        c.execute(DetectorCommand.SetDeviceLanguage("ru"))
        c.execute(DetectorCommand.SetAlertSources(sound = setOf(AlertSource.BUTTONS, AlertSource.CLICKS), vibration = setOf(AlertSource.CLICKS, AlertSource.DOSE_RATE_ALARM_1)))
        c.execute(DetectorCommand.SetVibrationEnabled(false))
        assertThat(d.writes()).containsExactly(
            Vsfr.DS_UNITS to 0, Vsfr.CR_UNITS to 1, Vsfr.DEVICE_LANG to 0,
            Vsfr.SOUND_CTRL to 0b11, Vsfr.VIBRO_CTRL to 0b100, // clicks never vibrate
            Vsfr.VIBRO_ON to 0,
        ).inOrder()
        val s = c.execute(DetectorCommand.ReadDeviceSettings)
        assertThat(s.doseUnit).isEqualTo(DoseUnit.ROENTGEN)
        assertThat(s.countRateUnit).isEqualTo(CountRateUnit.CPM)
        assertThat(s.language).isEqualTo("ru")
        assertThat(s.soundSources).containsExactly(AlertSource.BUTTONS, AlertSource.CLICKS)
        assertThat(s.vibrationSources).containsExactly(AlertSource.DOSE_RATE_ALARM_1)
        assertThat(s.vibrationOn).isFalse()
        // levels are stored in fixed units: switching to R/cpm doesn't touch them
        assertThat(s.doseRateAlarmsMicroSvH).containsExactly(1.0, 10.0).inOrder()
    }

    @Test
    fun alarmLevelsUseFixedRegisterUnits() = runTest {
        val (d, c) = connect()
        val back = c.execute(DetectorCommand.WriteDeviceAlarms(DeviceAlarmSettings(
            doseRateLevelsMicroSvH = listOf(0.25, 2.0), doseLevelsMicroSv = listOf(1.5, 20.0), countRateLevelsCps = listOf(12.3, 50.0),
        )))
        assertThat(d.writes()).containsExactly(
            Vsfr.DR_LEV1_uR_h to 25, Vsfr.DR_LEV2_uR_h to 200, Vsfr.DS_LEV1_uR to 150, Vsfr.DS_LEV2_uR to 2000,
            Vsfr.CR_LEV1_cp10s to 123, Vsfr.CR_LEV2_cp10s to 500,
        ).inOrder()
        assertThat(back.doseRateLevelsMicroSvH).containsExactly(0.25, 2.0).inOrder()
        assertThat(back.doseLevelsMicroSv).containsExactly(1.5, 20.0).inOrder()
        assertThat(back.countRateLevelsCps).containsExactly(12.3, 50.0).inOrder()
    }

    @Test
    fun invalidValuesAreRefusedBeforeAnythingIsSent() = runTest {
        val (d, c) = connect()
        suspend fun refused(cmd: DetectorCommand<*>) =
            assertThat(runCatching { c.execute(cmd) }.exceptionOrNull()).isInstanceOf(IllegalArgumentException::class.java)
        refused(DetectorCommand.SetDisplay(brightness = 10))
        refused(DetectorCommand.SetDisplay(brightness = 3, autoOffS = 7)) // one bad field → nothing written
        refused(DetectorCommand.SetDeviceLanguage("cs"))
        refused(DetectorCommand.WriteDeviceAlarms(DeviceAlarmSettings(doseRateLevelsMicroSvH = listOf(1.0, 500.0)))) // > 400 µSv/h
        refused(DetectorCommand.WriteDeviceAlarms(DeviceAlarmSettings(doseRateLevelsMicroSvH = listOf(0.001)))) // < 1 µR/h
        refused(DetectorCommand.WriteDeviceAlarms(DeviceAlarmSettings(countRateLevelsCps = listOf(0.01))))
        refused(DetectorCommand.WriteDeviceAlarms(DeviceAlarmSettings(doseRateLevelsMicroSvH = listOf(20.0)))) // above level 2 (10)
        assertThat(d.writes()).isEmpty()
        assertThat(d.sim.writeLog).isEmpty()
    }

    @Test
    fun readBackMismatchAndRefusalAreTyped() = runTest {
        val (d, c) = connect()
        d.sim.ignoreWrites += Vsfr.DISP_BRT
        val e = runCatching { c.execute(DetectorCommand.SetDisplay(brightness = 2)) }.exceptionOrNull()
        assertThat(e).isInstanceOf(SettingVerifyException::class.java)
        assertThat((e as SettingVerifyException).expected).isEqualTo("2")
        assertThat(e.actual).isEqualTo("5")
        d.sim.rejectWrites += Vsfr.SOUND_ON
        assertThat(runCatching { c.execute(DetectorCommand.SetSoundEnabled(false)) }.exceptionOrNull())
            .isInstanceOf(DetectorRejectedException::class.java)
        // the connection stays usable
        c.execute(DetectorCommand.SetDisplay(orientation = DisplayOrientation.LEFT))
    }

    private fun TestScope.stream(c: RadiacodeConnection): Triple<MutableList<DetectorEvent>, Array<Throwable?>, Job> {
        val events = mutableListOf<DetectorEvent>()
        val failure = arrayOfNulls<Throwable>(1)
        val job = backgroundScope.launch { try { c.events().collect { events += it } } catch (e: Throwable) { failure[0] = e } }
        return Triple(events, failure, job)
    }

    @Test
    fun powerOffWithLinkDropEndsTheStreamNormally() = runTest {
        val (d, c) = connect()
        val (events, failure, job) = stream(c)
        advanceTimeBy(3_000); runCurrent()
        val r = c.execute(DetectorCommand.PowerOff(confirm = true))
        advanceTimeBy(2_000); runCurrent()
        assertThat(d.writes()).containsExactly(Vsfr.DEVICE_ON to 0)
        assertThat(d.sim.poweredOff).isTrue()
        assertThat(d.transport.disconnectedReason).isNotNull()
        assertThat(r.acknowledged).isFalse() // the loopback link drops while the write completes
        assertThat(failure[0]).isNull()
        assertThat(job.isCompleted).isTrue()
        assertThat(events.last()).isInstanceOf(DetectorEvent.PoweredOffByUser::class.java)
        assertThat(runCatching { c.execute(DetectorCommand.LocatorBeep) }.exceptionOrNull()).isInstanceOf(DetectorStateException::class.java)
    }

    @Test
    fun powerOffAcknowledgedWithoutLinkDrop() = runTest {
        val (d, c) = connect()
        d.sim.onPowerOff = null // the radio lingers for a moment
        val (events, failure, job) = stream(c)
        advanceTimeBy(2_000); runCurrent()
        assertThat(c.execute(DetectorCommand.PowerOff(confirm = true)).acknowledged).isTrue()
        advanceTimeBy(2_000); runCurrent()
        assertThat(failure[0]).isNull()
        assertThat(job.isCompleted).isTrue()
        assertThat((events.last() as DetectorEvent.PoweredOffByUser).acknowledged).isTrue()
    }

    @Test
    fun powerOffWithoutReplyTimesOutAsSuccess() = runTest {
        val (d, c) = connect()
        d.sim.onPowerOff = null
        d.sim.powerOffReplies = false
        val r = c.execute(DetectorCommand.PowerOff(confirm = true))
        assertThat(r.acknowledged).isFalse()
        assertThat(runCatching { c.execute(DetectorCommand.ReadDeviceSettings) }.exceptionOrNull()).isInstanceOf(DetectorStateException::class.java)
    }

    @Test
    fun refusedOrUnconfirmedPowerOffLeavesTheDetectorRunning() = runTest {
        val (d, c) = connect()
        val (events, failure, _) = stream(c)
        advanceTimeBy(2_000); runCurrent()
        assertThat(runCatching { c.execute(DetectorCommand.PowerOff()) }.exceptionOrNull()).isInstanceOf(ConfirmationRequiredException::class.java)
        assertThat(d.writes()).isEmpty()
        d.sim.rejectWrites += Vsfr.DEVICE_ON
        assertThat(runCatching { c.execute(DetectorCommand.PowerOff(confirm = true)) }.exceptionOrNull()).isInstanceOf(DetectorRejectedException::class.java)
        val before = events.size
        advanceTimeBy(3_000); runCurrent()
        assertThat(failure[0]).isNull()
        assertThat(events.size).isGreaterThan(before)
        assertThat(events.none { it is DetectorEvent.PoweredOffByUser }).isTrue()
    }

    @Test
    fun registerWriteIsAllowListedConfirmedAndVerified() = runTest {
        val (d, c) = connect()
        val r = c.execute(DetectorCommand.WriteRegister(Vsfr.SOUND_VOL.toLong(), 5, confirm = true))
        assertThat(r.name).isEqualTo("SOUND_VOL")
        assertThat(r.before).isEqualTo(3L)
        assertThat(r.readBack).isEqualTo(5L)
        assertThat(r.verified).isTrue()
        assertThat(d.sim.registers[Vsfr.SOUND_VOL]).isEqualTo(5)
        suspend fun refused(address: Long, value: Long = 1) = assertThat(runCatching {
            c.execute(DetectorCommand.WriteRegister(address, value, confirm = true))
        }.exceptionOrNull()).isInstanceOf(IllegalArgumentException::class.java)
        d.sim.writeLog.clear()
        refused(Vsfr.DEVICE_ON.toLong(), 0)
        refused(Vsfr.DOSE_RESET.toLong())
        refused(Vsfr.PLAY_SIGNAL.toLong())
        refused(Vsfr.DEVICE_TIME.toLong())
        refused(Vsfr.CHN_TO_keV_A0.toLong())
        refused(Vsfr.CPS.toLong())
        refused(Vsfr.BLE_TX_PWR.toLong())
        refused(Vsfr.VBIAS_mV.toLong())
        refused(0xFFFF000DL)
        refused(Vsfr.DEVICE_CTRL.toLong())
        refused(Vsfr.DISP_CTRL.toLong())
        refused(0x0601) // MS_MODE
        refused(0x05FF) // in range but not in the device's directory
        refused(Vsfr.SOUND_VOL.toLong(), 256) // 1-byte register
        assertThat(d.writes()).isEmpty()
        d.sim.ignoreWrites += Vsfr.LEDS_ON
        assertThat(c.execute(DetectorCommand.WriteRegister(Vsfr.LEDS_ON.toLong(), 0, confirm = true)).verified).isFalse()
        d.sim.serveSfrFile = false
        refused(Vsfr.SOUND_VOL.toLong(), 2)
        assertThat(RegisterWritePolicy.allowed(Vsfr.CPS_FILTER.toLong())).isTrue()
        assertThat(RegisterWritePolicy.allowed(Vsfr.DISP_CONTR.toLong())).isTrue()
    }

    @Test
    fun restoreWritesOnlyChangedFieldsAndReportsEach() = runTest {
        val (d, c) = connect()
        val snapshot = c.execute(DetectorCommand.ReadSettingsSnapshot)
        c.execute(DetectorCommand.SetDisplay(brightness = 2, autoOffS = 300, on = false))
        c.execute(DetectorCommand.SetDeviceUnits(dose = DoseUnit.ROENTGEN))
        c.execute(DetectorCommand.WriteDeviceAlarms(DeviceAlarmSettings(doseRateLevelsMicroSvH = listOf(3.0, 30.0))))
        c.execute(DetectorCommand.WriteRegister(Vsfr.SOUND_VOL.toLong(), 7, confirm = true))
        d.sim.writeLog.clear()

        val report = c.execute(DetectorCommand.RestoreSettings(DeviceSettingsSnapshot.fromJson(snapshot.toJson())))
        val by = report.results.associateBy { it.key }
        assertThat(report.ok).isTrue()
        assertThat(by.filterValues { it.status == RestoreStatus.WRITTEN }.keys).containsExactly(
            "alarm.dose_rate.1", "alarm.dose_rate.2", "display.brightness", "display.auto_off_s", "units.dose",
        )
        assertThat(by.getValue("sound.on").status).isEqualTo(RestoreStatus.UNCHANGED)
        // live state, vendor values and calibration are not restored
        assertThat(by.keys).containsNoneOf("display.on", "reg.SOUND_VOL", "calibration.a0")
        // level registers first, display after, units last; only the changed registers
        assertThat(d.writes()).containsExactly(
            Vsfr.DR_LEV1_uR_h to 100, Vsfr.DR_LEV2_uR_h to 1000, Vsfr.DISP_BRT to 5, Vsfr.DISP_OFF_TIME to 1, Vsfr.DS_UNITS to 1,
        ).inOrder()
        assertThat(d.sim.registers[Vsfr.SOUND_VOL]).isEqualTo(7)
        // a second restore is a no-op
        d.sim.writeLog.clear()
        assertThat(c.execute(DetectorCommand.RestoreSettings(snapshot)).written).isEqualTo(0)
        assertThat(d.writes()).isEmpty()
    }

    @Test
    fun aBackupWithALanguageRestoresTheRestOnEnglishOnlyFirmware() = runTest {
        // Backups from 0.1.0 carry device.language; on English-only firmware it is skipped, not an error.
        val (_, bilingual) = connect(bilingual = true)
        val withLanguage = bilingual.execute(DetectorCommand.ReadSettingsSnapshot)
        assertThat(withLanguage.values).containsKey(SettingKeys.LANGUAGE)
        val edited = DeviceSettingsSnapshot(withLanguage.identity, withLanguage.takenAtWallMs, LinkedHashMap(withLanguage.values).apply {
            put(SettingKeys.LANGUAGE, "ru")
            put("display.brightness", "2")
        })
        val (d, c) = connect(bilingual = false)
        val r = c.execute(DetectorCommand.RestoreSettings(edited)).results.associateBy { it.key }
        assertThat(r.getValue(SettingKeys.LANGUAGE).status).isEqualTo(RestoreStatus.SKIPPED)
        assertThat(r.getValue("display.brightness").status).isEqualTo(RestoreStatus.WRITTEN)
        assertThat(d.writes().map { it.first }).doesNotContain(Vsfr.DEVICE_LANG)
    }

    @Test
    fun restoreReportsSkippedFailedAndMismatchedFields() = runTest {
        val (d, c) = connect()
        val base = c.execute(DetectorCommand.ReadSettingsSnapshot)
        val edited = DeviceSettingsSnapshot(base.identity, base.takenAtWallMs, LinkedHashMap(base.values).apply {
            put("alarm.count_rate.1", "100000") // above CR_AlarmMax 50 000 cps
            put("display.brightness", "1")
            put("display.orientation", "LEFT")
            put("units.count_rate", "CPM")
        })
        d.sim.rejectWrites += Vsfr.DISP_DIR
        d.sim.ignoreWrites += Vsfr.CR_UNITS
        val r = c.execute(DetectorCommand.RestoreSettings(edited)).results.associateBy { it.key }
        assertThat(r.getValue("alarm.count_rate.1").status).isEqualTo(RestoreStatus.SKIPPED)
        assertThat(r.getValue("alarm.count_rate.1").message).contains("outside")
        assertThat(r.getValue("display.brightness").status).isEqualTo(RestoreStatus.WRITTEN)
        assertThat(r.getValue("display.orientation").status).isEqualTo(RestoreStatus.FAILED)
        assertThat(r.getValue("units.count_rate").status).isEqualTo(RestoreStatus.MISMATCH)
        assertThat(r.getValue("units.count_rate").after).isEqualTo("CPS")
    }

    @Test
    fun calibrationIsRestoredOnlyWhenConfirmedAndOnTheSameUnit() = runTest {
        val (d, c) = connect()
        val base = c.execute(DetectorCommand.ReadSettingsSnapshot)
        val values = LinkedHashMap(base.values).apply { put("calibration.a0", "1.5"); put("calibration.a1", "2.5") }
        val snap = DeviceSettingsSnapshot(base.identity, 0, values)

        // excluded by default
        c.execute(DetectorCommand.RestoreSettings(snap, include = SettingGroup.entries.toSet()))
        assertThat(d.sim.calibration[0]).isWithin(1e-6f).of(5.5787196f)
        // asked but unconfirmed
        assertThat(runCatching { c.execute(DetectorCommand.RestoreSettings(snap, includeCalibration = true)) }.exceptionOrNull())
            .isInstanceOf(ConfirmationRequiredException::class.java)
        // other unit's calibration
        val other = DeviceSettingsSnapshot(base.identity.copy(serial = "RC-110-999999"), 0, values)
        val skipped = c.execute(DetectorCommand.RestoreSettings(other, includeCalibration = true, confirmCalibration = true))
        assertThat(skipped.results.single { it.key == "calibration.a0" }.status).isEqualTo(RestoreStatus.SKIPPED)
        assertThat(d.sim.calibration[0]).isWithin(1e-6f).of(5.5787196f)
        // same unit, confirmed: WR_VIRT_STRING ENERGY_CALIB with three floats
        val done = c.execute(DetectorCommand.RestoreSettings(snap, includeCalibration = true, confirmCalibration = true)).results.associateBy { it.key }
        assertThat(done.getValue("calibration.a0").status).isEqualTo(RestoreStatus.WRITTEN)
        assertThat(done.getValue("calibration.a1").status).isEqualTo(RestoreStatus.WRITTEN)
        assertThat(done.getValue("calibration.a2").status).isEqualTo(RestoreStatus.UNCHANGED)
        assertThat(d.sim.calibration.toList()).containsExactly(1.5f, 2.5f, 3.706e-4f).inOrder()
        assertThat(c.execute(DetectorCommand.ReadSpectrum()).calibration[0]).isWithin(1e-6).of(1.5)
    }

    @Test
    fun snapshotCoversEverySettingAndVendorValues() = runTest {
        val (_, c) = connect()
        val s = c.execute(DetectorCommand.ReadSettingsSnapshot).settings
        assertThat(s.displayBrightness).isEqualTo(5)
        assertThat(s.displayAutoOffS).isEqualTo(10)
        assertThat(s.displayOrientation).isEqualTo(DisplayOrientation.AUTO)
        assertThat(s.doseRateAlarmsMicroSvH).containsExactly(1.0, 10.0).inOrder()
        assertThat(s.doseAlarmsMicroSv).containsExactly(9999999.99, 9999999.99).inOrder()
        assertThat(s.countRateAlarmsCps).containsExactly(20.0, 60.0).inOrder()
        assertThat(s.doseUnit).isEqualTo(DoseUnit.SIEVERT)
        assertThat(s.countRateUnit).isEqualTo(CountRateUnit.CPS)
        assertThat(s.language).isEqualTo("en")
        assertThat(s.energyCalibration!![1]).isWithin(1e-6).of(2.3396995)
        assertThat(s.vendorValues.keys).containsAtLeast("reg.SOUND_VOL", "reg.CPS_FILTER", "reg.LEDS_ON", "reg.ALARM_MODE", "reg.USE_nSv_h")
    }
}

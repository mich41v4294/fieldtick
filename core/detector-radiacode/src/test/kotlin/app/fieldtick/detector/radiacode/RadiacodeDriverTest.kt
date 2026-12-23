package app.fieldtick.detector.radiacode

import app.fieldtick.detector.AlertSource
import app.fieldtick.detector.DetectorClock
import app.fieldtick.detector.DetectorCommand
import app.fieldtick.detector.DetectorEvent
import app.fieldtick.detector.DeviceAlarmKind
import app.fieldtick.detector.DeviceAlarmSettings
import app.fieldtick.detector.DeviceSettingsSnapshot
import app.fieldtick.detector.RestoreStatus
import app.fieldtick.detector.SettingKeys
import app.fieldtick.detector.DiagnosticKeys
import app.fieldtick.detector.DiagnosticSectionId
import app.fieldtick.detector.DriverEnvironment
import app.fieldtick.detector.FirmwareTexts
import app.fieldtick.detector.FirmwareUpdatePath
import app.fieldtick.detector.diagnostics
import app.fieldtick.detector.evaluateFirmware
import app.fieldtick.protocol.Vsfr
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

class RadiacodeDriverTest {
    private fun TestScope.clock() = object : DetectorClock {
        override fun elapsedMs() = testScheduler.currentTime
        override fun wallMs() = 1_798_027_200_000L + testScheduler.currentTime
    }

    private suspend fun TestScope.connect(cps: Double = 60.0): Pair<RadiacodeSimulatedDetector, RadiacodeConnection> {
        val d = RadiacodeSimulatedDetector(clock(), cps)
        val c = RadiacodeDriver().create(d.transport, DriverEnvironment(clock())) as RadiacodeConnection
        c.handshake()
        return d to c
    }

    @Test
    fun identityProfileAndStorageKeyStayCompatible() = runTest {
        val (_, c) = connect()
        val id = c.identity!!
        assertThat(id.model).isEqualTo("RC-110")
        assertThat(id.storageKey).isEqualTo("RC-110-000001") // bare serial, as stored before the driver layer
        assertThat(id.applicationFirmware!!.version).isEqualTo("4.15")
        assertThat(id.applicationFirmware!!.build).isEqualTo("Oct 15 2026 10:18:57")
        assertThat(c.profile!!.cpsPerMicroSvH).isEqualTo(77.0)
        assertThat(c.profile!!.toModelProfile(id).cpsPerMicroSvH).isEqualTo(77.0)
        assertThat(RadiacodeModels.profileFor("RC-103G").sensor).isEqualTo("GAGG(Ce)")
        assertThat(RadiacodeModels.modelOf("rc-103g-000123")).isEqualTo("RC-103G")
    }

    @Test
    fun diagnosticsCoverEverySection() = runTest {
        val (_, c) = connect()
        val d = c.diagnostics(experimental = true)
        assertThat(d.errors).isEmpty()
        fun v(s: DiagnosticSectionId, k: String) = d.section(s)!!.entries.first { it.key == k }
        assertThat(v(DiagnosticSectionId.FIRMWARE, DiagnosticKeys.FW_APPLICATION).value).isEqualTo("4.15")
        assertThat(v(DiagnosticSectionId.FIRMWARE, DiagnosticKeys.FW_BOOTLOADER).value).isEqualTo("4.1")
        assertThat(v(DiagnosticSectionId.FIRMWARE, DiagnosticKeys.FW_OTA_POSSIBLE).value).isEqualTo("yes")
        assertThat(v(DiagnosticSectionId.FIRMWARE, DiagnosticKeys.FW_FILE).value).isEqualTo("rc-110.bin")
        assertThat(v(DiagnosticSectionId.FIRMWARE, DiagnosticKeys.FW_IMAGE_INFO).note).isEqualTo("meaning unverified")
        assertThat(v(DiagnosticSectionId.HARDWARE, DiagnosticKeys.HW_PRODUCT_NAME).value).contains("RC-110")
        assertThat(v(DiagnosticSectionId.HARDWARE, DiagnosticKeys.HW_FLASH_SERIAL).sensitive).isTrue()
        assertThat(v(DiagnosticSectionId.IDENTITY, DiagnosticKeys.SERIAL).sensitive).isTrue()
        assertThat(v(DiagnosticSectionId.LIVE, DiagnosticKeys.LIVE_SIPM_BIAS).value).isEqualTo("26963")
        assertThat(v(DiagnosticSectionId.LIVE, DiagnosticKeys.LIVE_MCU_TEMPERATURE).value).isEqualTo("29.7")
        assertThat(v(DiagnosticSectionId.LIVE, DiagnosticKeys.LIVE_RSSI).value).isEqualTo("-58")
        assertThat(d.section(DiagnosticSectionId.EXPERIMENTAL)).isNotNull()
        assertThat(d.registers!!.source).isEqualTo("device")
        assertThat(d.registers!!.rows.first { it.name == "VBIAS_mV" }.decoded).isEqualTo("26963 mV")
        assertThat(d.registers!!.rows.first { it.name == "PLAY_SIGNAL" }.rawHex).isNull()
        assertThat(d.configurationText).contains("[DeviceParams]")
        val fw = d.firmware!!
        assertThat(fw.status!!.newerMayBeAvailable).isFalse()
        val path = fw.updatePath as FirmwareUpdatePath.VendorApp
        assertThat(path.androidPackage).isEqualTo("com.almacode.radiacode")
        assertThat(path.precautions).doesNotContain(FirmwareTexts.PRECAUTION_USB_OTG)
        // no experimental section unless asked
        assertThat(c.diagnostics().section(DiagnosticSectionId.EXPERIMENTAL)).isNull()
    }

    @Test
    fun firmwareStatusIsInformational() {
        val old = evaluateFirmware("RC-110", "4.13", RadiacodeModels.latestKnown, RadiacodeModels.MIN_SUPPORTED,
            listOf(RadiacodeModels.DOSE_FIX to FirmwareTexts.ADVISORY_DOSE_FIX), RadiacodeModels.CHANGELOG_URL)
        assertThat(old.newerMayBeAvailable).isTrue()
        assertThat(old.latestKnown).isEqualTo("4.15")
        assertThat(old.advisories).containsExactly(FirmwareTexts.ADVISORY_DOSE_FIX)
        val ancient = evaluateFirmware("RC-103G", "4.7", RadiacodeModels.latestKnown, RadiacodeModels.MIN_SUPPORTED, emptyList(), null)
        assertThat(ancient.unsupported).isTrue()
        val unknown = evaluateFirmware("RC-999", "4.15", RadiacodeModels.latestKnown, null, emptyList(), null)
        assertThat(unknown.latestKnown).isNull()
        assertThat(unknown.newerMayBeAvailable).isFalse()
    }

    @Test
    fun alarmSettingsRoundTripAndSnapshotDiff() = runTest {
        val (d, c) = connect()
        val before = c.execute(DetectorCommand.ReadSettingsSnapshot)
        val written = c.execute(DetectorCommand.WriteDeviceAlarms(DeviceAlarmSettings(
            doseRateLevelsMicroSvH = listOf(0.5, 5.0), soundOn = true, vibrationOn = true,
            soundSources = setOf(AlertSource.DOSE_RATE_ALARM_1, AlertSource.DOSE_RATE_ALARM_2),
            vibrationSources = setOf(AlertSource.CLICKS, AlertSource.DOSE_RATE_ALARM_1),
        )))
        assertThat(d.sim.registers[Vsfr.DR_LEV1_uR_h]).isEqualTo(50)
        assertThat(written.doseRateLevelsMicroSvH).containsExactly(0.5, 5.0).inOrder()
        assertThat(written.vibrationSources).containsExactly(AlertSource.DOSE_RATE_ALARM_1) // clicks never vibrate
        val after = c.execute(DetectorCommand.ReadSettingsSnapshot)
        assertThat(before.diff(after).keys).containsAtLeast("alarm.dose_rate.1", "alarm.dose_rate.2", "sound.sources")
        assertThat(after.values["calibration.a1"]).startsWith("2.3396")
        assertThat(after.values["reg.SOUND_VOL"]).isEqualTo("3")
    }

    @Test
    fun streamMapsReadingsStatusAndDeviceAlarms() = runTest {
        val (_, c) = connect(cps = 300.0)
        val events = mutableListOf<DetectorEvent>()
        val job = backgroundScope.launch { c.events().collect { events += it } }
        advanceTimeBy(25_000); runCurrent()
        job.cancel()
        val readings = events.filterIsInstance<DetectorEvent.Reading>()
        assertThat(readings.size).isAtLeast(40)
        assertThat(readings.last().doseRateMicroSvH!!).isWithin(1.5).of(300.0 / 77)
        assertThat(events.filterIsInstance<DetectorEvent.Status>().mapNotNull { it.batteryPct }).isNotEmpty()
        val alarm = events.filterIsInstance<DetectorEvent.DeviceAlarm>().first()
        assertThat(alarm.kind).isEqualTo(DeviceAlarmKind.DOSE_RATE)
        assertThat(alarm.level).isEqualTo(1)
        assertThat(alarm.value!!).isGreaterThan(1.0)
    }

    @Test
    fun spectrumAndControls() = runTest {
        val (d, c) = connect(cps = 500.0)
        val job = backgroundScope.launch { c.events().collect {} }
        advanceTimeBy(20_000); runCurrent()
        val sp = c.execute(DetectorCommand.ReadSpectrum())
        assertThat(sp.channels).isEqualTo(1024)
        assertThat(sp.totalCounts).isGreaterThan(1000L)
        assertThat(sp.energyKeV(0.0)).isWithin(0.01).of(5.58)
        c.execute(DetectorCommand.ResetSpectrum)
        assertThat(c.execute(DetectorCommand.ReadSpectrum()).totalCounts).isEqualTo(0L)
        c.execute(DetectorCommand.LocatorBeep)
        assertThat(d.sim.locatorBeeps).isEqualTo(1)
        c.execute(DetectorCommand.SetDisplay(brightness = 3, autoOffS = 15))
        assertThat(d.sim.registers[Vsfr.DISP_OFF_TIME]).isEqualTo(2)
        assertThat(runCatching { c.execute(DetectorCommand.SetDisplay(autoOffS = 7)) }.exceptionOrNull()).isInstanceOf(IllegalArgumentException::class.java)
        job.cancel()
    }

    @Test
    fun settingsSnapshotRoundTripsAndRestoresAfterAReset() = runTest {
        val (d, c) = connect()
        d.sim.registers[Vsfr.DR_LEV1_uR_h] = 250
        d.sim.registers[Vsfr.SOUND_CTRL] = 0b1111_1100
        val before = c.execute(DetectorCommand.ReadSettingsSnapshot)
        assertThat(before.values[SettingKeys.doseRateAlarm(1)]).isEqualTo("2.5")
        assertThat(before.calibrationKeys).containsExactly(SettingKeys.calibration(0), SettingKeys.calibration(1), SettingKeys.calibration(2))
        assertThat(before.restorableKeys).doesNotContain(SettingKeys.DISPLAY_ON)
        // Persisted as JSON (files/device-snapshots) and read back after a process death.
        val parsed = DeviceSettingsSnapshot.fromJson(before.toJson(includeSerial = true))
        assertThat(parsed.values).isEqualTo(before.values)
        assertThat(parsed.identity.storageKey).isEqualTo("RC-110-000001")
        assertThat(parsed.identity.applicationFirmware!!.build).isEqualTo("Oct 15 2026 10:18:57")

        // A firmware update resets thresholds and calibration.
        d.sim.registers[Vsfr.DR_LEV1_uR_h] = 100
        d.sim.registers[Vsfr.SOUND_CTRL] = 0
        d.sim.registers[Vsfr.CHN_TO_keV_A1] = 3.0f.toRawBits()
        val after = c.execute(DetectorCommand.ReadSettingsSnapshot)
        val diff = before.diff(after)
        assertThat(diff.keys).containsAtLeast(SettingKeys.doseRateAlarm(1), SettingKeys.SOUND_SOURCES, SettingKeys.calibration(1))

        val r = c.execute(DetectorCommand.RestoreSettings(parsed))
        assertThat(r.results.filter { it.status == RestoreStatus.WRITTEN }.map { it.key })
            .containsExactly(SettingKeys.doseRateAlarm(1), SettingKeys.SOUND_SOURCES).inOrder()
        assertThat(r.ok).isTrue()
        assertThat(d.sim.registers[Vsfr.DR_LEV1_uR_h]).isEqualTo(250)
        assertThat(d.sim.registers[Vsfr.CHN_TO_keV_A1]).isEqualTo(3.0f.toRawBits()) // untouched without the extra confirm

        val cal = c.execute(DetectorCommand.RestoreSettings(parsed, includeCalibration = true, confirmCalibration = true))
        assertThat(cal.ok).isTrue()
        assertThat(cal.results.single { it.key == SettingKeys.calibration(1) }.status).isEqualTo(RestoreStatus.WRITTEN)
        assertThat(c.execute(DetectorCommand.ReadSettingsSnapshot).diff(before)).isEmpty()
        val again = c.execute(DetectorCommand.RestoreSettings(parsed, includeCalibration = true, confirmCalibration = true))
        assertThat(again.written).isEqualTo(0)
    }

    @Test
    fun negativeOrNonFiniteRatesAreUnknownNotZero() = runTest {
        val (d, c) = connect()
        d.sim.faultCountRate = -5.0
        d.sim.faultDoseRate = Double.NaN
        val readings = ArrayList<DetectorEvent.Reading>()
        val job = launch { c.events().collect { if (it is DetectorEvent.Reading) readings += it } }
        advanceTimeBy(3_000); runCurrent()
        job.cancel()
        assertThat(readings).isNotEmpty()
        assertThat(readings.all { it.cps == null && it.doseRateMicroSvH == null }).isTrue()
    }
}

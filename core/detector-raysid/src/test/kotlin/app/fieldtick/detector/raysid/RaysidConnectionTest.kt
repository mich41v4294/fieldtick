package app.fieldtick.detector.raysid

import app.fieldtick.detector.Capability
import app.fieldtick.detector.DetectorClock
import app.fieldtick.detector.DetectorCommand
import app.fieldtick.detector.DetectorEvent
import app.fieldtick.detector.DetectorRejectedException
import app.fieldtick.detector.DetectorTimeoutException
import app.fieldtick.detector.DeviceAlarmKind
import app.fieldtick.detector.DeviceAlarmSettings
import app.fieldtick.detector.DiagnosticSectionId
import app.fieldtick.detector.DriverEnvironment
import app.fieldtick.detector.FirmwareUpdatePath
import app.fieldtick.detector.LinkDiagnosticKind
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.LoopbackGattTransport
import app.fieldtick.detector.PeripheralLink
import app.fieldtick.detector.SimulatedPeripheral
import app.fieldtick.detector.UnsupportedCapabilityException
import app.fieldtick.detector.raysid.RaysidProtocol.toHex
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.util.UUID

class RaysidConnectionTest {
    private fun TestScope.clock() = object : DetectorClock {
        override fun elapsedMs() = testScheduler.currentTime
        override fun wallMs() = 1_798_027_200_000L + testScheduler.currentTime
    }

    @Test
    fun handshakePingsWithTheRealTimeAndRequestsSettings() = runTest {
        val d = RaysidSimulatedDetector(backgroundScope)
        val c = RaysidDriver().create(d.transport, DriverEnvironment(clock()))
        val h = c.handshake()
        assertThat(d.fake.invalidWrites).isEqualTo(0)
        // The manufacturer's minimal sequence: ping (main tab) + 1B 01; no fixed-time HELLO.
        assertThat(d.transport.writes.none { it.second.contentEquals(RaysidProtocol.HELLO) }).isTrue()
        assertThat(d.fake.received.map { it.toHex() }.take(2)).containsExactly("12 00 6B 2B B7 C0", "1B 01").inOrder()
        assertThat(d.fake.received.none { it[0].toInt() == RaysidProtocol.C_VERSION }).isTrue() // experimental only
        assertThat(h.identity.serial).isEqualTo("RS-000123")
        assertThat(h.identity.storageKey).isEqualTo("raysid:RS-000123")
        assertThat(h.identity.applicationFirmware!!.version).isEqualTo("2.1.0")
        assertThat(h.identity.vendor).isEqualTo("IN-NEW")
        assertThat(h.profile.cpsPerMicroSvH).isEqualTo(200.0)
        assertThat(h.capabilities.supported).containsAtLeast(Capability.SPECTRUM_RESET, Capability.CHARGING_STATE, Capability.DOSE_RESET,
            Capability.DEVICE_ALARM_LEVELS, Capability.DEVICE_ALARM_EVENTS, Capability.SOUND_CONTROL, Capability.VIBRATION_CONTROL)
        // without the opt-in nothing experimental is offered
        assertThat(h.capabilities.experimental).isEmpty()
        assertThat(Capability.ACCUMULATED_DOSE in h.capabilities).isFalse()
        assertThat(runCatching { c.execute(DetectorCommand.LocatorBeep) }.exceptionOrNull()).isInstanceOf(UnsupportedCapabilityException::class.java)

        val fw = c.execute(DetectorCommand.ReadFirmwareInfo)
        val path = fw.updatePath as FirmwareUpdatePath.VendorApp
        assertThat(path.androidPackage).isEqualTo("pl.in_new.raysid")
    }

    @Test
    fun experimentalOptInAddsTheVersionFrameAndAccumulatedDose() = runTest {
        val d = RaysidSimulatedDetector(backgroundScope)
        val c = RaysidDriver().create(d.transport, DriverEnvironment(clock(), experimentalFeatures = true))
        val h = c.handshake()
        assertThat(h.capabilities.experimental).containsExactly(Capability.ACCUMULATED_DOSE, Capability.EXPERIMENTAL_READS)
        assertThat(h.capabilities.isExperimental(DetectorCommand.ReadDiagnostics(experimental = true))).isTrue()
        assertThat(h.capabilities.isExperimental(DetectorCommand.ResetDose)).isFalse()
        // version frame → application firmware; DIS firmware kept as the module's; serial/storage key unchanged
        assertThat(h.identity.applicationFirmware!!.version).isEqualTo("1.4.9645")
        assertThat(h.identity.firmware.map { it.id to it.version }).contains(RaysidConnection.FW_BLE_MODULE to "2.1.0")
        assertThat(h.identity.extra["device_id"]).isEqualTo("29A90001")
        assertThat(h.identity.storageKey).isEqualTo("raysid:RS-000123")

        val ev = mutableListOf<DetectorEvent>()
        val job = backgroundScope.launch { c.events().collect { ev += it } }
        advanceTimeBy(6_000); runCurrent()
        val dose = ev.filterIsInstance<DetectorEvent.Status>().mapNotNull { it.accumulatedDoseMicroSv }
        assertThat(dose).isNotEmpty()
        assertThat(dose.first()).isWithin(0.01).of(1.0) // 360000 / 3600 µR = 1 µSv
        val diag = c.execute(DetectorCommand.ReadDiagnostics(experimental = true))
        job.cancel()
        val keys = diag.section(DiagnosticSectionId.EXPERIMENTAL)!!.entries.map { it.key }
        assertThat(keys).containsAtLeast("exp.settings_raw", "exp.version", "exp.dose")
    }

    @Test
    fun accumulatedDoseStaysHiddenWithoutTheOptIn() = runTest {
        val d = RaysidSimulatedDetector(backgroundScope)
        val c = RaysidDriver().create(d.transport, DriverEnvironment(clock()))
        c.handshake()
        val ev = mutableListOf<DetectorEvent>()
        val job = backgroundScope.launch { c.events().collect { ev += it } }
        advanceTimeBy(12_000); runCurrent()
        job.cancel()
        assertThat(ev.filterIsInstance<DetectorEvent.Status>().none { it.accumulatedDoseMicroSv != null }).isTrue()
        assertThat(ev.filterIsInstance<DetectorEvent.Status>().any { it.batteryPct != null }).isTrue()
    }

    @Test
    fun identityFallsBackToTheGapNameThenUnknown() = runTest {
        val byName = RaysidSimulatedDetector(backgroundScope, deviceInformation = emptyMap(), gapName = "Raysid 04711")
        val h1 = RaysidDriver().create(byName.transport, DriverEnvironment(clock())).handshake()
        assertThat(h1.identity.serial).isEqualTo("04711")
        assertThat(h1.identity.extra["serial_source"]).isEqualTo("gap_name")
        assertThat(h1.identity.applicationFirmware!!.version).isEqualTo(RaysidDriver.UNKNOWN)

        val none = RaysidSimulatedDetector(backgroundScope, deviceInformation = emptyMap(), gapName = "Raysid")
        val h2 = RaysidDriver().create(none.transport, DriverEnvironment(clock())).handshake()
        assertThat(h2.identity.serial).isEqualTo(RaysidDriver.UNKNOWN)
        assertThat(h2.identity.storageKey).isEqualTo("raysid:unknown")
        assertThat(RaysidConnection.serialFromName("Raysid-12 34")).isEqualTo("12 34")
    }

    @Test
    fun moduleDeviceInformationIsNotTheDetectorFirmware() = runTest {
        val dis = mapOf(
            RaysidConnection.DIS_MANUFACTURER to "Microchip",
            RaysidConnection.DIS_MODEL to "BM70",
            RaysidConnection.DIS_FIRMWARE to "1.0.6",
        )
        val d = RaysidSimulatedDetector(backgroundScope, deviceInformation = dis)
        val c = RaysidDriver().create(d.transport, DriverEnvironment(clock()))
        val h = c.handshake()
        assertThat(h.identity.applicationFirmware!!.version).isEqualTo(RaysidDriver.UNKNOWN)
        assertThat(h.identity.model).isEqualTo(RaysidDriver.MODEL)
        assertThat(h.identity.firmware.map { it.id to it.version }).contains(RaysidConnection.FW_BLE_MODULE to "1.0.6")
        val diag = c.execute(DetectorCommand.ReadDiagnostics())
        val fw = diag.section(DiagnosticSectionId.FIRMWARE)!!.entries
        assertThat(fw.first { it.key == app.fieldtick.detector.DiagnosticKeys.FW_BLUETOOTH }.value).isEqualTo("1.0.6")
        assertThat(fw.first { it.key == app.fieldtick.detector.DiagnosticKeys.FW_APPLICATION }.value).isEqualTo(RaysidDriver.UNKNOWN)
    }

    @Test
    fun silentDeviceTimesOut() = runTest {
        val silent = object : SimulatedPeripheral {
            override fun attach(link: PeripheralLink) {}
            override suspend fun onWrite(characteristic: UUID, chunk: ByteArray) {}
        }
        val t = LoopbackGattTransport((RaysidDriver().links.first() as LinkProfile.BleGatt).gatt, silent)
        val e = runCatching { RaysidDriver().create(t, DriverEnvironment(clock())).handshake() }.exceptionOrNull()
        assertThat(e).isInstanceOf(DetectorTimeoutException::class.java)
    }

    @Test
    fun streamsReadingsStatusAndKeepsPinging() = runTest {
        val d = RaysidSimulatedDetector(backgroundScope, cps = 200.0)
        val c = RaysidDriver().create(d.transport, DriverEnvironment(clock()))
        c.handshake()
        val ev = mutableListOf<DetectorEvent>()
        val job = backgroundScope.launch { c.events().collect { ev += it } }
        d.fake.overloadNext = true
        advanceTimeBy(35_000); runCurrent()
        job.cancel()
        val r = ev.filterIsInstance<DetectorEvent.Reading>()
        assertThat(r.size).isAtLeast(120) // 4 Hz
        assertThat(r.map { it.cps!! }.sorted()[r.size / 2]).isWithin(20.0).of(200.0)
        assertThat(r.map { it.doseRateMicroSvH!! }.sorted()[r.size / 2]).isWithin(0.1).of(1.0)
        val st = ev.filterIsInstance<DetectorEvent.Status>()
        assertThat(st).isNotEmpty()
        assertThat(st.first().batteryPct).isEqualTo(87)
        assertThat(st.first().temperatureC).isWithin(1e-9).of(23.5)
        assertThat(st.first().charging).isFalse()
        assertThat(ev.filterIsInstance<DetectorEvent.LinkDiagnostic>().any { it.kind == LinkDiagnosticKind.INFO && "overload" in it.message }).isTrue()
        // the handshake ping + one per 4 s (the device drops the link after ~10 s without one)
        val pings = d.fake.received.filter { it[0].toInt() == RaysidProtocol.C_PING }
        assertThat(pings.size).isAtLeast(9)
        assertThat(d.fake.lastTab).isEqualTo(RaysidProtocol.TAB_CPS)
        assertThat(d.fake.lastPingTime!!).isIn(com.google.common.collect.Range.closed(1_798_027_228L, 1_798_027_235L))
    }

    @Test
    fun readsTheFullResolutionSpectrum() = runTest {
        val d = RaysidSimulatedDetector(backgroundScope)
        val c = RaysidDriver().create(d.transport, DriverEnvironment(clock()))
        c.handshake()
        val job = backgroundScope.launch { c.events().collect { } }
        advanceTimeBy(1_500); runCurrent()
        val s = c.execute(DetectorCommand.ReadSpectrum())
        job.cancel()
        assertThat(d.fake.spectrumRequests).isEqualTo(1)
        assertThat(s.counts.toList()).isEqualTo(d.fake.spectrum.toList())
        assertThat(s.durationS).isEqualTo(600L)
        // the app's axis for the 1000 keV range (energy table), and the polynomial close to it
        assertThat(s.energyKeV(1500.0)).isWithin(1e-6).of(661.7)
        assertThat(s.calibration).hasSize(5)
        val poly = s.calibration.foldIndexed(0.0) { i, acc, k -> acc + k * Math.pow(1500.0, i.toDouble()) }
        assertThat(poly).isWithin(0.06 * 661.7).of(661.7)
        // tab 1 for the read, back to tab 0 afterwards
        val tabs = d.fake.received.filter { it[0].toInt() == RaysidProtocol.C_PING }.map { it[1].toInt() }
        assertThat(tabs.takeLast(2)).containsExactly(RaysidProtocol.TAB_SPECTRUM, RaysidProtocol.TAB_CPS).inOrder()
        assertThat(d.fake.lastTab).isEqualTo(RaysidProtocol.TAB_CPS)
    }

    @Test
    fun coarseSpectrumIsReturnedAfterTheTimeout() = runTest {
        val d = RaysidSimulatedDetector(backgroundScope, spectrumDivisor = 3)
        val c = RaysidDriver().create(d.transport, DriverEnvironment(clock()))
        c.handshake()
        val t0 = testScheduler.currentTime
        val s = c.execute(DetectorCommand.ReadSpectrum())
        // every channel is covered at ÷3: the read ends once fragments stop, not at the 15 s limit
        assertThat(testScheduler.currentTime - t0).isAtLeast(RaysidConnection.SPECTRUM_IDLE_MS)
        assertThat(testScheduler.currentTime - t0).isLessThan(RaysidConnection.SPECTRUM_TIMEOUT_MS)
        assertThat(s.channels).isEqualTo(1800)
        // ÷3 values are spread evenly: the total is kept to within rounding
        assertThat(s.totalCounts.toDouble()).isWithin(1800.0).of(d.fake.spectrum.sum().toDouble())
        assertThat(s.counts[0]).isEqualTo(s.counts[2])
    }

    @Test
    fun diagnosticsCarryRawStatusFieldsAndHideNothingSensitiveUnmarked() = runTest {
        val d = RaysidSimulatedDetector(backgroundScope)
        val c = RaysidDriver().create(d.transport, DriverEnvironment(clock()))
        c.handshake()
        val job = backgroundScope.launch { c.events().collect { } }
        advanceTimeBy(3_000); runCurrent()
        val diag = c.execute(DetectorCommand.ReadDiagnostics())
        job.cancel()
        val all = diag.sections.flatMap { it.entries }
        assertThat(all.filter { it.value.contains("RS-000123") || it.value.contains("01234") }.all { it.sensitive }).isTrue()
        assertThat(all.map { it.key }).containsAtLeast("live.charging", "live.ch239", "link.frames", "link.delimiters", "hw.input_range", "live.alarm2")
        assertThat(all.first { it.key == "link.delimiters" }.raw).isEqualTo("0x10")
        assertThat(all.first { it.key == "link.discarded" }.value).isEqualTo("0")
        assertThat(diag.section(DiagnosticSectionId.EXPERIMENTAL)).isNull()
        assertThat(diag.firmware!!.components).isNotEmpty()
    }

    @Test
    fun spectrumResetKeepsTheInputRange() = runTest {
        val d = RaysidSimulatedDetector(backgroundScope, range = RaysidProtocol.EnergyRange.MID)
        val c = RaysidDriver().create(d.transport, DriverEnvironment(clock()))
        c.handshake()
        c.execute(DetectorCommand.ResetSpectrum)
        assertThat(d.fake.spectrumRestarts).isEqualTo(1)
        // read the range, send it back unchanged, read again to check
        val sent = d.fake.received.map { it.toHex() }
        assertThat(sent).contains("10 04")
        assertThat(sent.indexOf("10 04")).isGreaterThan(sent.indexOf("1B 01"))
        assertThat(d.fake.currentSettings.energyRange).isEqualTo(RaysidProtocol.EnergyRange.MID)
        assertThat(d.fake.spectrum.sum()).isEqualTo(0L)
    }

    @Test
    fun spectrumResetRefusesWithoutAReadableRange() = runTest {
        val d = RaysidSimulatedDetector(backgroundScope)
        val c = RaysidDriver().create(d.transport, DriverEnvironment(clock()))
        c.handshake()
        d.fake.answerSettings = false
        val e = runCatching { c.execute(DetectorCommand.ResetSpectrum) }.exceptionOrNull()
        assertThat(e).isInstanceOf(DetectorTimeoutException::class.java)
        assertThat(d.fake.spectrumRestarts).isEqualTo(0)
        assertThat(d.fake.received.none { it[0].toInt() == RaysidProtocol.C_SPECTRUM_RESTART }).isTrue()
        // an unknown range code is refused too
        d.fake.answerSettings = true
        d.fake.settings[18] = 5
        assertThat(runCatching { c.execute(DetectorCommand.ResetSpectrum) }.exceptionOrNull()).isInstanceOf(DetectorRejectedException::class.java)
        assertThat(d.fake.spectrumRestarts).isEqualTo(0)
    }

    @Test
    fun doseResetSoundAndVibration() = runTest {
        val d = RaysidSimulatedDetector(backgroundScope)
        val c = RaysidDriver().create(d.transport, DriverEnvironment(clock()))
        c.handshake()
        c.execute(DetectorCommand.ResetDose)
        assertThat(d.fake.doseResets).isEqualTo(1)
        c.execute(DetectorCommand.SetSoundEnabled(false))
        c.execute(DetectorCommand.SetVibrationEnabled(false))
        val s = d.fake.currentSettings
        assertThat(s.tickBuzzer).isFalse()
        assertThat(s.alarm1Sound || s.alarm2Sound).isFalse()
        assertThat(s.alarm1Vibration || s.alarm2Vibration).isFalse()
        assertThat(s.tickVibration).isFalse()
        assertThat(d.fake.received.map { it.toHex() }.takeLast(5)).containsExactly("03 00", "06 00", "09 00", "07 00", "0A 00").inOrder()
    }

    @Test
    fun deviceAlarmsRoundTrip() = runTest {
        val d = RaysidSimulatedDetector(backgroundScope)
        val c = RaysidDriver().create(d.transport, DriverEnvironment(clock()))
        c.handshake()
        val before = c.execute(DetectorCommand.ReadDeviceAlarms)
        assertThat(before.countRateAlarmOn).isFalse()
        assertThat(before.countRateLevelsCps).containsExactly(DeviceAlarmSettings.DEVICE_CHOSEN_LEVEL) // Dynamic
        assertThat(before.doseRateAlarmOn).isTrue()
        assertThat(before.doseRateLevelsMicroSvH).containsExactly(0.5)
        val after = c.execute(DetectorCommand.WriteDeviceAlarms(DeviceAlarmSettings(
            countRateLevelsCps = listOf(200.0), countRateAlarmOn = true,
            doseRateLevelsMicroSvH = listOf(0.2), soundOn = false,
        )))
        assertThat(after.countRateLevelsCps).containsExactly(200.0)
        assertThat(after.countRateAlarmOn).isTrue()
        assertThat(after.doseRateLevelsMicroSvH).containsExactly(0.2)
        assertThat(after.soundOn).isFalse()
        assertThat(after.vibrationOn).isTrue()
        val sent = d.fake.received.map { it.toHex() }
        assertThat(sent).containsAtLeast("13 00 C8", "14 00 14", "17 01", "06 00", "09 00").inOrder()
        // unsupported parts are refused before anything is written
        val n = d.fake.received.size
        assertThat(runCatching { c.execute(DetectorCommand.WriteDeviceAlarms(DeviceAlarmSettings(doseLevelsMicroSv = listOf(10.0)))) }.exceptionOrNull())
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThat(runCatching { c.execute(DetectorCommand.WriteDeviceAlarms(DeviceAlarmSettings(countRateLevelsCps = listOf(-1.0)))) }.exceptionOrNull())
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThat(d.fake.received.size).isEqualTo(n)
    }

    @Test
    fun deviceAlarmEventBecomesADeviceAlarm() = runTest {
        val d = RaysidSimulatedDetector(backgroundScope, cps = 100.0)
        val c = RaysidDriver().create(d.transport, DriverEnvironment(clock()))
        c.handshake()
        val ev = mutableListOf<DetectorEvent>()
        val job = backgroundScope.launch { c.events().collect { ev += it } }
        advanceTimeBy(2_000); runCurrent()
        d.fake.raiseAlarmEvent()
        advanceTimeBy(500); runCurrent()
        job.cancel()
        val a = ev.filterIsInstance<DetectorEvent.DeviceAlarm>().single()
        // only the dose-rate alarm is on in the fake's settings, so that is the one that fired
        assertThat(a.kind).isEqualTo(DeviceAlarmKind.DOSE_RATE)
        assertThat(a.level).isEqualTo(1)
        assertThat(a.vendorCode).isEqualTo(RaysidProtocol.EVENT_START)
    }

    @Test
    fun pingsKeepALinkThatDropsAfterTenSilentSeconds() = runTest {
        val d = RaysidSimulatedDetector(backgroundScope, linkTimeoutMs = RaysidProtocol.LINK_TIMEOUT_MS)
        val c = RaysidDriver().create(d.transport, DriverEnvironment(clock()))
        c.handshake()
        val ev = mutableListOf<DetectorEvent>()
        var failure: Throwable? = null
        val job = backgroundScope.launch { try { c.events().collect { ev += it } } catch (e: Throwable) { failure = e } }
        advanceTimeBy(60_000); runCurrent()
        assertThat(d.fake.linkDropped).isFalse()
        assertThat(failure).isNull()
        // stop collecting (no pings): the device hangs up
        job.cancel()
        advanceTimeBy(15_000); runCurrent()
        assertThat(d.fake.linkDropped).isTrue()
    }

    @Test
    fun aLongSpectrumReadKeepsTheLinkAliveWithoutACollector() = runTest {
        // No fragments come, so the read waits the full 15 s; no events() collector pings meanwhile.
        val d = RaysidSimulatedDetector(backgroundScope, linkTimeoutMs = RaysidProtocol.LINK_TIMEOUT_MS)
        d.fake.answerSpectrum = false
        val c = RaysidDriver().create(d.transport, DriverEnvironment(clock()))
        c.handshake()
        val e = runCatching { c.execute(DetectorCommand.ReadSpectrum()) }.exceptionOrNull()
        assertThat(e).isInstanceOf(DetectorTimeoutException::class.java) // not a lost link
        assertThat(d.fake.linkDropped).isFalse()
    }
}

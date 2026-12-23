package app.fieldtick.detector.raysid

import app.fieldtick.detector.Capability
import app.fieldtick.detector.DetectorClock
import app.fieldtick.detector.DetectorCommand
import app.fieldtick.detector.DetectorEvent
import app.fieldtick.detector.DetectorTimeoutException
import app.fieldtick.detector.DriverEnvironment
import app.fieldtick.detector.FirmwareUpdatePath
import app.fieldtick.detector.LinkDiagnosticKind
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.LoopbackGattTransport
import app.fieldtick.detector.PeripheralLink
import app.fieldtick.detector.SimulatedPeripheral
import app.fieldtick.detector.UnsupportedCapabilityException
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
    fun handshakeSendsHelloTwiceAndReadsDeviceInformation() = runTest {
        val d = RaysidSimulatedDetector(backgroundScope)
        val c = RaysidDriver().create(d.transport, DriverEnvironment(clock()))
        val h = c.handshake()
        assertThat(d.fake.helloCount).isEqualTo(2)
        assertThat(d.fake.invalidWrites).isEqualTo(0)
        val writes = d.transport.writes.filter { it.second.contentEquals(RaysidProtocol.HELLO) }
        assertThat(writes).hasSize(2)
        assertThat(h.identity.serial).isEqualTo("RS-000123")
        assertThat(h.identity.storageKey).isEqualTo("raysid:RS-000123")
        assertThat(h.identity.applicationFirmware!!.version).isEqualTo("2.1.0")
        assertThat(h.identity.vendor).isEqualTo("IN-NEW")
        assertThat(h.profile.cpsPerMicroSvH).isEqualTo(200.0)
        assertThat(Capability.SPECTRUM_RESET in h.capabilities).isFalse()
        assertThat(Capability.CHARGING_STATE in h.capabilities).isFalse()
        assertThat(runCatching { c.execute(DetectorCommand.ResetSpectrum) }.exceptionOrNull()).isInstanceOf(UnsupportedCapabilityException::class.java)

        val fw = c.execute(DetectorCommand.ReadFirmwareInfo)
        val path = fw.updatePath as FirmwareUpdatePath.VendorApp
        assertThat(path.androidPackage).isEqualTo("pl.in_new.raysid")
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
        val fw = diag.section(app.fieldtick.detector.DiagnosticSectionId.FIRMWARE)!!.entries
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
        assertThat(r.size).isAtLeast(30)
        assertThat(r.map { it.cps!! }.sorted()[r.size / 2]).isWithin(20.0).of(200.0)
        assertThat(r.map { it.doseRateMicroSvH!! }.sorted()[r.size / 2]).isWithin(0.1).of(1.0)
        val st = ev.filterIsInstance<DetectorEvent.Status>()
        assertThat(st).isNotEmpty()
        assertThat(st.first().batteryPct).isEqualTo(87)
        assertThat(st.first().temperatureC).isWithin(1e-9).of(23.5)
        assertThat(st.first().charging).isNull()
        assertThat(ev.filterIsInstance<DetectorEvent.LinkDiagnostic>().any { it.kind == LinkDiagnosticKind.INFO && "overload" in it.message }).isTrue()
        // 2 HELLOs + one ping per 10 s
        val pings = d.fake.received.filter { it[0].toInt() == RaysidProtocol.C_PING }
        assertThat(pings.size).isAtLeast(5)
        assertThat(d.fake.lastTab).isEqualTo(RaysidProtocol.TAB_CPS)
        assertThat(d.fake.lastPingTime!!).isIn(com.google.common.collect.Range.closed(1_798_027_220L, 1_798_027_235L))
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
        assertThat(s.energyKeV(1485.0)).isWithin(1.0).of(662.0)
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
        assertThat(all.map { it.key }).containsAtLeast("live.charging_candidates", "live.ch239", "link.frames")
        assertThat(diag.firmware!!.components).isNotEmpty()
    }
}

package app.fieldtick.detector

import app.fieldtick.codec.Checksums
import app.fieldtick.detector.framing.DelimiterFramer
import app.fieldtick.detector.framing.FramerOutput
import app.fieldtick.detector.framing.LengthFieldFramer
import com.google.common.truth.Truth.assertThat
import java.util.UUID
import kotlin.random.Random
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.junit.Test

class DetectorApiTest {
    private lateinit var peripheralLink: PeripheralLink

    // ---- framing ---------------------------------------------------------------------------

    private fun frame(payload: ByteArray): ByteArray {
        val head = byteArrayOf(0xA5.toByte(), 0x5A, 0x01, payload.size.toByte(), 0)
        val body = head + payload
        return body + Checksums.crc8(body).toByte()
    }

    private val framer get() = LengthFieldFramer(
        sync = byteArrayOf(0xA5.toByte(), 0x5A), lengthOffset = 3, lengthSize = 2, lengthAdjust = 1,
        validate = { f -> Checksums.crc8(f, 0, f.size - 1) == (f.last().toInt() and 0xFF) },
    )

    @Test
    fun lengthFramerHandlesSpanningAndSharedNotifications() {
        val f = framer
        val a = frame(byteArrayOf(1, 2, 3))
        val b = frame(ByteArray(40) { it.toByte() })
        val stream = a + b + a
        // split into odd-sized notifications: frames span and share them
        val outs = stream.toList().chunked(7).flatMap { f.feed(it.toByteArray()) }
        val frames = outs.filterIsInstance<FramerOutput.Frame>()
        assertThat(frames.map { it.bytes.size }).containsExactly(a.size, b.size, a.size).inOrder()
        assertThat(outs.filterIsInstance<FramerOutput.Discarded>()).isEmpty()
    }

    @Test
    fun lengthFramerResyncsAfterGarbageAndBadChecksum() {
        val f = framer
        val good = frame(byteArrayOf(9, 9))
        val corrupt = frame(byteArrayOf(7, 7)).also { it[5] = 0 }
        val outs = f.feed(byteArrayOf(0x11, 0xA5.toByte(), 0x22) + corrupt + good)
        assertThat(outs.filterIsInstance<FramerOutput.Frame>().single().bytes).isEqualTo(good)
        assertThat(outs.filterIsInstance<FramerOutput.Discarded>()).isNotEmpty()
        // random noise never throws and never yields frames failing validation
        val rnd = Random(3)
        repeat(200) { f.feed(rnd.nextBytes(rnd.nextInt(0, 64))) }
    }

    @Test
    fun delimiterFramerSplitsLines() {
        val f = DelimiterFramer(maxLength = 8)
        val outs = f.feed("CPS:1\r\nCPS".toByteArray()) + f.feed(":2\nTOOLONGLINE!!\nX\n".toByteArray())
        assertThat(outs.filterIsInstance<FramerOutput.Frame>().map { String(it.bytes) }).containsExactly("CPS:1", "CPS:2", "X").inOrder()
        assertThat(outs.filterIsInstance<FramerOutput.Discarded>()).hasSize(1)
    }

    @Test
    fun checksumsMatchKnownVectors() {
        val v = "123456789".toByteArray()
        assertThat(Checksums.crc8(v)).isEqualTo(0xF4)
        assertThat(Checksums.crc16Ccitt(v)).isEqualTo(0x29B1)
        assertThat(Checksums.crc16Modbus(v)).isEqualTo(0x4B37)
        assertThat(Checksums.sum8(byteArrayOf(0xFF.toByte(), 2))).isEqualTo(1)
        assertThat(Checksums.xor8(byteArrayOf(0x0F, 0xF0.toByte()))).isEqualTo(0xFF)
    }

    // ---- GATT profiles & matching -----------------------------------------------------------

    @Test
    fun nordicUartProfileIsValidAndChunksAtMtu() {
        val p = NordicUart.profile("nus", preferredMtu = 247, withDeviceInformation = true)
        assertThat(p.validate()).isEmpty()
        assertThat(p.writeCharacteristic.uuid).isEqualTo(NordicUart.RX)
        assertThat(p.inboundCharacteristics.single().uuid).isEqualTo(NordicUart.TX)
        assertThat(splitForWrite(ByteArray(500), p.chunking, 247).map { it.size }).containsExactly(244, 244, 12).inOrder()
        assertThat(splitForWrite(ByteArray(40), Chunking.Fixed(18), 247).map { it.size }).containsExactly(18, 18, 4).inOrder()
        assertThat(p.spec(GattProfile.uuid16(0x2A26))?.label).isEqualTo("Firmware Revision")
        val bad = p.copy(characteristics = p.characteristics.map { it.copy(subscribe = null, writeType = null) }, preferredMtu = 1000)
        assertThat(bad.validate()).hasSize(3)
    }

    @Test
    fun nordicUartProfileTakesAVendorServiceAndAnMtuFloor() {
        val svc = UUID.fromString("59462f12-9543-9999-12c8-58b459a2712d")
        val p = NordicUart.profile("kc", preferredMtu = 517, serviceUuid = svc, minimumMtu = 185)
        assertThat(p.validate()).isEmpty()
        assertThat(p.serviceUuid).isEqualTo(svc)
        assertThat(p.writeCharacteristic.uuid).isEqualTo(NordicUart.RX)
        assertThat(p.mtuSufficient(185)).isTrue()
        assertThat(p.mtuSufficient(184)).isFalse()
        val e = runCatching { p.requireMinimumMtu(23) }.exceptionOrNull()
        assertThat(e).isInstanceOf(MtuTooSmallException::class.java)
        assertThat(e).isInstanceOf(DetectorRejectedException::class.java)
        assertThat((e as MtuTooSmallException).required).isEqualTo(185)
        assertThat(e.actual).isEqualTo(23)
        assertThat(e.message).contains("185")
        // defaults are unchanged for existing drivers
        val legacy = NordicUart.profile("nus")
        assertThat(legacy.serviceUuid).isEqualTo(NordicUart.SERVICE)
        assertThat(legacy.minimumMtu).isEqualTo(23)
        legacy.requireMinimumMtu(23)
        assertThat(p.copy(minimumMtu = 600).validate()).isNotEmpty()
        assertThat(p.copy(preferredMtu = 100).validate()).contains("minimumMtu 185 above preferredMtu 100")
    }

    @Test
    fun nameRequiresServiceRejectsNameOnlyMatches() {
        val hr = GattProfile.uuid16(0x180D)
        val m = AdvertisementMatcher(genericServiceUuids = setOf(hr), namePattern = Regex("^ESP32-\\d{7,8}$"), nameRequiresService = true)
        assertThat(m.match(Advertisement("x", "ESP32-1234567"))).isEqualTo(MatchConfidence.NONE)
        assertThat(m.match(Advertisement("x", "ESP32-1234567", listOf(hr)))).isEqualTo(MatchConfidence.NAME_AND_SERVICE)
        assertThat(m.match(Advertisement("x", "Polar H10", listOf(hr)))).isEqualTo(MatchConfidence.NONE)
    }

    @Test
    fun deviceInformationIsReadBestEffort() = runTest {
        val profile = NordicUart.profile("nus", withDeviceInformation = true)
        val peripheral = object : SimulatedPeripheral {
            override fun attach(link: PeripheralLink) {}
            override suspend fun onWrite(characteristic: UUID, chunk: ByteArray) {}
            override fun onRead(characteristic: UUID): ByteArray? = when (characteristic) {
                DeviceInformation.FIRMWARE_REVISION -> "  2.1.7\u0000".toByteArray()
                DeviceInformation.SERIAL_NUMBER -> "   ".toByteArray()
                else -> null
            }
        }
        val t = LoopbackGattTransport(profile, peripheral, peerAddress = "AA:BB", peerName = "Dev")
        val dis = t.readDeviceInformation()
        assertThat(dis.firmwareRevision).isEqualTo("2.1.7")
        assertThat(dis.serialNumber).isNull()
        assertThat(dis.modelNumber).isNull()
        assertThat(t.peerAddress).isEqualTo("AA:BB")
        // A profile without DIS reads nothing.
        assertThat(LoopbackGattTransport(NordicUart.profile("x"), peripheral).readDeviceInformation().isEmpty).isTrue()
    }

    @Test
    fun devicePositionRejectsImpossibleCoordinates() {
        DevicePosition(50.08, 14.42)
        assertThat(runCatching { DevicePosition(91.0, 0.0) }.isFailure).isTrue()
        assertThat(runCatching { DevicePosition(0.0, Double.NaN) }.isFailure).isTrue()
        val r = DetectorEvent.Reading(1, 1, cps = 1.0)
        assertThat(r.position).isNull()
    }

    @Test
    fun matcherAndRegistryPreferStrongestEvidence() {
        val svcA = UUID.randomUUID()
        val a = FakeDriver("a", AdvertisementMatcher(serviceUuids = setOf(svcA), namePrefixes = listOf("Dev")))
        val b = FakeDriver("b", AdvertisementMatcher(namePrefixes = listOf("Dev"), manufacturerData = mapOf(0x1234 to { d: ByteArray -> d.firstOrNull() == 7.toByte() })))
        val sim = FakeDriver("sim", AdvertisementMatcher.NONE, simulator = true)
        val reg = DriverRegistry(listOf(a, b, sim))
        assertThat(reg.match(Advertisement("x", "Dev-1"))?.driver?.id).isEqualTo("a") // tie on NAME → first
        assertThat(reg.match(Advertisement("x", "Dev-1", manufacturerData = mapOf(0x1234 to byteArrayOf(7))))?.confidence)
            .isEqualTo(MatchConfidence.MANUFACTURER_DATA)
        assertThat(reg.match(Advertisement("x", null, serviceUuids = listOf(svcA)))?.driver?.id).isEqualTo("a")
        assertThat(reg.match(Advertisement("x", "Other"))).isNull()
        assertThat(reg.scannable.map { it.id }).containsExactly("a", "b")
        assertThat(reg.scanServiceUuids).containsExactly(svcA)
    }

    @Test
    fun twoNordicUartDriversAreToldApartByName() {
        val nus = listOf(NordicUart.SERVICE)
        val raysid = FakeDriver("raysid", AdvertisementMatcher(genericServiceUuids = setOf(NordicUart.SERVICE), namePrefixes = listOf("Raysid")))
        val sc = FakeDriver("scinticore", AdvertisementMatcher(genericServiceUuids = setOf(NordicUart.SERVICE), namePrefixes = listOf("ScintiCore")))
        val reg = DriverRegistry(listOf(raysid, sc))
        assertThat(reg.match(Advertisement("x", "ScintiCore-1", nus))?.driver?.id).isEqualTo("scinticore")
        assertThat(reg.match(Advertisement("x", "Raysid 1234", nus))?.let { it.driver.id to it.confidence })
            .isEqualTo("raysid" to MatchConfidence.NAME_AND_SERVICE)
        assertThat(reg.match(Advertisement("x", "ESP32", nus))).isNull()
        assertThat(reg.scanServiceUuids).isEmpty() // generic services are no scan filter
    }

    // ---- connection base ------------------------------------------------------------------

    @Test
    fun baseConnectionGuardsCapabilitiesAndState() = runTest {
        val c = FakeConnection()
        assertThat(runCatching { c.execute(DetectorCommand.LocatorBeep) }.exceptionOrNull()).isInstanceOf(DetectorStateException::class.java)
        c.handshake()
        c.execute(DetectorCommand.LocatorBeep)
        val e = runCatching { c.execute(DetectorCommand.ResetDose) }.exceptionOrNull()
        assertThat(e).isInstanceOf(UnsupportedCapabilityException::class.java)
        assertThat((e as UnsupportedCapabilityException).missing).containsExactly(Capability.DOSE_RESET)
        assertThat(c.performed).containsExactly("LocatorBeep")
        // driver errors are translated
        c.failNext = IllegalStateException("boom")
        assertThat(runCatching { c.execute(DetectorCommand.LocatorBeep) }.exceptionOrNull()).isInstanceOf(DetectorProtocolException::class.java)
        c.abort("gone")
        assertThat(runCatching { c.execute(DetectorCommand.LocatorBeep) }.exceptionOrNull()).isInstanceOf(DetectorLinkLostException::class.java)
        c.close(); c.close()
        assertThat(runCatching { c.execute(DetectorCommand.LocatorBeep) }.exceptionOrNull()).isInstanceOf(DetectorStateException::class.java)
    }

    @Test
    fun capabilitiesRequireSpectrumInfoConsistency() {
        assertThat(runCatching { Capabilities(setOf(Capability.SPECTRUM), 500) }.isFailure).isTrue()
        assertThat(Capabilities(setOf(Capability.SPECTRUM), 500, spectrum = SpectrumInfo(1024)).supports(DetectorCommand.ReadSpectrum())).isTrue()
        assertThat(Capabilities(setOf(Capability.SPECTRUM), 500, spectrum = SpectrumInfo(1024)).supports(DetectorCommand.ReadSpectrum(true))).isFalse()
    }

    @Test
    fun stamperSpreadsBatchesStrictlyIncreasing() {
        val s = ReadingStamper(500)
        val first = s.stamp(3, 10_000, 1_000_000)
        assertThat(first.map { it.elapsedMs }).containsExactly(9_000L, 9_500L, 10_000L).inOrder()
        val second = s.stamp(4, 10_200, 1_000_200)
        assertThat(second.first().elapsedMs).isGreaterThan(10_000L)
        assertThat(second.zipWithNext().all { (x, y) -> y.elapsedMs > x.elapsedMs }).isTrue()
        assertThat(second.last().elapsedMs).isEqualTo(10_200L)
        assertThat(second.last().wallMs).isEqualTo(1_000_200L)
    }

    @Test
    fun loopbackTransportEnforcesLinkRules() = runTest {
        val written = ArrayList<ByteArray>()
        val p = object : SimulatedPeripheral {
            override fun attach(link: PeripheralLink) { this@DetectorApiTest.peripheralLink = link }
            override suspend fun onWrite(characteristic: UUID, chunk: ByteArray) { written += chunk; peripheralLink.notify(NordicUart.TX, chunk) }
        }
        val t = LoopbackGattTransport(NordicUart.profile("nus", preferredMtu = 23), p)
        val got = ArrayList<InboundPacket>()
        var lost: TransportEvent? = null
        t.setInboundHandler { got += it }
        t.setLinkListener { lost = it }
        t.write(ByteArray(45))
        assertThat(written.map { it.size }).containsExactly(20, 20, 5).inOrder()
        assertThat(got).hasSize(3)
        assertThat(runCatching { peripheralLink.notify(NordicUart.TX, ByteArray(21)) }.isFailure).isTrue()
        assertThat(runCatching { t.write(ByteArray(1), NordicUart.TX) }.isFailure).isTrue()
        t.drop("bye")
        assertThat(lost).isEqualTo(TransportEvent.Disconnected("bye"))
        assertThat(runCatching { t.write(ByteArray(1)) }.exceptionOrNull()).isInstanceOf(DetectorLinkLostException::class.java)
    }

    // ---- firmware helpers -------------------------------------------------------------------

    @Test
    fun versionComparison() {
        assertThat(compareVersions("4.15", "4.9")).isGreaterThan(0)
        assertThat(compareVersions("4.14", "4.14.0")).isEqualTo(0)
        assertThat(compareVersions("4.8", "4.14")).isLessThan(0)
    }

    @Test
    fun firmwareUpdateGuardListsEveryFailedCheck() {
        val id = DetectorIdentity("x", "V", "M1", "S", listOf(FirmwareComponent("application", "1.0")), hardwareRevision = "hw1", storageKey = "x:S")
        val img = FirmwareImage("V", "M1", setOf("hw1"), "1.1", null, 1000, "ab", SignatureStatus.VERIFIED, FirmwareImageSource.USER_FILE) { ByteArray(0) }
        val ok = FirmwareUpdateGuard.Inputs(
            img, id, CompatibilityReport(true, false, emptyList()), expectedSha256 = "AB", maxImageBytes = 4096,
            versionVerdict = FirmwareUpdateGuard.VersionVerdict.TESTED, untestedConfirmed = false, downgradeConfirmed = false,
            deviceBatteryPct = 80, phoneBatteryPct = 50, phoneCharging = false, otherClientConnected = false,
            inForegroundServiceWithWakeLock = true, pointOfNoReturnConfirmed = true,
        )
        assertThat(FirmwareUpdateGuard.failures(ok)).isEmpty()
        val bad = ok.copy(
            image = FirmwareImage("V", "M2", setOf("hw2"), "0.9", null, 10_000, "cd", SignatureStatus.UNKNOWN, FirmwareImageSource.USER_FILE) { ByteArray(0) },
            compatibility = CompatibilityReport(false, true, listOf("x")), versionVerdict = FirmwareUpdateGuard.VersionVerdict.KNOWN_BAD,
            deviceBatteryPct = null, phoneBatteryPct = 10, otherClientConnected = null, inForegroundServiceWithWakeLock = false,
            pointOfNoReturnConfirmed = false,
        )
        assertThat(FirmwareUpdateGuard.failures(bad)).containsExactly(
            FirmwareUpdateGuard.Check.MODEL_MATCHES, FirmwareUpdateGuard.Check.HARDWARE_REVISION_MATCHES,
            FirmwareUpdateGuard.Check.SIZE_PLAUSIBLE, FirmwareUpdateGuard.Check.CHECKSUM_OK, FirmwareUpdateGuard.Check.SIGNATURE_OK,
            FirmwareUpdateGuard.Check.DRIVER_COMPATIBILITY_OK, FirmwareUpdateGuard.Check.NOT_KNOWN_BAD,
            FirmwareUpdateGuard.Check.DOWNGRADE_CONFIRMED, FirmwareUpdateGuard.Check.DEVICE_BATTERY_OK,
            FirmwareUpdateGuard.Check.PHONE_BATTERY_OK, FirmwareUpdateGuard.Check.NO_OTHER_CLIENT,
            FirmwareUpdateGuard.Check.FOREGROUND_SERVICE_AND_WAKELOCK, FirmwareUpdateGuard.Check.POINT_OF_NO_RETURN_CONFIRMED,
        )
        assertThat(FirmwareUpdateGuard.failures(ok.copy(versionVerdict = FirmwareUpdateGuard.VersionVerdict.UNTESTED)))
            .containsExactly(FirmwareUpdateGuard.Check.TESTED_VERSION)
        assertThat(FirmwareUpdateGuard.failures(ok.copy(versionVerdict = FirmwareUpdateGuard.VersionVerdict.UNTESTED, untestedConfirmed = true))).isEmpty()
        assertThat(FirmwareUpdateGuard.failures(ok.copy(deviceBatteryPct = 20, phoneBatteryPct = 5, phoneCharging = true)))
            .containsExactly(FirmwareUpdateGuard.Check.DEVICE_BATTERY_OK)
    }

    @Test
    fun settingsSnapshotDiffs() {
        val id = DetectorIdentity("x", "V", "M", "S1", emptyList(), storageKey = "x:S1")
        val a = DeviceSettingsSnapshot(id, 0, linkedMapOf("cal.a0" to "1.0", "alarm.dr1" to "100"))
        val b = DeviceSettingsSnapshot(id, 1, linkedMapOf("cal.a0" to "0.0", "alarm.dr1" to "100", "new" to "x"))
        assertThat(a.diff(b)).containsExactly("cal.a0", "1.0" to "0.0", "new", null to "x")
        assertThat(a.toJson(includeSerial = false)).doesNotContain("S1")
        assertThat(a.toJson()).contains("\"serial\": \"S1\"")
        // Numbers compare numerically: "100" and "100.0" are the same setting.
        assertThat(a.diff(a.copy(values = linkedMapOf("cal.a0" to "1", "alarm.dr1" to "100.0")))).isEmpty()
    }

    @Test
    fun snapshotJsonKeepsTheStorageKey() {
        // The hand-off matches the reconnected detector by storage key; drivers other than RadiaCode prefix the serial.
        val id = DetectorIdentity("kc761", "KC", "KC761B", "ABC", emptyList(), storageKey = "kc761:ABC")
        val back = DeviceSettingsSnapshot.fromJson(DeviceSettingsSnapshot(id, 5, mapOf(SettingKeys.SOUND_ON to "true")).toJson())
        assertThat(back.identity.storageKey).isEqualTo("kc761:ABC")
        assertThat(DeviceSettingsSnapshot.fromJson(DeviceSettingsSnapshot(id, 5, emptyMap()).toJson(includeSerial = false)).identity.storageKey).isEmpty()
    }

    @Test
    fun legacyTextSnapshotsStillParse() {
        val text = """
            FieldTick detector settings snapshot
            driver=radiacode
            vendor=RadiaCode
            model=RC-110
            serial=RC-110-000042
            storageKey=RC-110-000042
            firmware.application=4.14 (Mar 1 2025)
            takenAtWallMs=1700000000000
            restorable=reg.DR_LEV1_uR_h
            calibration=reg.CHN_TO_keV_A1
            reg.DR_LEV1_uR_h=250 µR/h
            reg.CHN_TO_keV_A1=2.4
            raw:reg.DR_LEV1_uR_h=250
        """.trimIndent()
        val s = DeviceSettingsSnapshot.parse(text)!!
        assertThat(s.identity.storageKey).isEqualTo("RC-110-000042")
        assertThat(s.identity.applicationFirmware!!.version).isEqualTo("4.14")
        assertThat(s.identity.applicationFirmware!!.build).isEqualTo("Mar 1 2025")
        assertThat(s.values).containsExactly("reg.DR_LEV1_uR_h", "250 µR/h", "reg.CHN_TO_keV_A1", "2.4")
        // Register values are vendor data: never restored, never treated as calibration.
        assertThat(s.restorableKeys).isEmpty()
        assertThat(s.calibrationKeys).isEmpty()
        assertThat(DeviceSettingsSnapshot.parse("hello")).isNull()
    }
}

private class FakeDriver(override val id: String, override val matcher: AdvertisementMatcher, simulator: Boolean = false) : DetectorDriver {
    override val displayName = id
    override val vendor = "v"
    override val sensorKind = DetectorSensorKind.UNKNOWN
    override val links = listOf(LinkProfile.BleGatt(NordicUart.profile(id)))
    override val isSimulator = simulator
    override fun create(transport: DetectorTransport, env: DriverEnvironment): DetectorConnection = FakeConnection()
}

private class FakeConnection : BaseDetectorConnection("fake", DriverEnvironment()) {
    val performed = ArrayList<String>()
    var failNext: Throwable? = null
    override suspend fun doHandshake() = HandshakeResult(
        DetectorIdentity("fake", "V", "M", "S", emptyList(), storageKey = "fake:S"),
        Capabilities(setOf(Capability.LOCATOR_BEEP), 1000),
        DetectorProfile(10.0),
    )
    @Suppress("UNCHECKED_CAST")
    override suspend fun <R> perform(command: DetectorCommand<R>): R {
        failNext?.let { failNext = null; throw it }
        performed += command.name
        return Unit as R
    }
    override fun events(): Flow<DetectorEvent> = emptyFlow()
}

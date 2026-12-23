package app.fieldtick.detector.bgeigie

import app.fieldtick.detector.AdvertisementMatcher
import app.fieldtick.detector.BaseDetectorConnection
import app.fieldtick.detector.Capabilities
import app.fieldtick.detector.Capability
import app.fieldtick.detector.Channel as LinkChannel
import app.fieldtick.detector.CharacteristicRole
import app.fieldtick.detector.CharacteristicSpec
import app.fieldtick.detector.DetectorCommand
import app.fieldtick.detector.DetectorConnection
import app.fieldtick.detector.DetectorDiagnostics
import app.fieldtick.detector.DetectorDriver
import app.fieldtick.detector.DetectorEvent
import app.fieldtick.detector.DetectorIdentity
import app.fieldtick.detector.DetectorLinkLostException
import app.fieldtick.detector.DetectorProfile
import app.fieldtick.detector.DetectorTimeoutException
import app.fieldtick.detector.DetectorTransport
import app.fieldtick.detector.DeviceInformation
import app.fieldtick.detector.DeviceSettingsSnapshot
import app.fieldtick.detector.DiagnosticEntry
import app.fieldtick.detector.DiagnosticKeys
import app.fieldtick.detector.DiagnosticSection
import app.fieldtick.detector.DiagnosticSectionId
import app.fieldtick.detector.DriverEnvironment
import app.fieldtick.detector.FirmwareComponent
import app.fieldtick.detector.FirmwareInfo
import app.fieldtick.detector.FirmwareUpdatePath
import app.fieldtick.detector.GattProfile
import app.fieldtick.detector.HandshakeResult
import app.fieldtick.detector.LinkDiagnosticKind
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.ReadingStamper
import app.fieldtick.detector.SubscribeMode
import app.fieldtick.detector.TransportEvent
import app.fieldtick.detector.WriteType
import app.fieldtick.detector.framing.FramerOutput
import app.fieldtick.detector.readDeviceInformation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Safecast bGeigie family over BLE (Nano + BLEbee, bGeigieZen; bGeigieCast's BLE reporter is
 * disabled in its current firmware). Read-only push device. Readings are the device's 1-minute CPM
 * (as cps, `deviceFiltered`) plus the exact 5-s count; no device dose rate is advertised, so the app
 * derives µSv/h with Safecast's 334 CPM per µSv/h (LND 7317) and labels it estimated. The sentence's
 * GPS fix becomes [DetectorEvent.Reading.position]. See docs/drivers/BGEIGIE.md.
 */
class BGeigieDriver : DetectorDriver {
    override val id = ID
    override val displayName = "Safecast bGeigie"
    override val vendor = VENDOR

    override val links: List<LinkProfile> = listOf(
        LinkProfile.BleGatt(
            GattProfile(
                name = "bGeigie (BLEbee serial)",
                serviceUuid = BGeigieProtocol.SERVICE,
                characteristics = listOf(
                    CharacteristicSpec(BGeigieProtocol.DATA_NOTIFY, setOf(CharacteristicRole.INBOUND), subscribe = SubscribeMode.NOTIFY,
                        label = "bGeigie data (firmware name: RX)"),
                    // Declared for completeness; FieldTick never writes to the device.
                    CharacteristicSpec(BGeigieProtocol.DATA_WRITE, setOf(CharacteristicRole.WRITE), writeType = WriteType.WITHOUT_RESPONSE,
                        required = false, label = "bGeigie TX (unused)"),
                ),
                preferredMtu = 23, // the firmware sends 20-byte segments regardless of MTU
                highConnectionPriority = false,
                extraServices = mapOf(GattProfile.DEVICE_INFORMATION_SERVICE to GattProfile.DEVICE_INFORMATION),
            )
        )
    )

    override val matcher = AdvertisementMatcher(
        serviceUuids = setOf(BGeigieProtocol.SERVICE),
        namePattern = Regex("^(BLEbee|bGeigie)", RegexOption.IGNORE_CASE),
    )

    override fun create(transport: DetectorTransport, env: DriverEnvironment): DetectorConnection =
        BGeigieConnection(transport, env, ::storageKey)

    companion object {
        const val ID = "bgeigie"
        const val VENDOR = "Safecast"
        /** Longer than one 5-s period plus slack, so the first sentence is always seen. */
        const val FIRST_SENTENCE_TIMEOUT_MS = 12_000L
    }
}

class BGeigieConnection(
    private val transport: DetectorTransport,
    env: DriverEnvironment,
    private val storageKey: (String) -> String,
) : BaseDetectorConnection(BGeigieDriver.ID, env) {

    private sealed interface Item {
        class Ok(val s: BGeigieProtocol.Sentence) : Item
        class Bad(val reason: String) : Item
    }

    private val framer = BGeigieProtocol.newFramer()
    private val data = Channel<Item>(Channel.UNLIMITED)
    private val first = CompletableDeferred<BGeigieProtocol.Sentence>()
    private val stamper = ReadingStamper(BGeigieProtocol.NOMINAL_INTERVAL_MS)
    private var dis = DeviceInformation()
    @Volatile private var sentences = 0
    @Volatile private var rejected = 0
    @Volatile private var discardedBytes = 0
    @Volatile private var last: BGeigieProtocol.Sentence? = null

    init {
        transport.setInboundHandler { p ->
            if (p.channel !is LinkChannel.Stream && p.characteristic != BGeigieProtocol.DATA_NOTIFY) return@setInboundHandler
            for (out in framer.feed(p.bytes)) when (out) {
                is FramerOutput.Frame -> when (val r = BGeigieProtocol.parse(String(out.bytes, Charsets.US_ASCII))) {
                    is BGeigieProtocol.Parsed.Ok -> { sentences++; last = r.sentence; first.complete(r.sentence); data.trySend(Item.Ok(r.sentence)) }
                    is BGeigieProtocol.Parsed.Bad -> { rejected++; data.trySend(Item.Bad(r.reason)) }
                }
                is FramerOutput.Discarded -> { discardedBytes += out.bytes.size; data.trySend(Item.Bad(out.reason)) }
            }
        }
        transport.setLinkListener { if (it is TransportEvent.Disconnected) abort("link lost: ${it.reason}") }
    }

    override fun onAbort(reason: String) {
        val e = DetectorLinkLostException(reason)
        first.completeExceptionally(e)
        data.close(e)
    }

    override suspend fun onClose() { data.close() }

    override suspend fun doHandshake(): HandshakeResult {
        dis = transport.readDeviceInformation()
        // The device id is only in the sentences: wait for the first one (they come every 5 s).
        val firstSentence = withTimeoutOrNull(BGeigieDriver.FIRST_SENTENCE_TIMEOUT_MS) { first.await() }
        // Every sentence (void ones too) carries the device id, the only stable key: no fallback to an
        // address, which would split one unit's data across two storage keys.
        val s = firstSentence ?: throw DetectorTimeoutException("bGeigie: no data sentence within ${BGeigieDriver.FIRST_SENTENCE_TIMEOUT_MS} ms")
        val serial = s.deviceId
        val model = s.model
        val identity = DetectorIdentity(
            driverId = driverId,
            vendor = BGeigieDriver.VENDOR,
            model = model,
            serial = serial,
            firmware = listOf(FirmwareComponent(DetectorIdentity.FW_APPLICATION, dis.firmwareRevision ?: "unknown")),
            hardwareRevision = dis.hardwareRevision,
            storageKey = storageKey(serial),
            extra = buildMap {
                put("sentence.header", s.header)
                dis.modelNumber?.let { put("dis.model", it) }
            },
        )
        val caps = Capabilities(
            supported = setOf(
                Capability.LIVE_COUNT_RATE, Capability.INTERVAL_COUNTS, Capability.DEVICE_POSITION,
                Capability.DIAGNOSTICS, Capability.FIRMWARE_INFO,
            ),
            nominalReadingIntervalMs = BGeigieProtocol.NOMINAL_INTERVAL_MS,
        )
        val profile = DetectorProfile(
            cpsPerMicroSvH = BGeigieProtocol.CPS_PER_MICRO_SV_H,
            sensor = "LND 7317 pancake GM tube",
            source = "Safecast: 334 CPM per µSv/h for the LND 7317 (Cs-137); dose rate is derived by the app, not measured by the device",
        )
        return HandshakeResult(identity, caps, profile)
    }

    override fun events(): Flow<DetectorEvent> = flow {
        while (true) {
            checkUsable()
            val item = try { data.receive() } catch (e: ClosedReceiveChannelException) { checkUsable(); throw DetectorLinkLostException("closed") }
            val now = env.clock.elapsedMs()
            val wall = env.clock.wallMs()
            when (item) {
                is Item.Bad -> emit(DetectorEvent.LinkDiagnostic(now, wall, LinkDiagnosticKind.FRAME_DISCARDED, "bGeigie: ${item.reason}"))
                is Item.Ok -> {
                    val s = item.s
                    if (!s.radiationValid) {
                        emit(DetectorEvent.LinkDiagnostic(now, wall, LinkDiagnosticKind.INFO, "bGeigie: count void (warming up or zero CPM), reading skipped"))
                        continue
                    }
                    val st = stamper.stamp(1, now, wall).single()
                    emit(DetectorEvent.Reading(
                        st.elapsedMs, st.wallMs,
                        cps = s.cpm / 60.0,
                        counts = s.cp5s,
                        intervalMs = BGeigieProtocol.CP5S_WINDOW_MS,
                        deviceFiltered = true,
                        position = s.position,
                    ))
                }
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    override suspend fun <R> perform(command: DetectorCommand<R>): R = when (command) {
        DetectorCommand.ReadFirmwareInfo -> firmwareInfo() as R
        is DetectorCommand.ReadDiagnostics -> diagnostics() as R
        DetectorCommand.ReadSettingsSnapshot -> DeviceSettingsSnapshot(identity!!, env.clock.wallMs(), emptyMap()) as R
        else -> throw IllegalStateException("${command.name} reached perform() without capability")
    }

    private fun firmwareInfo() = FirmwareInfo(
        components = identity!!.firmware,
        details = listOfNotNull(
            dis.modelNumber?.let { DiagnosticEntry(DiagnosticKeys.HW_PRODUCT_NAME, "Model number (DIS)", it) },
            dis.manufacturerName?.let { DiagnosticEntry(DiagnosticKeys.HW_MANUFACTURER, "Manufacturer", it) },
        ),
        // Nano firmware is flashed over its serial header with Safecast's tools; nothing over BLE.
        updatePath = FirmwareUpdatePath.Unknown,
    )

    private suspend fun diagnostics(): DetectorDiagnostics {
        val id = identity!!
        val s = last
        val rssi = transport.readRssi()
        return DetectorDiagnostics(
            identity = id,
            sections = listOf(
                DiagnosticSection(DiagnosticSectionId.IDENTITY, listOf(
                    DiagnosticEntry(DiagnosticKeys.VENDOR, "Vendor", id.vendor),
                    DiagnosticEntry(DiagnosticKeys.MODEL, "Model", id.model),
                    DiagnosticEntry(DiagnosticKeys.SERIAL, "Device ID", id.serial, sensitive = true),
                    DiagnosticEntry(DiagnosticKeys.DRIVER, "Driver", driverId),
                )),
                DiagnosticSection(DiagnosticSectionId.FIRMWARE, listOf(
                    DiagnosticEntry(DiagnosticKeys.FW_APPLICATION, "Firmware", id.applicationFirmware?.version ?: "unknown"),
                )),
                DiagnosticSection(DiagnosticSectionId.HARDWARE, listOf(
                    DiagnosticEntry(DiagnosticKeys.HW_SENSOR, "Sensor", "LND 7317"),
                    DiagnosticEntry(DiagnosticKeys.HW_SENSITIVITY, "Conversion", "334", unit = "CPM per µSv/h", note = "Safecast, Cs-137"),
                )),
                DiagnosticSection(DiagnosticSectionId.LIVE, listOfNotNull(
                    s?.let { DiagnosticEntry("live.cpm", "CPM (1 min)", "${it.cpm}") },
                    s?.let { DiagnosticEntry("live.total", "Total counts", "${it.total}") },
                    s?.let { DiagnosticEntry("live.count_valid", "Count valid", if (it.radiationValid) "A" else "V") },
                    s?.let { DiagnosticEntry("live.gps_valid", "GPS fix", if (it.gpsValid) "A" else "V") },
                    s?.position?.satellites?.let { DiagnosticEntry("live.gps_satellites", "Satellites", "$it") },
                )),
                DiagnosticSection(DiagnosticSectionId.LINK, listOfNotNull(
                    DiagnosticEntry(DiagnosticKeys.LINK_MTU, "MTU", "${transport.mtu}"),
                    rssi?.let { DiagnosticEntry(DiagnosticKeys.LIVE_RSSI, "Signal (RSSI)", "$it", unit = "dBm") },
                    DiagnosticEntry("link.sentences", "Sentences", "$sentences"),
                    DiagnosticEntry("link.rejected", "Sentences rejected", "$rejected"),
                    DiagnosticEntry("link.discarded", "Discarded bytes", "$discardedBytes"),
                )),
            ),
            firmware = firmwareInfo(), registers = null, configurationText = null, collectedAtWallMs = env.clock.wallMs(),
        )
    }
}

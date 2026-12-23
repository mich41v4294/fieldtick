package app.fieldtick.detector.atom

import app.fieldtick.detector.AdvertisementMatcher
import app.fieldtick.detector.BaseDetectorConnection
import app.fieldtick.detector.Bonding
import app.fieldtick.detector.Capabilities
import app.fieldtick.detector.Capability
import app.fieldtick.detector.Channel as LinkChannel
import app.fieldtick.detector.CharacteristicRole
import app.fieldtick.detector.CharacteristicSpec
import app.fieldtick.detector.Chunking
import app.fieldtick.detector.DetectorCommand
import app.fieldtick.detector.DetectorConnection
import app.fieldtick.detector.DetectorDiagnostics
import app.fieldtick.detector.DetectorDriver
import app.fieldtick.detector.DetectorEvent
import app.fieldtick.detector.DetectorIdentity
import app.fieldtick.detector.DetectorLinkLostException
import app.fieldtick.detector.DetectorProfile
import app.fieldtick.detector.DetectorProtocolException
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
import app.fieldtick.detector.readDeviceInformation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * KB Radar Atom family: AtomFast, AtomSwift, AtomTag. Push device: subscribes to the data
 * characteristic and maps each 13-byte frame to a [DetectorEvent.Reading] plus a
 * [DetectorEvent.Status]. Read-only: the settings characteristic is declared (the GATT profile
 * needs a WRITE role) but never written. See docs/drivers/ATOM.md.
 */
class AtomDriver : DetectorDriver {
    override val id = ID
    override val displayName = "Atom (AtomFast / AtomSwift / AtomTag)"
    override val vendor = VENDOR

    override val links: List<LinkProfile> = listOf(
        LinkProfile.BleGatt(
            GattProfile(
                name = "Atom",
                serviceUuid = AtomProtocol.SERVICE,
                characteristics = listOf(
                    CharacteristicSpec(AtomProtocol.DATA, setOf(CharacteristicRole.INBOUND), subscribe = SubscribeMode.NOTIFY, label = "Atom data"),
                    // Declared so the profile is complete; FieldTick never writes it (read-only driver).
                    CharacteristicSpec(AtomProtocol.SETTINGS, setOf(CharacteristicRole.WRITE), writeType = WriteType.WITH_RESPONSE, required = false, label = "Atom settings"),
                ),
                // The device ignores the MTU exchange (atomfast-esp32 live notes); 13-byte frames fit in 20.
                preferredMtu = 23,
                chunking = Chunking.MtuPayload,
                bonding = Bonding.NONE,
                highConnectionPriority = false,
                extraServices = mapOf(GattProfile.DEVICE_INFORMATION_SERVICE to GattProfile.DEVICE_INFORMATION),
            )
        )
    )

    override val matcher = AdvertisementMatcher(
        serviceUuids = setOf(AtomProtocol.SERVICE),
        namePattern = Regex("atom ?(fast|swift|tag)", RegexOption.IGNORE_CASE),
    )

    override fun create(transport: DetectorTransport, env: DriverEnvironment): DetectorConnection =
        AtomConnection(transport, env, ::storageKey)

    companion object {
        const val ID = "atom"
        const val VENDOR = "KB Radar"
    }
}

class AtomConnection(
    private val transport: DetectorTransport,
    env: DriverEnvironment,
    private val storageKey: (String) -> String,
) : BaseDetectorConnection(AtomDriver.ID, env) {

    private sealed interface Item {
        class Data(val frame: AtomProtocol.Frame) : Item
        class Bad(val reason: String) : Item
    }

    private val data = Channel<Item>(Channel.UNLIMITED)
    private val stamper = ReadingStamper(AtomProtocol.NOMINAL_INTERVAL_MS)
    private var dis = DeviceInformation()
    private var model = AtomProtocol.UNKNOWN
    @Volatile private var frames = 0
    @Volatile private var badFrames = 0
    @Volatile private var lastFrame: AtomProtocol.Frame? = null

    init {
        transport.setInboundHandler { p ->
            if (p.channel !is LinkChannel.Stream && p.characteristic != AtomProtocol.DATA) return@setInboundHandler
            when (val r = AtomProtocol.parse(p.bytes)) {
                is AtomProtocol.Parsed.Ok -> { frames++; lastFrame = r.frame; data.trySend(Item.Data(r.frame)) }
                is AtomProtocol.Parsed.Bad -> { badFrames++; data.trySend(Item.Bad(r.reason)) }
            }
        }
        transport.setLinkListener { if (it is TransportEvent.Disconnected) abort("link lost: ${it.reason}") }
    }

    override fun onAbort(reason: String) { data.close(DetectorLinkLostException(reason)) }
    override suspend fun onClose() { data.close() }

    override suspend fun doHandshake(): HandshakeResult {
        dis = transport.readDeviceInformation()
        model = AtomProtocol.modelFrom(dis.modelNumber, transport.peerName)
        // Never a constant serial: it is the per-device storage key.
        val serial = dis.serialNumber ?: transport.peerAddress?.let { "BLE-${it.uppercase()}" }
            ?: throw DetectorProtocolException("Atom: no serial number (DIS 0x2A25) and the transport reports no peer address")
        val identity = DetectorIdentity(
            driverId = driverId,
            vendor = AtomDriver.VENDOR,
            model = model.name,
            serial = serial,
            firmware = listOf(FirmwareComponent(DetectorIdentity.FW_APPLICATION, dis.firmwareRevision ?: UNKNOWN_VERSION)) +
                listOfNotNull(dis.softwareRevision?.let { FirmwareComponent("software", it) }),
            hardwareRevision = dis.hardwareRevision,
            storageKey = storageKey(serial),
            extra = buildMap {
                dis.modelNumber?.let { put("dis.model", it) }
                dis.manufacturerName?.let { put("dis.manufacturer", it) }
                if (dis.serialNumber == null) put("serial.source", "ble_address")
            },
        )
        val caps = Capabilities(
            supported = setOf(
                Capability.LIVE_COUNT_RATE, Capability.DOSE_RATE, Capability.ACCUMULATED_DOSE,
                Capability.BATTERY, Capability.TEMPERATURE, Capability.DIAGNOSTICS, Capability.FIRMWARE_INFO,
            ),
            nominalReadingIntervalMs = AtomProtocol.NOMINAL_INTERVAL_MS,
        )
        val profile = DetectorProfile(cpsPerMicroSvH = model.cpsPerMicroSvH, sensor = model.sensor, source = model.source)
        return HandshakeResult(identity, caps, profile)
    }

    override fun events(): Flow<DetectorEvent> = flow {
        var lastStatus: Triple<Int?, Int?, Long>? = null
        var sinceStatus = 0
        while (true) {
            checkUsable()
            val item = try { data.receive() } catch (e: ClosedReceiveChannelException) { checkUsable(); throw DetectorLinkLostException("closed") }
            val now = env.clock.elapsedMs()
            val wall = env.clock.wallMs()
            when (item) {
                is Item.Bad -> emit(DetectorEvent.LinkDiagnostic(now, wall, LinkDiagnosticKind.FRAME_DISCARDED, "Atom: ${item.reason}"))
                is Item.Data -> {
                    val f = item.frame
                    val s = stamper.stamp(1, now, wall).single()
                    emit(DetectorEvent.Reading(s.elapsedMs, s.wallMs, cps = f.indicativeCps, doseRateMicroSvH = f.doseRateMicroSvH))
                    // Status when something visible changed, else every ~30 s (dose creeps slowly).
                    val key = Triple(f.batteryPct, f.temperatureC, (f.accumulatedDoseMicroSv * 100).toLong())
                    if (key != lastStatus || ++sinceStatus >= 15) {
                        lastStatus = key
                        sinceStatus = 0
                        emit(DetectorEvent.Status(s.elapsedMs, s.wallMs, batteryPct = f.batteryPct, temperatureC = f.temperatureC?.toDouble(),
                            accumulatedDoseMicroSv = f.accumulatedDoseMicroSv))
                    }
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
            dis.hardwareRevision?.let { DiagnosticEntry("hw.revision", "Hardware revision", it) },
            dis.manufacturerName?.let { DiagnosticEntry(DiagnosticKeys.HW_MANUFACTURER, "Manufacturer", it) },
        ),
        // Updates happen in the vendor's own app; the protocol is not documented. Not offered here.
        updatePath = FirmwareUpdatePath.Unknown,
    )

    private suspend fun diagnostics(): DetectorDiagnostics {
        val id = identity!!
        val rssi = transport.readRssi()
        val f = lastFrame
        return DetectorDiagnostics(
            identity = id,
            sections = listOf(
                DiagnosticSection(DiagnosticSectionId.IDENTITY, listOf(
                    DiagnosticEntry(DiagnosticKeys.VENDOR, "Vendor", id.vendor),
                    DiagnosticEntry(DiagnosticKeys.MODEL, "Model", id.model),
                    DiagnosticEntry(DiagnosticKeys.SERIAL, "Serial number", id.serial, sensitive = true,
                        note = if (dis.serialNumber == null) "Bluetooth address; the device reports no serial number" else null),
                    DiagnosticEntry(DiagnosticKeys.DRIVER, "Driver", driverId),
                )),
                DiagnosticSection(DiagnosticSectionId.FIRMWARE, listOf(
                    DiagnosticEntry(DiagnosticKeys.FW_APPLICATION, "Firmware", id.applicationFirmware?.version ?: UNKNOWN_VERSION),
                )),
                DiagnosticSection(DiagnosticSectionId.HARDWARE, listOfNotNull(
                    model.sensor?.let { DiagnosticEntry(DiagnosticKeys.HW_SENSOR, "Sensor", it) },
                    DiagnosticEntry(DiagnosticKeys.HW_SENSITIVITY, "Sensitivity", "%.2f".format(java.util.Locale.ROOT, model.cpsPerMicroSvH), unit = "cps per µSv/h", note = model.source),
                )),
                DiagnosticSection(DiagnosticSectionId.LIVE, listOfNotNull(
                    f?.temperatureC?.let { DiagnosticEntry(DiagnosticKeys.LIVE_TEMPERATURE, "Temperature", "$it", unit = "°C") },
                    f?.let { DiagnosticEntry(DiagnosticKeys.LIVE_STATUS_FLAGS, "Frame flags", "0x%02x".format(it.flags), noteKey = app.fieldtick.detector.NoteKeys.MEANING_UNVERIFIED) },
                    f?.let { DiagnosticEntry("live.pulses", "Pulses per frame", "${it.pulses}", note = "count window assumed 2 s (unverified)") },
                )),
                DiagnosticSection(DiagnosticSectionId.LINK, listOfNotNull(
                    DiagnosticEntry(DiagnosticKeys.LINK_MTU, "MTU", "${transport.mtu}"),
                    rssi?.let { DiagnosticEntry(DiagnosticKeys.LIVE_RSSI, "Signal (RSSI)", "$it", unit = "dBm") },
                    DiagnosticEntry("link.frames", "Frames received", "$frames"),
                    DiagnosticEntry("link.bad_frames", "Frames rejected", "$badFrames"),
                )),
            ),
            firmware = firmwareInfo(), registers = null, configurationText = null, collectedAtWallMs = env.clock.wallMs(),
        )
    }

    private companion object { const val UNKNOWN_VERSION = "unknown" }
}

package app.fieldtick.detector.multigeiger

import app.fieldtick.detector.AdvertisementMatcher
import app.fieldtick.detector.BaseDetectorConnection
import app.fieldtick.detector.Capabilities
import app.fieldtick.detector.Capability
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
import app.fieldtick.detector.DetectorProtocolException
import app.fieldtick.detector.DetectorTransport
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeoutOrNull

/**
 * MultiGeiger (ecocurious) protocol facts, from its documentation (the firmware is GPL-3.0: facts
 * only, no code). The device reuses the standard BLE **Heart Rate service** 0x180D:
 * - 0x2A37 Heart Rate Measurement (notify): flags 0x09, u16 LE "heart rate" = **CPM**, u16 LE
 *   "energy expended" = rolling packet counter;
 * - 0x2A38 Body Sensor Location (read): the tube type index (1 SBM-20, 2 SBM-19, 3 Si22G, 0 unknown);
 * - 0x2A39 Heart Rate Control Point (write 0x01 resets the counter; FieldTick never writes it).
 * The CPM is the count rate over the last display interval: 10 s, or sooner once 100 counts arrived.
 */
object MultiGeigerProtocol {
    val SERVICE = GattProfile.uuid16(0x180D)
    val MEASUREMENT = GattProfile.uuid16(0x2A37)
    val SENSOR_LOCATION = GattProfile.uuid16(0x2A38)
    val CONTROL_POINT = GattProfile.uuid16(0x2A39)

    const val NOMINAL_INTERVAL_MS = 10_000L

    data class Tube(val index: Int, val name: String, val cpsPerMicroSvH: Double, val source: String)

    /** Conversion factors of the MultiGeiger firmware's tube table (`tube.cpp`), as facts. */
    val TUBES = mapOf(
        1 to Tube(1, "SBM-20", 2.47, "MultiGeiger firmware tube table: SBM-20 from the datasheet, 2.47 cps per µSv/h"),
        2 to Tube(2, "SBM-19", 9.81888, "MultiGeiger firmware tube table: SBM-19 from the datasheet, 9.81888 cps per µSv/h"),
        3 to Tube(3, "Si22G", 12.2792, "MultiGeiger firmware tube table: Si22G, 44205 counts per µSv next to a BfS station (12.2792 cps per µSv/h)"),
    )
    /** Index 0 has no factor in the firmware; FieldTick needs one, so it assumes an SBM-20 and says so. */
    val UNKNOWN_TUBE = Tube(0, "unknown tube", 2.47, "ESTIMATED: tube type not reported (index 0); SBM-20 factor assumed")

    /**
     * When 0x2A38 can't be read at all, assume the firmware's default build (`TUBE_TYPE Si22G` in
     * `userdefines-example.h`): the factors differ about fivefold, so the default is the safer guess.
     */
    val UNREAD_TUBE = Tube(3, "Si22G (assumed)", 12.2792, "ESTIMATED: tube type could not be read; the firmware's default tube (Si22G) assumed")

    /** [index] null = not read (→ [UNREAD_TUBE]); 0 or unknown = [UNKNOWN_TUBE]. */
    fun tube(index: Int?): Tube = if (index == null) UNREAD_TUBE else TUBES[index] ?: UNKNOWN_TUBE

    data class Measurement(val cpm: Int, val counter: Int?)

    /** Parses a standard Heart Rate Measurement value (8- or 16-bit, optional energy/RR fields). */
    fun parseMeasurement(b: ByteArray): Measurement? {
        if (b.isEmpty()) return null
        val flags = b[0].toInt() and 0xFF
        var i = 1
        val wide = flags and 0x01 != 0
        val need = 1 + (if (wide) 2 else 1) + (if (flags and 0x08 != 0) 2 else 0)
        if (b.size < need) return null
        val value = if (wide) (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8) else b[i].toInt() and 0xFF
        i += if (wide) 2 else 1
        val counter = if (flags and 0x08 != 0) (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8) else null
        if (flags and 0x10 == 0 && b.size != need) return null // nothing else may follow without RR intervals
        return Measurement(value, counter)
    }

    fun encodeMeasurement(cpm: Int, counter: Int): ByteArray =
        byteArrayOf(0x09, cpm.toByte(), (cpm ushr 8).toByte(), counter.toByte(), (counter ushr 8).toByte())
}

class MultiGeigerDriver : DetectorDriver {
    override val id = ID
    override val displayName = "MultiGeiger"
    override val vendor = VENDOR

    override val links: List<LinkProfile> = listOf(
        LinkProfile.BleGatt(
            GattProfile(
                name = "MultiGeiger (Heart Rate service)",
                serviceUuid = MultiGeigerProtocol.SERVICE,
                characteristics = listOf(
                    CharacteristicSpec(MultiGeigerProtocol.MEASUREMENT, setOf(CharacteristicRole.INBOUND), subscribe = SubscribeMode.NOTIFY, label = "CPM (HR measurement)"),
                    CharacteristicSpec(MultiGeigerProtocol.SENSOR_LOCATION, setOf(CharacteristicRole.READ), required = false, label = "Tube type (sensor location)"),
                    // Declared for completeness; never written.
                    CharacteristicSpec(MultiGeigerProtocol.CONTROL_POINT, setOf(CharacteristicRole.WRITE), writeType = WriteType.WITH_RESPONSE, required = false, label = "HR control point"),
                ),
                preferredMtu = 23,
                highConnectionPriority = false,
            )
        )
    )

    /**
     * The device advertises "ESP32-<chip id>" and the generic Heart Rate service. Both are generic,
     * so only the two together match (a heart-rate strap or an "ESP32-…" gadget alone never does).
     */
    override val matcher = AdvertisementMatcher(
        genericServiceUuids = setOf(MultiGeigerProtocol.SERVICE),
        namePattern = Regex("^ESP32-\\d{7,8}$"),
        nameRequiresService = true,
    )

    override fun create(transport: DetectorTransport, env: DriverEnvironment): DetectorConnection =
        MultiGeigerConnection(transport, env, ::storageKey)

    companion object {
        const val ID = "multigeiger"
        const val VENDOR = "ecocurious (MultiGeiger)"
    }
}

class MultiGeigerConnection(
    private val transport: DetectorTransport,
    env: DriverEnvironment,
    private val storageKey: (String) -> String,
) : BaseDetectorConnection(MultiGeigerDriver.ID, env) {

    private sealed interface Item {
        class Ok(val m: MultiGeigerProtocol.Measurement) : Item
        class Bad(val reason: String) : Item
    }

    private val data = Channel<Item>(Channel.UNLIMITED)
    private val stamper = ReadingStamper(MultiGeigerProtocol.NOMINAL_INTERVAL_MS)
    private var tube = MultiGeigerProtocol.UNREAD_TUBE
    private var tubeIndex: Int? = null
    @Volatile private var packets = 0
    @Volatile private var missed = 0
    @Volatile private var bad = 0

    init {
        transport.setInboundHandler { p ->
            if (p.characteristic != MultiGeigerProtocol.MEASUREMENT) return@setInboundHandler
            val m = MultiGeigerProtocol.parseMeasurement(p.bytes)
            if (m == null) { bad++; data.trySend(Item.Bad("malformed measurement (${p.bytes.size} B)")) } else { packets++; data.trySend(Item.Ok(m)) }
        }
        transport.setLinkListener { if (it is TransportEvent.Disconnected) abort("link lost: ${it.reason}") }
    }

    override fun onAbort(reason: String) { data.close(DetectorLinkLostException(reason)) }
    override suspend fun onClose() { data.close() }

    override suspend fun doHandshake(): HandshakeResult {
        tubeIndex = try {
            withTimeoutOrNull(3_000) { transport.read(MultiGeigerProtocol.SENSOR_LOCATION) }?.firstOrNull()?.toInt()?.and(0xFF)
        } catch (e: CancellationException) { throw e } catch (e: DetectorLinkLostException) { throw e } catch (e: Exception) { null }
        tube = MultiGeigerProtocol.tube(tubeIndex)
        // The chip id in the name ("ESP32-1234567") is the device's own id (also its Wi-Fi AP name).
        val chipId = transport.peerName?.let { Regex("^ESP32-(\\d{6,8})$").find(it.trim())?.groupValues?.get(1) }
        val serial = chipId ?: transport.peerAddress?.let { "BLE-${it.uppercase()}" }
            ?: throw DetectorProtocolException("MultiGeiger: neither the advertised chip id nor the BLE address is known")
        val identity = DetectorIdentity(
            driverId = driverId,
            vendor = MultiGeigerDriver.VENDOR,
            model = "MultiGeiger (${tube.name})",
            serial = serial,
            // No version is exposed over BLE (no Device Information Service).
            firmware = listOf(FirmwareComponent(DetectorIdentity.FW_APPLICATION, "unknown")),
            storageKey = storageKey(serial),
            extra = mapOf("tube.index" to "${tubeIndex ?: "unread"}"),
        )
        val caps = Capabilities(
            supported = setOf(Capability.LIVE_COUNT_RATE, Capability.DIAGNOSTICS, Capability.FIRMWARE_INFO),
            nominalReadingIntervalMs = MultiGeigerProtocol.NOMINAL_INTERVAL_MS,
        )
        val profile = DetectorProfile(cpsPerMicroSvH = tube.cpsPerMicroSvH, sensor = "${tube.name} GM tube", source = tube.source)
        return HandshakeResult(identity, caps, profile)
    }

    override fun events(): Flow<DetectorEvent> = flow {
        var lastCounter: Int? = null
        while (true) {
            checkUsable()
            val item = try { data.receive() } catch (e: ClosedReceiveChannelException) { checkUsable(); throw DetectorLinkLostException("closed") }
            val now = env.clock.elapsedMs()
            val wall = env.clock.wallMs()
            when (item) {
                is Item.Bad -> emit(DetectorEvent.LinkDiagnostic(now, wall, LinkDiagnosticKind.FRAME_DISCARDED, "MultiGeiger: ${item.reason}"))
                is Item.Ok -> {
                    val c = item.m.counter
                    val prev = lastCounter
                    if (c != null && prev != null && c != ((prev + 1) and 0xFFFF) && c != 0) {
                        val gap = ((c - prev - 1) and 0xFFFF)
                        missed += gap
                        emit(DetectorEvent.LinkDiagnostic(now, wall, LinkDiagnosticKind.INFO, "MultiGeiger: $gap update(s) missed"))
                    }
                    lastCounter = c
                    val s = stamper.stamp(1, now, wall).single()
                    emit(DetectorEvent.Reading(s.elapsedMs, s.wallMs, cps = item.m.cpm / 60.0))
                }
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    override suspend fun <R> perform(command: DetectorCommand<R>): R = when (command) {
        DetectorCommand.ReadFirmwareInfo -> firmwareInfo() as R
        is DetectorCommand.ReadDiagnostics -> diagnostics() as R
        DetectorCommand.ReadSettingsSnapshot -> DeviceSettingsSnapshot(identity!!, env.clock.wallMs(), mapOf("tube.index" to "${tubeIndex ?: "unread"}")) as R
        else -> throw IllegalStateException("${command.name} reached perform() without capability")
    }

    private fun firmwareInfo() = FirmwareInfo(
        components = identity!!.firmware,
        // The device updates itself from a .bin uploaded in its own web UI; nothing over BLE.
        updatePath = FirmwareUpdatePath.Unknown,
    )

    private suspend fun diagnostics(): DetectorDiagnostics {
        val id = identity!!
        val rssi = transport.readRssi()
        return DetectorDiagnostics(
            identity = id,
            sections = listOf(
                DiagnosticSection(DiagnosticSectionId.IDENTITY, listOf(
                    DiagnosticEntry(DiagnosticKeys.VENDOR, "Vendor", id.vendor),
                    DiagnosticEntry(DiagnosticKeys.MODEL, "Model", id.model),
                    DiagnosticEntry(DiagnosticKeys.SERIAL, "Chip ID", id.serial, sensitive = true),
                    DiagnosticEntry(DiagnosticKeys.DRIVER, "Driver", driverId),
                )),
                DiagnosticSection(DiagnosticSectionId.HARDWARE, listOf(
                    DiagnosticEntry(DiagnosticKeys.HW_SENSOR, "Tube", tube.name, raw = "${tubeIndex ?: "unread"}"),
                    DiagnosticEntry(DiagnosticKeys.HW_SENSITIVITY, "Sensitivity", "${tube.cpsPerMicroSvH}", unit = "cps per µSv/h", note = tube.source),
                )),
                DiagnosticSection(DiagnosticSectionId.LINK, listOfNotNull(
                    DiagnosticEntry(DiagnosticKeys.LINK_MTU, "MTU", "${transport.mtu}"),
                    rssi?.let { DiagnosticEntry(DiagnosticKeys.LIVE_RSSI, "Signal (RSSI)", "$it", unit = "dBm") },
                    DiagnosticEntry("link.packets", "Updates", "$packets"),
                    DiagnosticEntry("link.missed", "Updates missed", "$missed"),
                    DiagnosticEntry("link.bad", "Malformed updates", "$bad"),
                )),
            ),
            firmware = firmwareInfo(), registers = null, configurationText = null, collectedAtWallMs = env.clock.wallMs(),
        )
    }
}

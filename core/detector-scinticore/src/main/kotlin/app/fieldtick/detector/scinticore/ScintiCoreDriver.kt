package app.fieldtick.detector.scinticore

import app.fieldtick.detector.AdvertisementMatcher
import app.fieldtick.detector.BaseDetectorConnection
import app.fieldtick.detector.Capabilities
import app.fieldtick.detector.Capability
import app.fieldtick.detector.DetectorCommand
import app.fieldtick.detector.DetectorConnection
import app.fieldtick.detector.DetectorDiagnostics
import app.fieldtick.detector.DetectorDriver
import app.fieldtick.detector.DetectorEvent
import app.fieldtick.detector.DetectorIdentity
import app.fieldtick.detector.DetectorLinkLostException
import app.fieldtick.detector.DetectorProfile
import app.fieldtick.detector.DetectorProtocolException
import app.fieldtick.detector.DetectorTimeoutException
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
import app.fieldtick.detector.HandshakeResult
import app.fieldtick.detector.LoopbackGattTransport
import app.fieldtick.detector.SimulatedDetectorDriver
import app.fieldtick.detector.LinkDiagnosticKind
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.NordicUart
import app.fieldtick.detector.ReadingStamper
import app.fieldtick.detector.TransportEvent
import app.fieldtick.detector.framing.FramerOutput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.time.ZoneOffset

/*
 * ScintiCore driver SKELETON. Everything marked TODO(spec) is a placeholder until the
 * ScintiCore BLE spec arrives (docs/drivers/SCINTICORE_SPEC_TEMPLATE.md). The placeholder protocol
 * in ScintiCoreProtocol.kt is invented so the whole pipeline (GATT profile → framing → events →
 * commands → conformance kit) is exercised end to end; replace it, keep the structure.
 */

class ScintiCoreDriver : DetectorDriver {
    override val id = ID
    override val displayName = "ScintiCore"
    override val vendor = "ScintiCore" // TODO(spec): vendor / maker name to show

    // TODO(spec): real service + characteristic UUIDs, write type, notify vs indicate, preferred MTU,
    //  bonding requirement. Nordic UART is a placeholder (common for ESP32/nRF hobby devices).
    private val bleProfile = NordicUart.profile(name = "ScintiCore (placeholder NUS)", preferredMtu = 185)
    override val links: List<LinkProfile> = listOf(LinkProfile.BleGatt(bleProfile))

    // TODO(spec): advertised name pattern / service UUID / manufacturer id (+ payload predicate).
    override val matcher = AdvertisementMatcher(
        genericServiceUuids = setOf(NordicUart.SERVICE), // NUS alone must never claim a device
        namePrefixes = listOf("ScintiCore"),
    )

    /** Placeholder protocol: offered in scans only in developer mode until the spec is implemented. */
    override val experimental = true

    override fun create(transport: DetectorTransport, env: DriverEnvironment): DetectorConnection =
        ScintiCoreConnection(transport, env, ::storageKey)

    companion object { const val ID = "scinticore" }
}

/**
 * Developer-mode simulator of the ScintiCore placeholder protocol ([FakeScintiCore] behind a loopback):
 * a push device without dose rate and without spectra, to exercise the capability-gated app paths
 * (derived dose rate, no spectrum tab, rock wizard without spectrum steps). Its data are flagged
 * simulated and keyed `scinticore-sim:<serial>`, never mixed with a real unit's.
 */
class ScintiCoreSimulatorDriver : SimulatedDetectorDriver {
    override val id = ID
    override val displayName = "ScintiCore simulator"
    override val vendor = "FieldTick"
    override val links: List<LinkProfile> = ScintiCoreDriver().links
    override val matcher = AdvertisementMatcher.NONE
    override val experimental = true

    override fun newSimulatorTransport(scope: CoroutineScope): DetectorTransport =
        LoopbackGattTransport((links.first() as LinkProfile.BleGatt).gatt, FakeScintiCore(scope), mtu = 185)

    override fun create(transport: DetectorTransport, env: DriverEnvironment): DetectorConnection =
        ScintiCoreConnection(transport, env, ::storageKey, driverId = ID, simulated = true)

    companion object { const val ID = "scinticore-sim" }
}

class ScintiCoreConnection(
    private val transport: DetectorTransport,
    env: DriverEnvironment,
    private val storageKey: (String) -> String,
    driverId: String = ScintiCoreDriver.ID,
    private val simulated: Boolean = false,
) : BaseDetectorConnection(driverId, env) {

    private val framer = ScintiCoreProtocol.newFramer()
    private val replies = Channel<ScintiCoreProtocol.Frame>(Channel.UNLIMITED)
    private val data = Channel<Any>(Channel.UNLIMITED)
    private val commandLock = Mutex()
    private val stamper = ReadingStamper(ScintiCoreProtocol.NOMINAL_INTERVAL_MS)
    private var info: ScintiCoreProtocol.Info? = null
    @Volatile private var discarded = 0

    init {
        transport.setInboundHandler { p ->
            // TODO(spec): if the device uses several inbound characteristics, route by p.characteristic.
            for (out in framer.feed(p.bytes)) when (out) {
                is FramerOutput.Frame -> {
                    val f = ScintiCoreProtocol.decode(out.bytes)
                    when {
                        f == null -> data.trySend(Discard("undecodable frame"))
                        f.type in ScintiCoreProtocol.REPLY_TYPES -> replies.trySend(f)
                        else -> data.trySend(f)
                    }
                }
                is FramerOutput.Discarded -> { discarded += out.bytes.size; data.trySend(Discard(out.reason)) }
            }
        }
        transport.setLinkListener { if (it is TransportEvent.Disconnected) abort("link lost: ${it.reason}") }
    }

    private class Discard(val reason: String)

    override fun onAbort(reason: String) {
        val e = DetectorLinkLostException(reason)
        replies.close(e)
        data.close(e)
    }

    override suspend fun onClose() {
        replies.close()
        data.close()
    }

    /** Sends one request and waits for its reply/ack. */
    private suspend fun request(type: Int, payload: ByteArray = ByteArray(0), expect: Int = ScintiCoreProtocol.T_ACK): ScintiCoreProtocol.Frame =
        commandLock.withLock {
            while (replies.tryReceive().isSuccess) Unit // drop stale replies
            transport.write(ScintiCoreProtocol.encode(type, payload))
            withTimeoutOrNull(ScintiCoreProtocol.REPLY_TIMEOUT_MS) {
                var f: ScintiCoreProtocol.Frame
                do {
                    f = try { replies.receive() } catch (e: ClosedReceiveChannelException) { throw DetectorLinkLostException("closed") }
                } while (f.type != expect || (expect == ScintiCoreProtocol.T_ACK && f.payload.firstOrNull()?.toInt() != type))
                f
            } ?: throw DetectorTimeoutException("ScintiCore: no reply to 0x%02x".format(type))
        }

    override suspend fun doHandshake(): HandshakeResult {
        val i = ScintiCoreProtocol.parseInfo(request(ScintiCoreProtocol.T_GET_INFO, expect = ScintiCoreProtocol.T_INFO).payload)
            ?: throw DetectorProtocolException("ScintiCore: malformed INFO")
        info = i
        val identity = DetectorIdentity(
            driverId = driverId, vendor = "ScintiCore", model = i.model, serial = i.serial,
            firmware = listOf(FirmwareComponent(DetectorIdentity.FW_APPLICATION, i.firmware)),
            hardwareRevision = i.hardware, storageKey = storageKey(i.serial), simulated = simulated,
        )
        // TODO(spec): real capabilities. Without DOSE_RATE the app derives µSv/h from cps / sensitivity.
        val caps = Capabilities(
            supported = setOf(
                Capability.LIVE_COUNT_RATE, Capability.INTERVAL_COUNTS, Capability.BATTERY, Capability.TEMPERATURE,
                Capability.LOCATOR_BEEP, Capability.TIME_SYNC, Capability.DIAGNOSTICS, Capability.FIRMWARE_INFO,
            ),
            nominalReadingIntervalMs = ScintiCoreProtocol.NOMINAL_INTERVAL_MS,
        )
        // TODO(spec): crystal, volume, Cs-137 sensitivity (cps per µSv/h), channels, energy range.
        val profile = DetectorProfile(cpsPerMicroSvH = 50.0, sensor = "TODO(spec)", source = "placeholder until the spec arrives")
        return HandshakeResult(identity, caps, profile)
    }

    override fun events(): Flow<DetectorEvent> = flow {
        while (true) {
            checkUsable()
            val item = try { data.receive() } catch (e: ClosedReceiveChannelException) { checkUsable(); throw DetectorLinkLostException("closed") }
            val now = env.clock.elapsedMs()
            val wall = env.clock.wallMs()
            when (item) {
                is Discard -> emit(DetectorEvent.LinkDiagnostic(now, wall, LinkDiagnosticKind.FRAME_DISCARDED, item.reason))
                is ScintiCoreProtocol.Frame -> when (item.type) {
                    ScintiCoreProtocol.T_MEASUREMENT -> ScintiCoreProtocol.parseMeasurement(item.payload)?.let { m ->
                        val s = stamper.stamp(1, now, wall).single()
                        emit(DetectorEvent.Reading(s.elapsedMs, s.wallMs, cps = m.counts * 1000.0 / m.intervalMs, counts = m.counts, intervalMs = m.intervalMs))
                    } ?: emit(DetectorEvent.LinkDiagnostic(now, wall, LinkDiagnosticKind.FRAME_DISCARDED, "bad measurement"))
                    ScintiCoreProtocol.T_STATUS -> ScintiCoreProtocol.parseStatus(item.payload)?.let { st ->
                        emit(DetectorEvent.Status(now, wall, batteryPct = st.batteryPct, temperatureC = st.temperatureC))
                    }
                    else -> emit(DetectorEvent.LinkDiagnostic(now, wall, LinkDiagnosticKind.INFO, "unhandled frame 0x%02x".format(item.type)))
                }
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    override suspend fun <R> perform(command: DetectorCommand<R>): R = when (command) {
        DetectorCommand.LocatorBeep -> { request(ScintiCoreProtocol.T_BEEP); Unit as R }
        is DetectorCommand.SyncTime -> {
            // TODO(spec): time format (epoch seconds UTC? local?).
            val epoch = command.localTime.toEpochSecond(ZoneOffset.UTC)
            request(ScintiCoreProtocol.T_SET_TIME, ScintiCoreProtocol.u32(epoch)); Unit as R
        }
        DetectorCommand.ReadFirmwareInfo -> firmwareInfo() as R
        is DetectorCommand.ReadDiagnostics -> diagnostics() as R
        DetectorCommand.ReadSettingsSnapshot -> DeviceSettingsSnapshot(identity!!, env.clock.wallMs(), emptyMap()) as R
        // Everything else is not advertised, so BaseDetectorConnection already refused it.
        else -> throw IllegalStateException("${command.name} reached perform() without capability")
    }

    private fun firmwareInfo() = FirmwareInfo(
        components = identity!!.firmware,
        details = listOfNotNull(info?.hardware?.let { DiagnosticEntry("hw.revision", "Hardware revision", it) }),
        // TODO(spec): if the spec documents an update protocol, FirmwareUpdatePath.InApp + FirmwareManager.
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
                    DiagnosticEntry(DiagnosticKeys.SERIAL, "Serial number", id.serial, sensitive = true),
                    DiagnosticEntry(DiagnosticKeys.DRIVER, "Driver", driverId),
                )),
                DiagnosticSection(DiagnosticSectionId.FIRMWARE, listOf(DiagnosticEntry(DiagnosticKeys.FW_APPLICATION, "Firmware", id.firmware.first().version))),
                DiagnosticSection(DiagnosticSectionId.LINK, listOfNotNull(
                    DiagnosticEntry(DiagnosticKeys.LINK_MTU, "MTU", "${transport.mtu}"),
                    rssi?.let { DiagnosticEntry(DiagnosticKeys.LIVE_RSSI, "Signal (RSSI)", "$it", unit = "dBm") },
                    DiagnosticEntry("link.discarded", "Discarded bytes", "$discarded"),
                )),
            ),
            firmware = firmwareInfo(), registers = null, configurationText = null, collectedAtWallMs = env.clock.wallMs(),
        )
    }
}

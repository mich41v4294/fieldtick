package app.fieldtick.detector.gqgmc

import app.fieldtick.detector.BaseDetectorConnection
import app.fieldtick.detector.Capabilities
import app.fieldtick.detector.Capability
import app.fieldtick.detector.Channel as LinkChannel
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
import app.fieldtick.detector.HandshakeResult
import app.fieldtick.detector.LinkDiagnosticKind
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.Parity
import app.fieldtick.detector.ReadingStamper
import app.fieldtick.detector.SerialPortConfigurable
import app.fieldtick.detector.TransportEvent
import app.fieldtick.detector.UsbId
import app.fieldtick.detector.UsbMatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.util.Locale

/**
 * GQ GMC Geiger counter driver (stock firmware, GQ-RFC1201 v1.40 / GQ-RFC1801 v1.00) over USB serial.
 *
 * Uses QinHeng CH340 (`1A86:7523`), which is an ambiguous shared USB-serial chip: [usbMatcher] is
 * intentionally [UsbMatcher.NONE] so FieldTick never auto-claims arbitrary CH340 hardware.
 * On connect, probes `<GETVER>>` at 115200 then 57600, reads `<GETSERIAL>>` and `<GETVOLT>>`, and
 * enables `<HEARTBEAT1>>` 1 Hz streaming.
 */
class GqGmcDriver : DetectorDriver {
    override val id = ID
    override val displayName = "GQ GMC"
    override val vendor = VENDOR

    override val links: List<LinkProfile> = listOf(USB_SERIAL_PROFILE)

    /** CH340 1A86:7523 is shared by many unrelated devices — never auto-claim. */
    override val usbMatcher: UsbMatcher = UsbMatcher.NONE

    override fun create(transport: DetectorTransport, env: DriverEnvironment): DetectorConnection =
        GqGmcConnection(transport, env, ::storageKey)

    companion object {
        const val ID = "gqgmc"
        const val VENDOR = "GQ Electronics"
        val CH340_ID = UsbId(vid = 0x1A86, pid = 0x7523, interfaceClass = UsbId.CLASS_VENDOR)
        val USB_SERIAL_PROFILE = LinkProfile.UsbSerial(
            name = "GQ GMC USB serial",
            ids = listOf(CH340_ID),
            baud = 115_200,
            dataBits = 8,
            parity = Parity.NONE,
            stopBits = 1,
            openDelayMs = 100L,
            flushOnOpen = true,
        )
        const val PROBE_TIMEOUT_MS = 1_500L
        const val REPLY_TIMEOUT_MS = 1_500L
        const val QUIET_WINDOW_MS = 120L
    }
}

class GqGmcConnection(
    private val transport: DetectorTransport,
    env: DriverEnvironment,
    private val storageKey: (String) -> String,
    private val baudCandidates: List<Int> = GqGmcProtocol.BAUD_PROBE_ORDER,
) : BaseDetectorConnection(GqGmcDriver.ID, env) {

    private val inboundBytes = Channel<ByteArray>(Channel.UNLIMITED)
    /** Bytes not yet consumed by a response or heartbeat frame; serial reads may be coalesced. */
    private val receiveBuffer = ByteArrayOutputStream()
    private val stamper = ReadingStamper(GqGmcProtocol.NOMINAL_INTERVAL_MS)

    @Volatile private var versionInfo: GqGmcProtocol.VersionInfo? = null
    @Volatile private var activeBaud: Int = baudCandidates.firstOrNull() ?: 115_200
    @Volatile private var serialHex: String? = null
    @Volatile private var lastVoltage: Double? = null
    @Volatile private var lastCpm: Long? = null
    @Volatile private var lastCps: Long? = null
    @Volatile private var heartbeats = 0
    @Volatile private var discardedFrames = 0
    @Volatile private var heartbeatEnabled = false

    init {
        transport.setInboundHandler { packet ->
            if (packet.channel is LinkChannel.Stream && packet.bytes.isNotEmpty()) {
                inboundBytes.trySend(packet.bytes)
            }
        }
        transport.setLinkListener { ev ->
            when (ev) {
                is TransportEvent.Disconnected -> abort("link lost: ${ev.reason}")
                is TransportEvent.Detached -> abort("detached: ${ev.reason}")
                is TransportEvent.PermissionLost -> abort("permission lost: ${ev.reason}")
                is TransportEvent.BlockedWhileLocked -> abort("blocked while locked: ${ev.reason}")
                is TransportEvent.MtuChanged -> Unit
            }
        }
    }

    override fun onAbort(reason: String) {
        inboundBytes.close(DetectorLinkLostException(reason))
    }

    override suspend fun onClose() {
        if (heartbeatEnabled && abortReason == null) {
            runCatching { transport.write(GqGmcProtocol.CMD_HEARTBEAT_OFF, LinkChannel.Stream) }
            heartbeatEnabled = false
        }
        inboundBytes.close()
    }

    /** Drops stale input only at a baud/probe boundary; response reads never discard their tail. */
    private fun drainInbound() {
        receiveBuffer.reset()
        while (inboundBytes.tryReceive().isSuccess) {
            // discard stale bytes
        }
    }

    private fun prependReceive(bytes: ByteArray) {
        if (bytes.isEmpty()) return
        val pending = receiveBuffer.toByteArray()
        receiveBuffer.reset()
        receiveBuffer.write(bytes)
        receiveBuffer.write(pending)
    }

    private suspend fun receiveChunk(timeoutMs: Long): ByteArray? {
        if (receiveBuffer.size() > 0) {
            val pending = receiveBuffer.toByteArray()
            receiveBuffer.reset()
            return pending
        }
        return try {
            if (timeoutMs == Long.MAX_VALUE) inboundBytes.receive()
            else withTimeoutOrNull(timeoutMs) { inboundBytes.receive() }
        } catch (e: ClosedReceiveChannelException) {
            checkUsable()
            throw DetectorLinkLostException("GQ GMC stream closed")
        }
    }

    private suspend fun readExactly(count: Int, timeoutMs: Long = GqGmcDriver.REPLY_TIMEOUT_MS): ByteArray? {
        val deadline = env.clock.elapsedMs() + timeoutMs
        while (receiveBuffer.size() < count) {
            val remaining = (deadline - env.clock.elapsedMs()).coerceAtLeast(1L)
            val chunk = receiveChunk(remaining) ?: return null
            receiveBuffer.write(chunk)
        }
        val pending = receiveBuffer.toByteArray()
        val result = pending.copyOf(count)
        receiveBuffer.reset()
        receiveBuffer.write(pending, count, pending.size - count)
        return result
    }

    private suspend fun readVariableAscii(timeoutMs: Long = GqGmcDriver.PROBE_TIMEOUT_MS): ByteArray? {
        val buf = ByteArrayOutputStream()
        val deadline = env.clock.elapsedMs() + timeoutMs
        while (buf.size() < 64) {
            val wait = if (buf.size() == 0) (deadline - env.clock.elapsedMs()).coerceAtLeast(1L)
            else GqGmcDriver.QUIET_WINDOW_MS
            val chunk = receiveChunk(wait) ?: break
            buf.write(chunk)
        }
        if (buf.size() == 0) return null
        val raw = buf.toByteArray()
        if (GqGmcProtocol.parseVersion(raw) != null) return raw

        // A USB read can contain a version response and the first heartbeat/response bytes in one
        // chunk. Return the valid version prefix and put the coalesced tail back for the next read.
        for (end in raw.size - 1 downTo 1) {
            if (GqGmcProtocol.parseVersion(raw.copyOf(end)) != null) {
                prependReceive(raw.copyOfRange(end, raw.size))
                return raw.copyOf(end)
            }
        }
        return raw
    }

    private suspend fun probeVersion(): GqGmcProtocol.VersionInfo {
        val configurable = transport as? SerialPortConfigurable
        val attempts = if (configurable != null) baudCandidates else listOf(activeBaud)
        var lastError = "no response to <GETVER>>"
        for (baud in attempts) {
            checkUsable()
            if (configurable != null) {
                configurable.configureSerial(baud, dataBits = 8, parity = Parity.NONE, stopBits = 1)
                configurable.flushInput()
            }
            drainInbound()
            // Make sure any leftover heartbeat stream from a prior session stops before probing.
            transport.write(GqGmcProtocol.CMD_GETVER, LinkChannel.Stream)
            val raw = readVariableAscii(GqGmcDriver.PROBE_TIMEOUT_MS)
            if (raw != null) {
                val parsed = GqGmcProtocol.parseVersion(raw)
                if (parsed != null) {
                    activeBaud = baud
                    return parsed
                }
                lastError = "unexpected <GETVER>> response at $baud baud (${raw.size} B)"
            } else {
                lastError = "no <GETVER>> response at $baud baud"
            }
        }
        throw DetectorProtocolException("GQ GMC probe failed: $lastError")
    }

    override suspend fun doHandshake(): HandshakeResult {
        val version = probeVersion()
        versionInfo = version
        val variant = version.variant

        // The version response may have been coalesced with stale heartbeat bytes. Start the
        // request/response sequence with a clean buffer, then retain every later response tail.
        drainInbound()
        transport.write(GqGmcProtocol.CMD_GETSERIAL, LinkChannel.Stream)
        val rawSerial = readExactly(GqGmcProtocol.SERIAL_BYTES)
        serialHex = rawSerial?.let(GqGmcProtocol::formatSerial)

        transport.write(GqGmcProtocol.CMD_GETVOLT, LinkChannel.Stream)
        val rawVolt = readExactly(variant.voltageBytes)
        lastVoltage = rawVolt?.let(GqGmcProtocol::parseVoltage)

        transport.write(GqGmcProtocol.CMD_GETCPM, LinkChannel.Stream)
        val rawCpm = readExactly(variant.countBytes)
        lastCpm = rawCpm?.let { GqGmcProtocol.decodeCount(it) }

        transport.write(GqGmcProtocol.CMD_HEARTBEAT_ON, LinkChannel.Stream)
        heartbeatEnabled = true

        val serial = serialHex ?: "${version.model}-${transport.peerAddress ?: "usb"}".replace(Regex("[^A-Za-z0-9_-]"), "_")
        val identity = DetectorIdentity(
            driverId = driverId,
            vendor = GqGmcDriver.VENDOR,
            model = version.model,
            serial = serial,
            firmware = listOf(FirmwareComponent(DetectorIdentity.FW_APPLICATION, version.revision)),
            storageKey = storageKey(serial),
            extra = buildMap {
                put("gqgmc.version_raw", version.raw)
                put("gqgmc.variant", variant.name)
                put("gqgmc.baud", "$activeBaud")
            },
        )
        val caps = Capabilities(
            supported = setOf(
                Capability.LIVE_COUNT_RATE,
                Capability.INTERVAL_COUNTS,
                Capability.DIAGNOSTICS,
                Capability.FIRMWARE_INFO,
            ),
            nominalReadingIntervalMs = GqGmcProtocol.NOMINAL_INTERVAL_MS,
        )
        val profile = DetectorProfile(
            cpsPerMicroSvH = version.cpsPerMicroSvH,
            sensor = version.tubeLabel,
            source = "Default ${"%.1f".format(Locale.ROOT, version.cpsPerMicroSvH * 60.0)} CPM per µSv/h (${version.tubeLabel}; device does not report calibration factor over serial)",
        )
        return HandshakeResult(identity, caps, profile)
    }

    override fun events(): Flow<DetectorEvent> = flow {
        val width = versionInfo?.variant?.countBytes ?: GqGmcProtocol.Variant.RFC1801.countBytes
        val frameBuf = ByteArray(width)
        var filled = 0
        while (true) {
            checkUsable()
            val chunk = try {
                receiveChunk(Long.MAX_VALUE) ?: continue
            } catch (e: CancellationException) {
                throw e
            }
            for (b in chunk) {
                frameBuf[filled++] = b
                if (filled < width) continue
                val now = env.clock.elapsedMs()
                val wall = env.clock.wallMs()
                val cpsCount = GqGmcProtocol.decodeCount(frameBuf, 0, width)
                if (cpsCount == null || cpsCount !in 0L..GqGmcProtocol.MAX_PLAUSIBLE_CPS) {
                    discardedFrames++
                    emit(
                        DetectorEvent.LinkDiagnostic(
                            now,
                            wall,
                            LinkDiagnosticKind.FRAME_DISCARDED,
                            "GQ GMC: implausible heartbeat count $cpsCount",
                        ),
                    )
                    // Heartbeats have no delimiter. Drop one byte and retry the sliding window so
                    // garbage or a partial response cannot permanently misalign subsequent frames.
                    System.arraycopy(frameBuf, 1, frameBuf, 0, width - 1)
                    filled = width - 1
                    continue
                }
                filled = 0
                heartbeats++
                lastCps = cpsCount
                val st = stamper.stamp(1, now, wall).single()
                emit(
                    DetectorEvent.Reading(
                        elapsedMs = st.elapsedMs,
                        wallMs = st.wallMs,
                        cps = cpsCount.toDouble(),
                        counts = cpsCount,
                        intervalMs = GqGmcProtocol.NOMINAL_INTERVAL_MS,
                        deviceFiltered = false,
                    ),
                )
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

    private fun firmwareInfo(): FirmwareInfo {
        val id = identity!!
        return FirmwareInfo(
            components = id.firmware,
            details = listOfNotNull(
                versionInfo?.let { DiagnosticEntry(DiagnosticKeys.HW_PRODUCT_NAME, "Version string", it.raw) },
            ),
            updatePath = FirmwareUpdatePath.Unknown,
        )
    }

    private fun diagnostics(): DetectorDiagnostics {
        val id = identity!!
        val ver = versionInfo
        return DetectorDiagnostics(
            identity = id,
            sections = listOf(
                DiagnosticSection(
                    DiagnosticSectionId.IDENTITY,
                    listOf(
                        DiagnosticEntry(DiagnosticKeys.VENDOR, "Vendor", id.vendor),
                        DiagnosticEntry(DiagnosticKeys.MODEL, "Model", id.model),
                        DiagnosticEntry(DiagnosticKeys.SERIAL, "Serial", id.serial, sensitive = true),
                        DiagnosticEntry(DiagnosticKeys.DRIVER, "Driver", driverId),
                    ),
                ),
                DiagnosticSection(
                    DiagnosticSectionId.FIRMWARE,
                    listOf(
                        DiagnosticEntry(DiagnosticKeys.FW_APPLICATION, "Firmware", id.applicationFirmware?.version ?: "unknown"),
                    ),
                ),
                DiagnosticSection(
                    DiagnosticSectionId.HARDWARE,
                    listOfNotNull(
                        ver?.let { DiagnosticEntry(DiagnosticKeys.HW_SENSOR, "Tube", it.tubeLabel) },
                        ver?.let {
                            DiagnosticEntry(
                                DiagnosticKeys.HW_SENSITIVITY,
                                "Conversion (default)",
                                "%.1f".format(Locale.ROOT, it.cpsPerMicroSvH * 60.0),
                                unit = "CPM per µSv/h",
                            )
                        },
                    ),
                ),
                DiagnosticSection(
                    DiagnosticSectionId.LIVE,
                    listOfNotNull(
                        lastCps?.let { DiagnosticEntry("live.cps", "Heartbeat CPS", "$it", unit = "cps") },
                        lastCpm?.let { DiagnosticEntry("live.cpm", "Initial CPM", "$it", unit = "CPM") },
                        lastVoltage?.let { DiagnosticEntry("live.battery_voltage", "Battery voltage", "%.2f".format(Locale.ROOT, it), unit = "V") },
                    ),
                ),
                DiagnosticSection(
                    DiagnosticSectionId.LINK,
                    listOfNotNull(
                        DiagnosticEntry("link.baud", "Baud rate", "$activeBaud"),
                        ver?.let { DiagnosticEntry("link.protocol", "Protocol", it.variant.name) },
                        DiagnosticEntry("link.heartbeats", "Heartbeats", "$heartbeats"),
                        DiagnosticEntry("link.discarded", "Discarded frames", "$discardedFrames"),
                    ),
                ),
            ),
            firmware = firmwareInfo(),
            registers = null,
            configurationText = null,
            collectedAtWallMs = env.clock.wallMs(),
        )
    }
}

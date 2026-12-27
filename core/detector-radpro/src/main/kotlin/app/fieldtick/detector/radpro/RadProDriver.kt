package app.fieldtick.detector.radpro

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
import app.fieldtick.detector.LinkDiagnosticKind
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.Parity
import app.fieldtick.detector.ReadingStamper
import app.fieldtick.detector.SerialPortConfigurable
import app.fieldtick.detector.TransportEvent
import app.fieldtick.detector.UsbId
import app.fieldtick.detector.UsbMatcher
import app.fieldtick.detector.framing.FramerOutput
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

/**
 * Rad Pro custom firmware driver over USB serial (115200 8N1 CRLF).
 *
 * Supported hardware running Rad Pro includes FNIRSI GC-01/GC-03, Bosean FS-600/1000/5000,
 * FS2011, GQ GMC-800, and UNI-T UT334A. Safe read-only probe `GET deviceId\r\n` runs first.
 * Generic/ambiguous USB bridges (CH340, CP210x) and STM32 DFU (`0483:DF11`) are never auto-claimed.
 */
class RadProDriver : DetectorDriver {
    override val id = ID
    override val displayName = "Rad Pro"
    override val vendor = VENDOR

    override val links: List<LinkProfile> = listOf(USB_SERIAL_PROFILE)

    /**
     * Auto-matches only explicit STM32 CDC endpoints whose USB product string identifies Rad Pro
     * hardware — never generic STM32 CDC, STM32 DFU (`0483:DF11`), CH340, or CP210x.
     */
    override val usbMatcher = UsbMatcher(
        ids = listOf(STM32_CDC_ID),
        productPattern = Regex("Rad ?Pro|FS2011|FS-?(600|1000|5000)|GC-0[13]|JT-RAD01|GMC-800|UT334", RegexOption.IGNORE_CASE),
    )

    override fun create(transport: DetectorTransport, env: DriverEnvironment): DetectorConnection =
        RadProConnection(transport, env, ::storageKey)

    companion object {
        const val ID = "radpro"
        const val VENDOR = "Rad Pro"
        val STM32_CDC_ID = UsbId(vid = 0x0483, pid = 0x5740, interfaceClass = UsbId.CLASS_CDC_COMM)
        val USB_SERIAL_PROFILE = LinkProfile.UsbSerial(
            name = "Rad Pro USB serial",
            ids = listOf(STM32_CDC_ID),
            baud = RadProProtocol.BAUD,
            dataBits = 8,
            parity = Parity.NONE,
            stopBits = 1,
            openDelayMs = RadProProtocol.OPEN_DELAY_MS,
            flushOnOpen = true,
        )
        const val COMMAND_TIMEOUT_MS = 2_000L
        const val MAX_CONSECUTIVE_FAILURES = 3
    }
}

class RadProConnection(
    private val transport: DetectorTransport,
    env: DriverEnvironment,
    private val storageKey: (String) -> String,
    private val pollMs: Long = RadProProtocol.NOMINAL_INTERVAL_MS,
) : BaseDetectorConnection(RadProDriver.ID, env) {

    private val framer = RadProProtocol.newFramer()
    // Stale lines are drained before every command, so dropping the oldest of a flood of unsolicited output is harmless.
    private val lines = Channel<String>(256, BufferOverflow.DROP_OLDEST)
    private val cmdLock = Mutex()
    private val stamper = ReadingStamper(pollMs)

    @Volatile private var sensitivityCpmPerMicroSvH: Double = RadProProtocol.DEFAULT_SENSITIVITY_CPM_PER_USVH
    @Volatile private var sensitivityFromDevice: Boolean = false
    @Volatile private var tubeType: String? = null
    @Volatile private var lastRateCpm: Double? = null
    @Volatile private var lastBatteryVoltage: Double? = null
    @Volatile private var lastPulseCount: Long? = null
    @Volatile private var lastPulseElapsedMs: Long? = null
    @Volatile private var polls = 0
    @Volatile private var errors = 0
    @Volatile private var discardedBytes = 0
    @Volatile private var deviceIdInfo: RadProProtocol.DeviceId? = null

    init {
        transport.setInboundHandler { packet ->
            if (packet.channel !is LinkChannel.Stream) return@setInboundHandler
            for (out in framer.feed(packet.bytes)) when (out) {
                is FramerOutput.Frame -> lines.trySend(String(out.bytes, Charsets.US_ASCII))
                is FramerOutput.Discarded -> discardedBytes += out.bytes.size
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
        lines.close(DetectorLinkLostException(reason))
    }

    override suspend fun onClose() {
        lines.close()
    }

    private suspend fun drainStaleLines() {
        while (lines.tryReceive().isSuccess) {
            // discard stale lines before issuing a new GET command
        }
    }

    /** A reply was waited out: it may still arrive and must not be read as the next command's answer. */
    @Volatile private var replyOutstanding = false

    /**
     * Replies carry no command echo, so a late one would be taken for the next command's answer (a pulse count read as a
     * tube rate: a count-rate spike). Waits until the line has been quiet for [QUIET_MS] (at most [QUIET_MAX_MS]).
     */
    private suspend fun quiesce() {
        val until = env.clock.elapsedMs() + QUIET_MAX_MS
        while (env.clock.elapsedMs() < until) {
            val r = withTimeoutOrNull(QUIET_MS) { lines.receiveCatching() } ?: break
            if (r.isClosed) break
            discardedBytes += r.getOrNull()?.length ?: 0
        }
        replyOutstanding = false
    }

    private suspend fun query(command: String, timeoutMs: Long = RadProDriver.COMMAND_TIMEOUT_MS): RadProProtocol.Response =
        cmdLock.withLock {
            checkUsable()
            if (replyOutstanding) quiesce()
            drainStaleLines()
            (transport as? SerialPortConfigurable)?.flushInput()
            transport.write(RadProProtocol.encodeCommand(command), LinkChannel.Stream)
            val deadline = env.clock.elapsedMs() + timeoutMs
            while (true) {
                val remaining = (deadline - env.clock.elapsedMs()).coerceAtLeast(1L)
                val line = try {
                    withTimeoutOrNull(remaining) { lines.receive() }
                } catch (e: ClosedReceiveChannelException) {
                    checkUsable()
                    throw DetectorLinkLostException("Rad Pro stream closed")
                } ?: run {
                    replyOutstanding = true
                    throw DetectorTimeoutException("Rad Pro: timeout waiting for $command")
                }
                val parsed = RadProProtocol.parseResponse(line)
                if (parsed is RadProProtocol.Response.Invalid) {
                    // Skip asynchronous noise/garbage lines until a valid OK/ERROR arrives or timeout.
                    discardedBytes += line.length
                    continue
                }
                return@withLock parsed
            }
            @Suppress("UNREACHABLE_CODE")
            error("unreachable")
        }

    override suspend fun doHandshake(): HandshakeResult {
        // Safe read-only probe first (harmless to GQ GMC and other devices sharing a serial bridge).
        val idResp = query(RadProProtocol.CMD_DEVICE_ID)
        val okId = when (idResp) {
            is RadProProtocol.Response.Ok -> idResp.value
            RadProProtocol.Response.Error -> throw DetectorProtocolException("Rad Pro: deviceId returned ERROR")
            is RadProProtocol.Response.Invalid -> throw DetectorProtocolException("Rad Pro: invalid deviceId response")
        }
        val devId = RadProProtocol.parseDeviceId(okId)
            ?: throw DetectorProtocolException("Rad Pro: unexpected deviceId '$okId'")
        deviceIdInfo = devId

        val sensResp = runCatching { query(RadProProtocol.CMD_TUBE_SENSITIVITY) }.getOrNull()
        val parsedSens = (sensResp as? RadProProtocol.Response.Ok)
            ?.let { RadProProtocol.parseNonNegativeDouble(it.value) }
            ?.takeIf { it > 0.0 }
        if (parsedSens != null) {
            sensitivityCpmPerMicroSvH = parsedSens
            sensitivityFromDevice = true
        } else {
            sensitivityCpmPerMicroSvH = RadProProtocol.DEFAULT_SENSITIVITY_CPM_PER_USVH
            sensitivityFromDevice = false
            env.log("Rad Pro: tubeSensitivity unavailable, using default $sensitivityCpmPerMicroSvH cpm/µSv/h")
        }

        tubeType = (runCatching { query(RadProProtocol.CMD_TUBE_TYPE) }.getOrNull() as? RadProProtocol.Response.Ok)
            ?.value?.takeIf { it.isNotBlank() }

        lastBatteryVoltage = (runCatching { query(RadProProtocol.CMD_BATTERY_VOLTAGE) }.getOrNull() as? RadProProtocol.Response.Ok)
            ?.let { RadProProtocol.parseNonNegativeDouble(it.value) }

        val initialPulses = (runCatching { query(RadProProtocol.CMD_TUBE_PULSE_COUNT) }.getOrNull() as? RadProProtocol.Response.Ok)
            ?.let { RadProProtocol.parseU32(it.value) }
        if (initialPulses != null) {
            lastPulseCount = initialPulses
            lastPulseElapsedMs = env.clock.elapsedMs()
        }

        val identity = DetectorIdentity(
            driverId = driverId,
            vendor = RadProDriver.VENDOR,
            model = devId.hardwareId,
            serial = devId.deviceId,
            firmware = listOf(FirmwareComponent(DetectorIdentity.FW_APPLICATION, devId.softwareId)),
            storageKey = storageKey(devId.deviceId),
            extra = buildMap {
                put("radpro.hardware_id", devId.hardwareId)
                tubeType?.let { put("radpro.tube_type", it) }
            },
        )
        val caps = Capabilities(
            supported = setOf(
                Capability.LIVE_COUNT_RATE,
                Capability.INTERVAL_COUNTS,
                Capability.DIAGNOSTICS,
                Capability.FIRMWARE_INFO,
            ),
            nominalReadingIntervalMs = pollMs,
        )
        val profile = DetectorProfile(
            cpsPerMicroSvH = sensitivityCpmPerMicroSvH / 60.0,
            sensor = tubeType ?: "GM tube (Rad Pro)",
            source = if (sensitivityFromDevice) {
                "Rad Pro tubeSensitivity: ${"%.3f".format(Locale.ROOT, sensitivityCpmPerMicroSvH)} CPM per µSv/h; dose rate derived as tubeRate / tubeSensitivity"
            } else {
                "Default ${"%.1f".format(Locale.ROOT, sensitivityCpmPerMicroSvH)} CPM per µSv/h (tubeSensitivity unavailable)"
            },
        )
        return HandshakeResult(identity, caps, profile)
    }

    override fun events(): Flow<DetectorEvent> = flow {
        var consecutiveFailures = 0
        var batteryTick = 0
        while (true) {
            checkUsable()
            val started = env.clock.elapsedMs()
            try {
                val rateResp = query(RadProProtocol.CMD_TUBE_RATE)
                val now = env.clock.elapsedMs()
                val wall = env.clock.wallMs()
                if (rateResp !is RadProProtocol.Response.Ok) {
                    errors++
                    consecutiveFailures++
                    emit(DetectorEvent.LinkDiagnostic(now, wall, LinkDiagnosticKind.POLL_FAILED, "Rad Pro: tubeRate returned $rateResp"))
                    if (consecutiveFailures >= RadProDriver.MAX_CONSECUTIVE_FAILURES) {
                        throw DetectorProtocolException("Rad Pro: tubeRate failed $consecutiveFailures times in a row")
                    }
                } else {
                    val rateCpm = RadProProtocol.parseNonNegativeDouble(rateResp.value)
                    if (rateCpm == null) {
                        errors++
                        consecutiveFailures++
                        emit(DetectorEvent.LinkDiagnostic(now, wall, LinkDiagnosticKind.FRAME_DISCARDED, "Rad Pro: bad tubeRate '${rateResp.value}'"))
                        if (consecutiveFailures >= RadProDriver.MAX_CONSECUTIVE_FAILURES) {
                            throw DetectorProtocolException("Rad Pro: unparseable tubeRate '${rateResp.value}'")
                        }
                    } else {
                        consecutiveFailures = 0
                        polls++
                        lastRateCpm = rateCpm

                        val pulseResp = runCatching { query(RadProProtocol.CMD_TUBE_PULSE_COUNT) }.getOrNull()
                        val currPulse = (pulseResp as? RadProProtocol.Response.Ok)?.let { RadProProtocol.parseU32(it.value) }
                        var intervalCounts: Long? = null
                        var intervalMs: Long? = null
                        if (currPulse != null) {
                            val prev = lastPulseCount
                            val prevT = lastPulseElapsedMs
                            if (prev != null && prevT != null && now > prevT) {
                                val delta = RadProProtocol.pulseDelta(prev, currPulse)
                                // A counter that restarted (device reset) would wrap to ~2^32: not a real interval.
                                if (delta <= MAX_PLAUSIBLE_CPS * (now - prevT) / 1000.0) {
                                    intervalCounts = delta
                                    intervalMs = now - prevT
                                }
                            }
                            lastPulseCount = currPulse
                            lastPulseElapsedMs = now
                        }

                        if (++batteryTick % BATTERY_POLL_EVERY == 0) {
                            lastBatteryVoltage = (runCatching { query(RadProProtocol.CMD_BATTERY_VOLTAGE) }.getOrNull() as? RadProProtocol.Response.Ok)
                                ?.let { RadProProtocol.parseNonNegativeDouble(it.value) }
                        }

                        val st = stamper.stamp(1, now, wall).single()
                        emit(
                            DetectorEvent.Reading(
                                elapsedMs = st.elapsedMs,
                                wallMs = st.wallMs,
                                cps = rateCpm / 60.0,
                                counts = intervalCounts,
                                intervalMs = intervalMs,
                                deviceFiltered = true,
                            ),
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: DetectorLinkLostException) {
                throw e
            } catch (e: DetectorTimeoutException) {
                errors++
                consecutiveFailures++
                emit(DetectorEvent.LinkDiagnostic(env.clock.elapsedMs(), env.clock.wallMs(), LinkDiagnosticKind.POLL_FAILED, "Rad Pro: ${e.message}"))
                if (consecutiveFailures >= RadProDriver.MAX_CONSECUTIVE_FAILURES) throw e
            }
            val elapsed = env.clock.elapsedMs() - started
            delay((pollMs - elapsed).coerceAtLeast(50L))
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
                deviceIdInfo?.let { DiagnosticEntry(DiagnosticKeys.HW_PRODUCT_NAME, "Hardware ID", it.hardwareId) },
            ),
            updatePath = FirmwareUpdatePath.Unknown,
        )
    }

    private fun diagnostics(): DetectorDiagnostics {
        val id = identity!!
        return DetectorDiagnostics(
            identity = id,
            sections = listOf(
                DiagnosticSection(
                    DiagnosticSectionId.IDENTITY,
                    listOf(
                        DiagnosticEntry(DiagnosticKeys.VENDOR, "Vendor", id.vendor),
                        DiagnosticEntry(DiagnosticKeys.MODEL, "Model", id.model),
                        DiagnosticEntry(DiagnosticKeys.SERIAL, "Device ID", id.serial, sensitive = true),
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
                        DiagnosticEntry(DiagnosticKeys.HW_SENSOR, "Tube", tubeType ?: "unknown"),
                        DiagnosticEntry(
                            DiagnosticKeys.HW_SENSITIVITY,
                            "Tube sensitivity",
                            "%.3f".format(Locale.ROOT, sensitivityCpmPerMicroSvH),
                            unit = "CPM per µSv/h",
                            note = if (sensitivityFromDevice) "from device" else "default fallback",
                        ),
                    ),
                ),
                DiagnosticSection(
                    DiagnosticSectionId.LIVE,
                    listOfNotNull(
                        lastRateCpm?.let { DiagnosticEntry("live.tube_rate", "Tube rate", "%.3f".format(Locale.ROOT, it), unit = "CPM") },
                        lastPulseCount?.let { DiagnosticEntry("live.pulse_count", "Pulse count", "$it") },
                        lastBatteryVoltage?.let { DiagnosticEntry("live.battery_voltage", "Battery voltage", "%.3f".format(Locale.ROOT, it), unit = "V") },
                    ),
                ),
                DiagnosticSection(
                    DiagnosticSectionId.LINK,
                    listOf(
                        DiagnosticEntry("link.baud", "Baud rate", "${RadProProtocol.BAUD}"),
                        DiagnosticEntry("link.polls", "Polls", "$polls"),
                        DiagnosticEntry("link.errors", "Errors", "$errors"),
                        DiagnosticEntry("link.discarded", "Discarded bytes", "$discardedBytes"),
                    ),
                ),
            ),
            firmware = firmwareInfo(),
            registers = null,
            configurationText = null,
            collectedAtWallMs = env.clock.wallMs(),
        )
    }

    private companion object {
        const val BATTERY_POLL_EVERY = 10
        const val MAX_PLAUSIBLE_CPS = 1_000_000.0
        /** After a timed-out command: quiet time that ends the wait for its late reply … */
        const val QUIET_MS = 300L
        /** … and the longest such wait (a device that keeps talking). */
        const val QUIET_MAX_MS = 1_500L
    }
}

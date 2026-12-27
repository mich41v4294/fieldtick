package app.fieldtick.detector.linegeiger

import app.fieldtick.detector.AdvertisementMatcher
import app.fieldtick.detector.BaseDetectorConnection
import app.fieldtick.detector.Capabilities
import app.fieldtick.detector.Capability
import app.fieldtick.detector.Channel as LinkChannel
import app.fieldtick.detector.DetectorCommand
import app.fieldtick.detector.DetectorConnection
import app.fieldtick.detector.DetectorDiagnostics
import app.fieldtick.detector.DetectorException
import app.fieldtick.detector.DetectorDriver
import app.fieldtick.detector.DetectorEvent
import app.fieldtick.detector.DetectorIdentity
import app.fieldtick.detector.DetectorLinkLostException
import app.fieldtick.detector.DetectorProfile
import app.fieldtick.detector.DetectorStateException
import app.fieldtick.detector.DetectorTransport
import app.fieldtick.detector.DeviceSettingsSnapshot
import app.fieldtick.detector.DiagnosticEntry
import app.fieldtick.detector.DiagnosticKeys
import app.fieldtick.detector.DiagnosticSection
import app.fieldtick.detector.DiagnosticSectionId
import app.fieldtick.detector.DriverEnvironment
import app.fieldtick.detector.FirmwareComponent
import app.fieldtick.detector.HandshakeResult
import app.fieldtick.detector.LinkDiagnosticKind
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.NordicUart
import app.fieldtick.detector.NsdMatcher
import app.fieldtick.detector.ReadingStamper
import app.fieldtick.detector.SppMatcher
import app.fieldtick.detector.TransportEvent
import app.fieldtick.detector.UsbMatcher
import app.fieldtick.detector.framing.DelimiterFramer
import app.fieldtick.detector.framing.FramerOutput
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Configurable generic text-line Geiger counter driver supporting Classic BT SPP, USB serial,
 * BLE Nordic UART (`6E400001`), and BLE HM-10 (`FFE0`/`FFE1`).
 *
 * Security / discovery contract:
 * - **Never auto-claims unknown devices.** All matchers ([matcher], [usbMatcher], [sppMatcher],
 *   [nsdMatcher]) are `NONE`; the user explicitly selects this driver and preset/regex.
 */
class LineGeigerDriver(
    val config: LineGeigerConfig = LineGeigerConfig.DEFAULT,
    val configId: String? = null,
    val configDisplayName: String? = null,
) : DetectorDriver {
    override val id: String = ID
    override val displayName: String = configDisplayName?.takeIf { it.isNotBlank() } ?: "Text-line Geiger"
    override val vendor: String = VENDOR

    override val links: List<LinkProfile> = listOf(
        LinkProfile.BtSpp(
            name = "Bluetooth SPP",
            namePattern = null,
            uuid = LinkProfile.BtSpp.SPP_UUID,
            insecureFallback = true,
        ),
        LinkProfile.UsbSerial(
            name = "USB Serial",
            ids = emptyList(),
            baud = config.baudRate.coerceAtLeast(1),
        ),
        LinkProfile.BleGatt(
            NordicUart.profile(name = "BLE Nordic UART (NUS)"),
        ),
        LinkProfile.BleGatt(
            Hm10Uart.profile(name = "BLE HM-10 (FFE0/FFE1)"),
        ),
    )

    // Never auto-claim unknown devices on any transport.
    override val matcher: AdvertisementMatcher = AdvertisementMatcher.NONE
    override val usbMatcher: UsbMatcher = UsbMatcher.NONE
    override val sppMatcher: SppMatcher = SppMatcher.NONE
    override val nsdMatcher: NsdMatcher = NsdMatcher.NONE

    override fun create(transport: DetectorTransport, env: DriverEnvironment): DetectorConnection =
        LineGeigerConnection(transport, env, config, configId, configDisplayName, ::storageKey)

    companion object {
        const val ID = "line-geiger"
        const val VENDOR = "Generic"
        const val MAX_LINE_BYTES = 1_024
    }
}

class LineGeigerConnection(
    private val transport: DetectorTransport,
    env: DriverEnvironment,
    private val config: LineGeigerConfig,
    private val configId: String?,
    private val configDisplayName: String?,
    private val storageKey: (String) -> String,
) : BaseDetectorConnection(LineGeigerDriver.ID, env) {

    private sealed interface Item {
        class Ok(val reading: LineReading) : Item
        class Ignored(val reason: String) : Item
        class Bad(val reason: String) : Item
    }

    private val parser = LineGeigerParser(config)
    private val framer = DelimiterFramer(delimiter = '\n'.code.toByte(), maxLength = LineGeigerDriver.MAX_LINE_BYTES, stripCr = true)
    private val items = Channel<Item>(512, BufferOverflow.DROP_OLDEST)
    private val stamper = ReadingStamper(config.nominalIntervalMs.coerceAtLeast(100L))

    @Volatile private var acceptedLines = 0
    @Volatile private var ignoredLines = 0
    @Volatile private var rejectedLines = 0
    @Volatile private var discardedBytes = 0
    @Volatile private var lastReading: LineReading? = null

    init {
        transport.setInboundHandler { packet ->
            val allowedChannel = when (val link = transport.link) {
                is LinkProfile.BleGatt -> packet.characteristic == link.gatt.inboundCharacteristics.firstOrNull()?.uuid
                else -> packet.channel is LinkChannel.Stream
            }
            if (!allowedChannel) return@setInboundHandler

            for (out in framer.feed(packet.bytes)) {
                when (out) {
                    is FramerOutput.Frame -> {
                        val line = String(out.bytes, Charsets.UTF_8)
                        when (val parsed = parser.parse(line)) {
                            is ParsedLine.Reading -> {
                                acceptedLines++
                                lastReading = parsed.value
                                items.trySend(Item.Ok(parsed.value))
                            }
                            is ParsedLine.Ignored -> {
                                ignoredLines++
                                items.trySend(Item.Ignored(parsed.reason))
                            }
                            is ParsedLine.Invalid -> {
                                rejectedLines++
                                items.trySend(Item.Bad(parsed.reason))
                            }
                        }
                    }
                    is FramerOutput.Discarded -> {
                        discardedBytes += out.bytes.size
                        items.trySend(Item.Bad(out.reason))
                    }
                }
            }
        }
        transport.setLinkListener { event ->
            when (event) {
                is TransportEvent.Disconnected -> abort("link lost: ${event.reason}")
                is TransportEvent.Detached -> abort("detached: ${event.reason}")
                is TransportEvent.PermissionLost -> abort("permission lost: ${event.reason}")
                is TransportEvent.BlockedWhileLocked -> abort("blocked while locked: ${event.reason}")
                is TransportEvent.MtuChanged -> Unit
            }
        }
    }

    override fun onAbort(reason: String) {
        items.close(DetectorLinkLostException(reason))
    }

    override suspend fun onClose() {
        items.close()
    }

    override suspend fun doHandshake(): HandshakeResult {
        val issues = config.validate()
        if (issues.isNotEmpty()) {
            throw DetectorStateException("Invalid line-geiger config: ${issues.joinToString("; ")}")
        }

        val initCmd = config.initCommand?.takeIf { it.isNotEmpty() }
        if (initCmd != null) {
            val bytes = LineGeigerConfig.decodeEscapes(initCmd).toByteArray(Charsets.UTF_8)
            transport.write(bytes, transport.link.defaultWriteChannel)
        }

        val peerId = transport.peerAddress?.takeIf { it.isNotBlank() }
            ?: configId?.takeIf { it.isNotBlank() }
            ?: config.preset.id
        val serial = peerId.replace(Regex("[^A-Za-z0-9:_-]"), "_")
        val model = configDisplayName?.takeIf { it.isNotBlank() }
            ?: transport.peerName?.takeIf { it.isNotBlank() }
            ?: config.preset.displayName

        val supported = buildSet {
            add(Capability.LIVE_COUNT_RATE)
            if (config.providesDoseRate) add(Capability.DOSE_RATE)
            if (config.preset == LineGeigerPreset.POCKET_GEIGER || config.preset == LineGeigerPreset.BGEIGIE) {
                add(Capability.INTERVAL_COUNTS)
            }
            add(Capability.DIAGNOSTICS)
        }

        val identity = DetectorIdentity(
            driverId = driverId,
            vendor = LineGeigerDriver.VENDOR,
            model = model,
            serial = serial,
            firmware = listOf(FirmwareComponent(DetectorIdentity.FW_APPLICATION, "unknown")),
            storageKey = storageKey(serial),
            extra = buildMap {
                put("preset", config.preset.id)
                put("tube", config.tube.id)
                put("link", transport.link.name)
                configId?.let { put("config.id", it) }
            },
        )
        val caps = Capabilities(
            supported = supported,
            nominalReadingIntervalMs = config.nominalIntervalMs.coerceAtLeast(100L),
        )
        val profile = DetectorProfile(
            cpsPerMicroSvH = config.effectiveCpsPerMicroSvH,
            sensor = if (config.tube == GeigerTube.CUSTOM) "Custom tube" else config.tube.label,
            source = config.tube.source,
        )
        return HandshakeResult(identity, caps, profile)
    }

    override fun events(): Flow<DetectorEvent> = flow {
        val pollCmd = config.pollCommand?.takeIf { it.isNotEmpty() }
            ?.let { LineGeigerConfig.decodeEscapes(it).toByteArray(Charsets.UTF_8) }
        val pollPeriodMs = config.pollIntervalMs.coerceAtLeast(LineGeigerConfig.MIN_POLL_INTERVAL_MS)

        coroutineScope {
            val poller = if (pollCmd != null && transport.link !is LinkProfile.AudioInput) {
                launch {
                    while (isActive) {
                        try {
                            transport.write(pollCmd, transport.link.defaultWriteChannel)
                        } catch (e: DetectorLinkLostException) {
                            abort(e.message ?: "poll write failed")
                            return@launch
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: DetectorException) {
                            // A write that failed while the link stayed up: the next poll tries again.
                            env.log("line-geiger: poll write failed: ${e.message}")
                        }
                        delay(pollPeriodMs)
                    }
                }
            } else null

            try {
                while (true) {
                    checkUsable()
                    val item = try {
                        items.receive()
                    } catch (_: ClosedReceiveChannelException) {
                        checkUsable()
                        throw DetectorLinkLostException("closed")
                    }
                    val now = env.clock.elapsedMs()
                    val wall = env.clock.wallMs()
                    when (item) {
                        is Item.Bad -> emit(
                            DetectorEvent.LinkDiagnostic(
                                now, wall, LinkDiagnosticKind.FRAME_DISCARDED,
                                "line-geiger: ${item.reason}",
                            ),
                        )
                        is Item.Ignored -> emit(
                            DetectorEvent.LinkDiagnostic(
                                now, wall, LinkDiagnosticKind.INFO,
                                "line-geiger: ${item.reason}",
                            ),
                        )
                        is Item.Ok -> {
                            val r = item.reading
                            val cps = r.effectiveCps ?: r.doseRateMicroSvH?.times(config.effectiveCpsPerMicroSvH) ?: continue
                            val st = stamper.stamp(1, now, wall).single()
                            val dose = if (config.providesDoseRate) r.doseRateMicroSvH else null
                            val hasIntervalCounts = r.counts != null && r.intervalMs != null &&
                                (config.preset == LineGeigerPreset.POCKET_GEIGER || config.preset == LineGeigerPreset.BGEIGIE)
                            emit(
                                DetectorEvent.Reading(
                                    elapsedMs = st.elapsedMs,
                                    wallMs = st.wallMs,
                                    cps = cps,
                                    doseRateMicroSvH = dose,
                                    counts = if (hasIntervalCounts) r.counts else null,
                                    intervalMs = if (hasIntervalCounts) r.intervalMs else null,
                                    deviceFiltered = config.preset == LineGeigerPreset.BGEIGIE,
                                ),
                            )
                        }
                    }
                }
            } finally {
                poller?.cancel()
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    override suspend fun <R> perform(command: DetectorCommand<R>): R = when (command) {
        is DetectorCommand.ReadDiagnostics -> diagnostics() as R
        DetectorCommand.ReadSettingsSnapshot -> DeviceSettingsSnapshot(identity!!, env.clock.wallMs(), emptyMap()) as R
        else -> throw IllegalStateException("${command.name} reached perform() without capability")
    }

    private fun diagnostics(): DetectorDiagnostics {
        val id = identity!!
        val r = lastReading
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
                    DiagnosticSectionId.HARDWARE,
                    listOf(
                        DiagnosticEntry(DiagnosticKeys.HW_SENSOR, "Tube", config.tube.label),
                        DiagnosticEntry(
                            DiagnosticKeys.HW_SENSITIVITY,
                            "Conversion",
                            String.format(Locale.ROOT, "%.3f", config.effectiveCpmPerMicroSvH),
                            unit = "CPM per µSv/h",
                            note = config.tube.source,
                        ),
                    ),
                ),
                DiagnosticSection(
                    DiagnosticSectionId.LIVE,
                    buildList {
                        r?.effectiveCps?.let {
                            add(DiagnosticEntry("live.cps", "CPS", String.format(Locale.ROOT, "%.2f", it)))
                        }
                        r?.cpm?.let {
                            add(DiagnosticEntry("live.cpm", "CPM", String.format(Locale.ROOT, "%.1f", it)))
                        }
                        r?.doseRateMicroSvH?.let {
                            add(DiagnosticEntry("live.usvh", "Dose rate", String.format(Locale.ROOT, "%.4f", it), unit = "µSv/h"))
                        }
                        r?.batteryVolts?.let {
                            add(DiagnosticEntry("live.vbat", "Battery voltage", String.format(Locale.ROOT, "%.3f", it), unit = "V"))
                        }
                        r?.backgroundMicroSvH?.let {
                            add(DiagnosticEntry("live.bg", "Device background", String.format(Locale.ROOT, "%.4f", it), unit = "µSv/h"))
                        }
                        r?.deviceLabel?.let {
                            add(DiagnosticEntry("live.device", "Device label", it))
                        }
                    },
                ),
                DiagnosticSection(
                    DiagnosticSectionId.LINK,
                    listOf(
                        DiagnosticEntry("link.type", "Link", transport.link.name),
                        DiagnosticEntry("link.preset", "Preset", config.preset.id),
                        DiagnosticEntry("link.accepted", "Lines accepted", "$acceptedLines"),
                        DiagnosticEntry("link.ignored", "Lines ignored", "$ignoredLines"),
                        DiagnosticEntry("link.rejected", "Lines rejected", "$rejectedLines"),
                        DiagnosticEntry("link.discarded", "Discarded bytes", "$discardedBytes"),
                    ),
                ),
            ),
            firmware = null,
            registers = null,
            configurationText = config.encodeConfigJson(),
            collectedAtWallMs = env.clock.wallMs(),
        )
    }
}

package app.fieldtick.detector.shproto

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
import app.fieldtick.detector.DetectorSpectrum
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
import app.fieldtick.detector.ReadingStamper
import app.fieldtick.detector.SpectrumInfo
import app.fieldtick.detector.TransportEvent
import app.fieldtick.detector.UsbId
import app.fieldtick.detector.UsbMatcher
import app.fieldtick.detector.framing.FramerOutput
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * KB Radar Atom Spectra / Atom-Nano / GS-MAX USB serial driver speaking binary `shproto`.
 *
 * Uses safe text commands (`-sta`, `-sto`, `-rst`, `-inf`) inside `CMD_TEXT` (`0x03`). Bootloader
 * mode (`0xF3`) is never transmitted.
 *
 * **Non-auto-claim:** Atom Spectra uses a generic FTDI FT232R bridge (`0403:6001`), which is in
 * [UsbId.AMBIGUOUS_USB_IDS]; [usbMatcher] is [UsbMatcher.NONE] so FieldTick never auto-claims it.
 */
class ShprotoDriver : DetectorDriver {
    override val id = ID
    override val displayName = "Atom Spectra (shproto)"
    override val vendor = VENDOR

    override val links: List<LinkProfile> = listOf(
        LinkProfile.UsbSerial(
            name = "Atom Spectra / Atom-Nano / GS-MAX (shproto USB)",
            ids = listOf(UsbId(ShprotoProtocol.USB_VID_FTDI, ShprotoProtocol.USB_PID_FT232R, UsbId.CLASS_VENDOR)),
            baud = ShprotoProtocol.DEFAULT_BAUD,
            openDelayMs = 100,
            flushOnOpen = true,
        )
    )

    // FTDI FT232R (0403:6001) is ambiguous and must never be auto-claimed.
    override val usbMatcher: UsbMatcher = UsbMatcher.NONE

    /** Developer-mode only until verified on physical Atom Spectra / Atom-Nano / GS-MAX hardware. */
    override val experimental: Boolean = true

    override fun create(transport: DetectorTransport, env: DriverEnvironment): DetectorConnection =
        ShprotoConnection(transport, env, ::storageKey)

    companion object {
        const val ID = "shproto"
        const val VENDOR = "KB Radar"
    }
}

class ShprotoConnection(
    private val transport: DetectorTransport,
    env: DriverEnvironment,
    private val storageKey: (String) -> String,
) : BaseDetectorConnection(ShprotoDriver.ID, env) {

    private sealed interface InboundItem {
        class Stat(val stat: ShprotoProtocol.StatPacket) : InboundItem
        class Bad(val reason: String) : InboundItem
    }

    private val framer = ShprotoProtocol.newFramer()
    private val data = Channel<InboundItem>(Channel.UNLIMITED)
    private val textReplies = Channel<String>(Channel.UNLIMITED)
    private val linkLock = Mutex()
    private val stamper = ReadingStamper(NOMINAL_INTERVAL_MS)
    private val histLock = Any()

    // Dynamic histogram assembly buffer; channel count is inferred from chunks received.
    private val activeHistogram = LongArray(ShprotoProtocol.MAX_CHANNELS)
    private var activeMaxChannel = 0
    private var completedHistogram: LongArray? = null
    private var inferredChannels = DEFAULT_CHANNELS
    private var firstSweepReady = CompletableDeferred<Unit>()

    private var info = ShprotoProtocol.DeviceInfo()
    private var hasTemperature = false
    @Volatile private var lastStat: ShprotoProtocol.StatPacket? = null
    @Volatile private var histogramChunks = 0
    @Volatile private var completedSpectra = 0
    @Volatile private var pulseFrames = 0
    @Volatile private var statFrames = 0
    @Volatile private var malformedFrames = 0
    @Volatile private var discardedBytes = 0

    init {
        transport.setInboundHandler { p ->
            if (p.channel !is LinkChannel.Stream) return@setInboundHandler
            for (out in framer.feed(p.bytes)) when (out) {
                is FramerOutput.Frame -> handleFrame(out.bytes)
                is FramerOutput.Discarded -> {
                    discardedBytes += out.bytes.size
                    data.trySend(InboundItem.Bad(out.reason))
                }
            }
        }
        transport.setLinkListener { event ->
            when (event) {
                is TransportEvent.Disconnected -> abort("link lost: ${event.reason}")
                is TransportEvent.Detached -> abort("device detached: ${event.reason}")
                is TransportEvent.PermissionLost -> abort("permission lost: ${event.reason}")
                is TransportEvent.BlockedWhileLocked -> abort(event.reason)
                is TransportEvent.MtuChanged -> Unit
            }
        }
    }

    private fun handleFrame(raw: ByteArray) {
        val frame = ShprotoProtocol.decodeFrame(raw) ?: run {
            malformedFrames++
            data.trySend(InboundItem.Bad("empty shproto frame"))
            return
        }
        when (frame.cmd) {
            ShprotoProtocol.CMD_HISTOGRAM -> {
                val chunk = ShprotoProtocol.parseHistogramChunk(frame.payload)
                if (chunk == null) {
                    malformedFrames++
                    data.trySend(InboundItem.Bad("malformed histogram chunk (${frame.payload.size} B)"))
                } else {
                    histogramChunks++
                    applyHistogramChunk(chunk)
                }
            }
            ShprotoProtocol.CMD_PULSE -> {
                // Oscilloscope / pulse waveform packets are ignored for live spectroscopy.
                pulseFrames++
            }
            ShprotoProtocol.CMD_TEXT -> {
                val text = ShprotoProtocol.decodeTextPayload(frame.payload)
                if (text.isNotEmpty()) textReplies.trySend(text)
            }
            ShprotoProtocol.CMD_STAT -> {
                val stat = ShprotoProtocol.parseStat(frame.payload)
                if (stat == null) {
                    malformedFrames++
                    data.trySend(InboundItem.Bad("malformed stat packet (${frame.payload.size} B)"))
                } else {
                    statFrames++
                    lastStat = stat
                    data.trySend(InboundItem.Stat(stat))
                }
            }
            else -> {
                malformedFrames++
                data.trySend(InboundItem.Bad("unexpected shproto mode 0x%02X".format(frame.cmd)))
            }
        }
    }

    private fun applyHistogramChunk(chunk: ShprotoProtocol.HistogramChunk) {
        synchronized(histLock) {
            if (chunk.offset == 0 && activeMaxChannel > 0) {
                // Starting a new sweep: commit the previous completed sweep and infer channel count.
                val snapshot = activeHistogram.copyOf(activeMaxChannel)
                completedHistogram = snapshot
                inferredChannels = activeMaxChannel
                completedSpectra++
                firstSweepReady.complete(Unit)
                activeHistogram.fill(0L)
                activeMaxChannel = 0
            }
            val end = chunk.offset + chunk.bins.size
            for (i in chunk.bins.indices) {
                activeHistogram[chunk.offset + i] = chunk.bins[i]
            }
            if (end > activeMaxChannel) activeMaxChannel = end
            // If we have no committed sweep yet, publish progressive counts once offset 0 started.
            if (completedHistogram == null && activeMaxChannel > 0) {
                inferredChannels = activeMaxChannel
            }
        }
    }

    private fun snapshotSpectrum(): LongArray? = synchronized(histLock) {
        completedHistogram?.copyOf() ?: if (activeMaxChannel > 0) activeHistogram.copyOf(activeMaxChannel) else null
    }

    override fun onAbort(reason: String) {
        val e = DetectorLinkLostException(reason)
        firstSweepReady.completeExceptionally(e)
        data.close(e)
        textReplies.close(e)
    }

    override suspend fun onClose() {
        // Deliberately no `-sto`: closing (including a transient link drop before a reconnect)
        // leaves the detector's acquisition running, so its spectrum keeps accumulating and a
        // third-party device's state is not changed by FieldTick disconnecting.
        data.close()
        textReplies.close()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun <T> Channel<T>.receiveWithin(ms: Long): T? = select {
        onReceive { it }
        onTimeout(ms) { null }
    }

    private suspend fun sendText(cmd: String) {
        transport.write(ShprotoProtocol.encodeTextCommand(cmd), LinkChannel.Stream)
    }

    private suspend fun queryInfo(): ShprotoProtocol.DeviceInfo = linkLock.withLock {
        while (textReplies.tryReceive().isSuccess) Unit
        sendText(ShprotoProtocol.TEXT_INFO)
        val reply = try {
            textReplies.receiveWithin(REPLY_TIMEOUT_MS)
        } catch (_: ClosedReceiveChannelException) {
            throw DetectorLinkLostException("closed")
        }
        if (reply == null) {
            throw DetectorTimeoutException("shproto: no reply to -inf within $REPLY_TIMEOUT_MS ms")
        }
        ShprotoProtocol.parseInfoText(reply)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    override suspend fun doHandshake(): HandshakeResult {
        info = queryInfo()
        hasTemperature = info.primaryTemperatureC != null
        sendText(ShprotoProtocol.TEXT_START)

        // Wait briefly for at least one histogram sweep to infer actual channel count if streamed promptly.
        // Non-fatal: falls back to activeMaxChannel or DEFAULT_CHANNELS when streaming starts later.
        try {
            select<Unit> {
                firstSweepReady.onAwait { }
                onTimeout(SWEEP_PROBE_TIMEOUT_MS) { }
            }
        } catch (e: DetectorLinkLostException) {
            throw e
        }
        val channels = synchronized(histLock) {
            when {
                completedHistogram != null -> completedHistogram!!.size
                activeMaxChannel > 0 -> activeMaxChannel
                else -> DEFAULT_CHANNELS
            }
        }
        inferredChannels = channels

        val serial = transport.peerAddress ?: "shproto-usb"
        val fwVersion = info.firmwareVersion ?: "unknown"
        val identity = DetectorIdentity(
            driverId = driverId,
            vendor = ShprotoDriver.VENDOR,
            model = "Atom Spectra",
            serial = serial,
            firmware = listOf(FirmwareComponent(DetectorIdentity.FW_APPLICATION, fwVersion)),
            storageKey = storageKey(serial),
            extra = info.fields,
        )
        val caps = Capabilities(
            supported = buildSet {
                add(Capability.LIVE_COUNT_RATE)
                add(Capability.SPECTRUM)
                add(Capability.SPECTRUM_RESET)
                add(Capability.DIAGNOSTICS)
                add(Capability.FIRMWARE_INFO)
                if (hasTemperature) add(Capability.TEMPERATURE)
            },
            nominalReadingIntervalMs = NOMINAL_INTERVAL_MS,
            spectrum = SpectrumInfo(channels = channels, calibrationDegree = 1),
        )
        val profile = DetectorProfile(
            cpsPerMicroSvH = UNCALIBRATED_CPS_PER_MICRO_SV_H,
            sensor = "CsI(Tl) / NaI(Tl) scintillator",
            channels = channels,
            source = "Uncalibrated placeholder sensitivity; shproto outputs raw counts/CPS and histogram bins",
        )
        return HandshakeResult(identity, caps, profile)
    }

    override fun events(): Flow<DetectorEvent> = flow {
        // Emit initial temperature from -inf if present.
        info.primaryTemperatureC?.let { temp ->
            emit(DetectorEvent.Status(env.clock.elapsedMs(), env.clock.wallMs(), temperatureC = temp))
        }
        while (true) {
            checkUsable()
            val item = try {
                data.receiveWithin(NOMINAL_INTERVAL_MS) ?: continue
            } catch (_: ClosedReceiveChannelException) {
                checkUsable()
                throw DetectorLinkLostException("closed")
            }
            val now = env.clock.elapsedMs()
            val wall = env.clock.wallMs()
            when (item) {
                is InboundItem.Bad -> emit(
                    DetectorEvent.LinkDiagnostic(now, wall, LinkDiagnosticKind.FRAME_DISCARDED, "shproto: ${item.reason}")
                )
                is InboundItem.Stat -> {
                    val st = stamper.stamp(1, now, wall).single()
                    emit(
                        DetectorEvent.Reading(
                            st.elapsedMs,
                            st.wallMs,
                            cps = item.stat.cps.toDouble(),
                        )
                    )
                }
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    override suspend fun <R> perform(command: DetectorCommand<R>): R = when (command) {
        is DetectorCommand.ReadSpectrum -> readSpectrum() as R
        DetectorCommand.ResetSpectrum -> resetSpectrum() as R
        DetectorCommand.ReadFirmwareInfo -> firmwareInfo() as R
        is DetectorCommand.ReadDiagnostics -> diagnostics() as R
        DetectorCommand.ReadSettingsSnapshot -> DeviceSettingsSnapshot(identity!!, env.clock.wallMs(), info.fields) as R
        else -> throw IllegalStateException("${command.name} reached perform() without capability")
    }

    private fun readSpectrum(): DetectorSpectrum {
        val counts = snapshotSpectrum()
            ?: throw DetectorProtocolException("shproto: no histogram received yet")
        val durationS = lastStat?.totalTimeS ?: info.acquisitionTimeS ?: 0L
        return DetectorSpectrum(
            counts = counts,
            durationS = durationS,
            calibration = listOf(0.0, 1.0),
            accumulated = false,
        )
    }

    private suspend fun resetSpectrum() {
        linkLock.withLock {
            sendText(ShprotoProtocol.TEXT_RESET)
            synchronized(histLock) {
                activeHistogram.fill(0L)
                activeMaxChannel = 0
                completedHistogram = LongArray(inferredChannels)
            }
        }
    }

    private fun firmwareInfo() = FirmwareInfo(
        components = identity!!.firmware,
        details = info.fields.map { (k, v) -> DiagnosticEntry("info.$k", k, v) },
        updatePath = FirmwareUpdatePath.Unknown,
    )

    private fun diagnostics(): DetectorDiagnostics {
        val id = identity!!
        val st = lastStat
        return DetectorDiagnostics(
            identity = id,
            sections = listOf(
                DiagnosticSection(DiagnosticSectionId.IDENTITY, listOf(
                    DiagnosticEntry(DiagnosticKeys.VENDOR, "Vendor", id.vendor),
                    DiagnosticEntry(DiagnosticKeys.MODEL, "Model", id.model),
                    DiagnosticEntry(DiagnosticKeys.SERIAL, "Identifier", id.serial, sensitive = true),
                    DiagnosticEntry(DiagnosticKeys.DRIVER, "Driver", driverId),
                )),
                DiagnosticSection(DiagnosticSectionId.FIRMWARE, listOf(
                    DiagnosticEntry(DiagnosticKeys.FW_APPLICATION, "Firmware", id.applicationFirmware?.version ?: "unknown"),
                )),
                DiagnosticSection(DiagnosticSectionId.LIVE, listOfNotNull(
                    st?.let { DiagnosticEntry("live.cps", "CPS", "${it.cps}", unit = "cps") },
                    st?.let { DiagnosticEntry("live.total_time_s", "Acquisition time", "${it.totalTimeS}", unit = "s") },
                    st?.let { DiagnosticEntry("live.cpu_load_pct", "CPU load", "${it.cpuLoadPct}", unit = "%") },
                    st?.lostImpulses?.let { DiagnosticEntry("live.lost_impulses", "Lost impulses", "$it") },
                    st?.pulseWidth?.let { DiagnosticEntry("live.pulse_width", "Pulse width total", "$it") },
                    DiagnosticEntry("spec.channels", "Inferred channels", "$inferredChannels"),
                    info.primaryTemperatureC?.let { DiagnosticEntry(DiagnosticKeys.LIVE_TEMPERATURE, "Temperature", "$it", unit = "°C") },
                )),
                DiagnosticSection(DiagnosticSectionId.LINK, listOf(
                    DiagnosticEntry("link.histogram_chunks", "Histogram chunks", "$histogramChunks"),
                    DiagnosticEntry("link.completed_spectra", "Completed spectra", "$completedSpectra"),
                    DiagnosticEntry("link.pulse_frames", "Pulse frames (ignored)", "$pulseFrames"),
                    DiagnosticEntry("link.stat_frames", "Stat frames", "$statFrames"),
                    DiagnosticEntry("link.crc_errors", "CRC16 errors", "${framer.crcErrorCount}"),
                    DiagnosticEntry("link.dropped_frames", "Dropped frames", "${framer.droppedFrameCount}"),
                    DiagnosticEntry("link.malformed_frames", "Malformed frames", "$malformedFrames"),
                    DiagnosticEntry("link.discarded_bytes", "Discarded bytes", "$discardedBytes"),
                )),
            ),
            firmware = firmwareInfo(),
            registers = null,
            configurationText = info.rawText.ifEmpty { null },
            collectedAtWallMs = env.clock.wallMs(),
        )
    }

    companion object {
        const val NOMINAL_INTERVAL_MS = 1_000L
        const val REPLY_TIMEOUT_MS = 3_000L
        const val SWEEP_PROBE_TIMEOUT_MS = 2_500L
        const val DEFAULT_CHANNELS = 8_192
        const val UNCALIBRATED_CPS_PER_MICRO_SV_H = 100.0
    }
}

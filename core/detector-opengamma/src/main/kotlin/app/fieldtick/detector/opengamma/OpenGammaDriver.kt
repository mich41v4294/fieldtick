package app.fieldtick.detector.opengamma

import app.fieldtick.detector.BaseDetectorConnection
import app.fieldtick.detector.Capabilities
import app.fieldtick.detector.Capability
import app.fieldtick.detector.Channel as LinkChannel
import app.fieldtick.detector.DetectorCommand
import app.fieldtick.detector.bestEffort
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
import app.fieldtick.detector.NoticeKind
import app.fieldtick.detector.ReadingStamper
import app.fieldtick.detector.SpectrumInfo
import app.fieldtick.detector.TransportEvent
import app.fieldtick.detector.UsbId
import app.fieldtick.detector.UsbMatcher
import app.fieldtick.detector.framing.FramerOutput
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Open Gamma Detector (NuclearPhoenix, RP2040 / Pico 2) over USB CDC serial.
 *
 * Implements the documented case-sensitive text command protocol (`read spectrum|settings|info`,
 * `set mode geiger|energy`, `set out events|spectrum|off`, `reset spectrum`). Does **not** expose
 * destructive/flash commands (`reboot`, `reset settings`, `remove file`).
 *
 * **Non-auto-claim:** Raspberry Pi Pico / Pico 2 CDC VID:PIDs are shared across unrelated Pico
 * projects, so [usbMatcher] is [UsbMatcher.NONE]; the user selects this driver explicitly.
 */
class OpenGammaDriver : DetectorDriver {
    override val id = ID
    override val displayName = "Open Gamma Detector"
    override val vendor = VENDOR

    override val links: List<LinkProfile> = listOf(
        LinkProfile.UsbSerial(
            name = "Open Gamma Detector (USB CDC)",
            ids = listOf(
                UsbId(OpenGammaProtocol.USB_VID_RASPBERRY_PI, OpenGammaProtocol.USB_PID_PICO_CDC, UsbId.CLASS_CDC_COMM),
                UsbId(OpenGammaProtocol.USB_VID_RASPBERRY_PI, OpenGammaProtocol.USB_PID_ARDUINO_PICO_CDC, UsbId.CLASS_CDC_COMM),
            ),
            baud = OpenGammaProtocol.DEFAULT_BAUD,
            openDelayMs = 150,
            flushOnOpen = true,
        )
    )

    // Generic RP2040/RP2350 CDC chips must never be auto-claimed.
    override val usbMatcher: UsbMatcher = UsbMatcher.NONE

    /** Developer-mode only until verified on physical Open Gamma Detector hardware. */
    override val experimental: Boolean = true

    override fun create(transport: DetectorTransport, env: DriverEnvironment): DetectorConnection =
        OpenGammaConnection(transport, env, ::storageKey)

    companion object {
        const val ID = "opengamma"
        const val VENDOR = "OpenGammaProject"
    }
}

class OpenGammaConnection(
    private val transport: DetectorTransport,
    env: DriverEnvironment,
    private val storageKey: (String) -> String,
) : BaseDetectorConnection(OpenGammaDriver.ID, env) {

    private sealed interface InboundItem {
        /** [atMs]: arrival time (env clock); count rates use it, not the time the collector gets to the item. */
        class Spectrum(val counts: LongArray, val atMs: Long) : InboundItem
        class Events(val bins: IntArray, val atMs: Long) : InboundItem
        class Text(val text: String) : InboundItem
        class Bad(val reason: String) : InboundItem
    }

    private val framer = OpenGammaProtocol.newFramer()
    // Spectrum lines are up to 16k longs: bounded so an uncollected stream can't exhaust memory (totals are cumulative, so a dropped line loses nothing).
    private val data = Channel<InboundItem>(128, BufferOverflow.DROP_OLDEST)
    private val textReplies = Channel<String>(Channel.UNLIMITED)
    private val spectrumReplies = Channel<LongArray>(Channel.UNLIMITED)
    private val linkLock = Mutex()
    private val stamper = ReadingStamper(NOMINAL_INTERVAL_MS)

    @Volatile private var outputMode: OpenGammaProtocol.OutputMode = OpenGammaProtocol.OutputMode.OFF
    @Volatile private var deviceMode: OpenGammaProtocol.Mode = OpenGammaProtocol.Mode.ENERGY
    @Volatile private var awaitingText = false
    @Volatile private var awaitingSpectrum = false

    private var info = OpenGammaProtocol.DeviceInfo()
    private var settings: Map<String, String> = emptyMap()
    private var spectrumChannels: Int = OpenGammaProtocol.DEFAULT_CHANNELS
    private var lastHistogram: LongArray? = null
    // Read and written by the events() collector, reset by perform() (ResetSpectrum) on another coroutine.
    @Volatile private var prevTotalCounts: Long? = null
    @Volatile private var prevReadingElapsedMs: Long? = null
    private var spectrumStartElapsedMs: Long = 0L
    private var lastSpectrumAtMs: Long = Long.MIN_VALUE

    @Volatile private var spectrumFrames = 0
    @Volatile private var eventLines = 0
    @Volatile private var malformedLines = 0
    @Volatile private var discardedBytes = 0
    @Volatile private var polls = 0

    init {
        transport.setInboundHandler { p ->
            if (p.channel !is LinkChannel.Stream) return@setInboundHandler
            for (out in framer.feed(p.bytes)) when (out) {
                is FramerOutput.Frame -> handleLine(String(out.bytes, Charsets.US_ASCII))
                is FramerOutput.Discarded -> {
                    discardedBytes += out.bytes.size
                    malformedLines++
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

    private fun handleLine(raw: String) {
        when (val parsed = OpenGammaProtocol.classifyLine(raw, outputMode)) {
            is OpenGammaProtocol.ParsedLine.Spectrum -> {
                spectrumFrames++
                if (awaitingSpectrum) spectrumReplies.trySend(parsed.counts)
                data.trySend(InboundItem.Spectrum(parsed.counts, env.clock.elapsedMs()))
            }
            is OpenGammaProtocol.ParsedLine.Events -> {
                eventLines++
                data.trySend(InboundItem.Events(parsed.bins, env.clock.elapsedMs()))
            }
            is OpenGammaProtocol.ParsedLine.Text -> {
                if (parsed.text.isNotEmpty() && awaitingText) textReplies.trySend(parsed.text)
                if (parsed.text.isNotEmpty()) data.trySend(InboundItem.Text(parsed.text))
            }
            is OpenGammaProtocol.ParsedLine.Malformed -> {
                malformedLines++
                data.trySend(InboundItem.Bad(parsed.reason))
            }
        }
    }

    override fun onAbort(reason: String) {
        val e = DetectorLinkLostException(reason)
        data.close(e)
        textReplies.close(e)
        spectrumReplies.close(e)
    }

    override suspend fun onClose() {
        data.close()
        textReplies.close()
        spectrumReplies.close()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun <T> Channel<T>.receiveWithin(ms: Long): T? = select {
        onReceive { it }
        onTimeout(ms) { null }
    }

    private suspend fun sendCommand(cmd: String) {
        transport.write(OpenGammaProtocol.encodeCommand(cmd), LinkChannel.Stream)
    }

    private suspend fun queryTextLines(cmd: String, timeoutMs: Long = REPLY_TIMEOUT_MS, quietMs: Long = TEXT_QUIET_MS): List<String> =
        linkLock.withLock {
            while (textReplies.tryReceive().isSuccess) Unit
            awaitingText = true
            try {
                sendCommand(cmd)
                val lines = ArrayList<String>()
                val deadline = env.clock.elapsedMs() + timeoutMs
                while (env.clock.elapsedMs() < deadline) {
                    val wait = if (lines.isEmpty()) (deadline - env.clock.elapsedMs()) else minOf(quietMs, deadline - env.clock.elapsedMs())
                    if (wait <= 0L) break
                    val line = try {
                        textReplies.receiveWithin(wait)
                    } catch (_: ClosedReceiveChannelException) {
                        throw DetectorLinkLostException("closed")
                    } ?: break
                    lines += line
                }
                lines
            } finally {
                awaitingText = false
            }
        }

    private suspend fun requestSpectrumLine(timeoutMs: Long = SPECTRUM_TIMEOUT_MS): LongArray =
        linkLock.withLock {
            while (spectrumReplies.tryReceive().isSuccess) Unit
            awaitingSpectrum = true
            try {
                sendCommand(OpenGammaProtocol.CMD_READ_SPECTRUM)
                try {
                    spectrumReplies.receiveWithin(timeoutMs)
                        ?: throw DetectorTimeoutException("Open Gamma Detector: no spectrum reply within $timeoutMs ms")
                } catch (_: ClosedReceiveChannelException) {
                    throw DetectorLinkLostException("closed")
                }
            } finally {
                awaitingSpectrum = false
            }
        }

    override suspend fun doHandshake(): HandshakeResult {
        // Silence streaming output while querying metadata.
        sendCommand(OpenGammaProtocol.CMD_SET_OUT_OFF)
        outputMode = OpenGammaProtocol.OutputMode.OFF

        val infoLines = queryTextLines(OpenGammaProtocol.CMD_READ_INFO)
        info = OpenGammaProtocol.parseInfo(infoLines)

        val settingsLines = bestEffort { queryTextLines(OpenGammaProtocol.CMD_READ_SETTINGS, timeoutMs = 1_500L) }
            ?: emptyList()
        settings = OpenGammaProtocol.parseSettings(settingsLines)

        // Ensure energy mode and infer channel count from one live spectrum line.
        sendCommand(OpenGammaProtocol.CMD_SET_MODE_ENERGY)
        deviceMode = OpenGammaProtocol.Mode.ENERGY

        val initialSpectrum = try {
            requestSpectrumLine()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: DetectorLinkLostException) {
            throw e
        } catch (e: DetectorTimeoutException) {
            throw e
        } catch (e: Exception) {
            throw DetectorProtocolException("Open Gamma Detector: failed to read initial spectrum", e)
        }
        spectrumChannels = info.channels ?: initialSpectrum.size
        lastHistogram = initialSpectrum
        prevTotalCounts = initialSpectrum.sum()
        val now = env.clock.elapsedMs()
        prevReadingElapsedMs = now
        spectrumStartElapsedMs = now
        lastSpectrumAtMs = now
        // Lines pushed before SET_OUT_OFF took effect (a reconnect while the device kept streaming) and the reply above
        // are older than this baseline: processed later they gave a false "spectrum reset" notice and count-rate spikes.
        while (data.tryReceive().isSuccess) Unit

        sendCommand(OpenGammaProtocol.CMD_SET_OUT_SPECTRUM)
        outputMode = OpenGammaProtocol.OutputMode.SPECTRUM

        val serial = info.serial ?: transport.peerAddress ?: "ogd-usb"
        val fwVersion = info.firmwareVersion ?: "unknown"
        val identity = DetectorIdentity(
            driverId = driverId,
            vendor = OpenGammaDriver.VENDOR,
            model = "Open Gamma Detector",
            serial = serial,
            firmware = listOf(FirmwareComponent(DetectorIdentity.FW_APPLICATION, fwVersion)),
            hardwareRevision = info.hardwareRevision,
            storageKey = storageKey(serial),
            extra = info.fields,
        )
        val caps = Capabilities(
            supported = setOf(
                Capability.LIVE_COUNT_RATE,
                Capability.INTERVAL_COUNTS,
                Capability.SPECTRUM,
                Capability.SPECTRUM_RESET,
                Capability.DIAGNOSTICS,
                Capability.FIRMWARE_INFO,
            ),
            nominalReadingIntervalMs = NOMINAL_INTERVAL_MS,
            spectrum = SpectrumInfo(channels = spectrumChannels, calibrationDegree = 1),
        )
        val profile = DetectorProfile(
            cpsPerMicroSvH = UNCALIBRATED_CPS_PER_MICRO_SV_H,
            sensor = "SiPM scintillator (configurable)",
            channels = spectrumChannels,
            source = "Uncalibrated placeholder sensitivity; Open Gamma Detector outputs raw ADC bins/counts, not µSv/h",
        )
        return HandshakeResult(identity, caps, profile)
    }

    override fun events(): Flow<DetectorEvent> = flow {
        while (true) {
            checkUsable()
            val now0 = env.clock.elapsedMs()
            if (lastSpectrumAtMs == Long.MIN_VALUE) lastSpectrumAtMs = now0
            if (now0 - lastSpectrumAtMs >= POLL_AFTER_MS && linkLock.tryLock()) {
                try {
                    polls++
                    sendCommand(OpenGammaProtocol.CMD_READ_SPECTRUM)
                } finally {
                    linkLock.unlock()
                }
                lastSpectrumAtMs = now0 - POLL_AFTER_MS + NOMINAL_INTERVAL_MS
            }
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
                    DetectorEvent.LinkDiagnostic(now, wall, LinkDiagnosticKind.FRAME_DISCARDED, "OpenGamma: ${item.reason}")
                )
                is InboundItem.Text -> Unit
                is InboundItem.Spectrum -> {
                    lastSpectrumAtMs = now
                    spectrumChannels = item.counts.size
                    lastHistogram = item.counts
                    val total = item.counts.sum()
                    val prev = prevTotalCounts
                    val prevAt = prevReadingElapsedMs
                    val at = item.atMs
                    prevTotalCounts = total
                    prevReadingElapsedMs = at
                    if (prev != null && total < prev) {
                        spectrumStartElapsedMs = now
                        emit(DetectorEvent.DeviceNotice(now, wall, NoticeKind.SPECTRUM_RESET, 0, "spectrum counter decreased"))
                        continue
                    }
                    if (prev != null && prevAt != null && at > prevAt) {
                        val delta = total - prev
                        val dtMs = at - prevAt
                        val st = stamper.stamp(1, now, wall).single()
                        emit(
                            DetectorEvent.Reading(
                                st.elapsedMs,
                                st.wallMs,
                                cps = delta * 1000.0 / dtMs.toDouble(),
                                counts = delta,
                                intervalMs = dtMs,
                            )
                        )
                    }
                }
                is InboundItem.Events -> {
                    lastSpectrumAtMs = now
                    val hist = lastHistogram?.takeIf { it.size == spectrumChannels } ?: LongArray(spectrumChannels).also { lastHistogram = it }
                    for (bin in item.bins) {
                        if (bin in hist.indices) hist[bin]++
                    }
                    val at = item.atMs
                    val prevAt = prevReadingElapsedMs ?: at
                    val dtMs = (at - prevAt).coerceAtLeast(1L)
                    prevReadingElapsedMs = at
                    val delta = item.bins.size.toLong()
                    prevTotalCounts = (prevTotalCounts ?: 0L) + delta
                    val st = stamper.stamp(1, now, wall).single()
                    emit(
                        DetectorEvent.Reading(
                            st.elapsedMs,
                            st.wallMs,
                            cps = delta * 1000.0 / dtMs.toDouble(),
                            counts = delta,
                            intervalMs = dtMs,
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
        DetectorCommand.ReadSettingsSnapshot -> DeviceSettingsSnapshot(identity!!, env.clock.wallMs(), settings) as R
        else -> throw IllegalStateException("${command.name} reached perform() without capability")
    }

    private suspend fun readSpectrum(): DetectorSpectrum {
        val counts = requestSpectrumLine()
        spectrumChannels = counts.size
        lastHistogram = counts
        val durationS = ((env.clock.elapsedMs() - spectrumStartElapsedMs) / 1000L).coerceAtLeast(0L)
        return DetectorSpectrum(
            counts = counts.copyOf(),
            durationS = durationS,
            calibration = listOf(0.0, 1.0),
            accumulated = false,
        )
    }

    private suspend fun resetSpectrum() {
        linkLock.withLock {
            sendCommand(OpenGammaProtocol.CMD_RESET_SPECTRUM)
            lastHistogram = LongArray(spectrumChannels)
            // No baseline (not 0): a cumulative line sent before the reset may still be queued or on the wire. Against a
            // zero baseline its whole old total became one interval of counts (a huge cps spike). The next line becomes
            // the baseline; a stale one is followed by a smaller total, which the "decreased" branch handles.
            prevTotalCounts = null
            prevReadingElapsedMs = null
            spectrumStartElapsedMs = env.clock.elapsedMs()
        }
    }

    private fun firmwareInfo() = FirmwareInfo(
        components = identity!!.firmware,
        details = info.fields.map { (k, v) -> DiagnosticEntry("info.$k", k, v) },
        updatePath = FirmwareUpdatePath.Unknown,
    )

    private fun diagnostics(): DetectorDiagnostics {
        val id = identity!!
        return DetectorDiagnostics(
            identity = id,
            sections = listOf(
                DiagnosticSection(DiagnosticSectionId.IDENTITY, listOf(
                    DiagnosticEntry(DiagnosticKeys.VENDOR, "Vendor", id.vendor),
                    DiagnosticEntry(DiagnosticKeys.MODEL, "Model", id.model),
                    DiagnosticEntry(DiagnosticKeys.SERIAL, "Serial", id.serial, sensitive = true),
                    DiagnosticEntry(DiagnosticKeys.DRIVER, "Driver", driverId),
                )),
                DiagnosticSection(DiagnosticSectionId.FIRMWARE, listOf(
                    DiagnosticEntry(DiagnosticKeys.FW_APPLICATION, "Firmware", id.applicationFirmware?.version ?: "unknown"),
                )),
                DiagnosticSection(DiagnosticSectionId.LIVE, listOf(
                    DiagnosticEntry("live.mode", "Mode", deviceMode.wireValue),
                    DiagnosticEntry("live.out", "Output mode", outputMode.wireValue),
                    DiagnosticEntry("spec.channels", "Spectrum channels", "$spectrumChannels"),
                    DiagnosticEntry("spec.total_counts", "Total spectrum counts", "${lastHistogram?.sum() ?: 0L}"),
                )),
                DiagnosticSection(DiagnosticSectionId.LINK, listOf(
                    DiagnosticEntry("link.spectrum_frames", "Spectrum lines", "$spectrumFrames"),
                    DiagnosticEntry("link.event_lines", "Event lines", "$eventLines"),
                    DiagnosticEntry("link.malformed_lines", "Malformed lines", "$malformedLines"),
                    DiagnosticEntry("link.discarded_bytes", "Discarded bytes", "$discardedBytes"),
                    DiagnosticEntry("link.polls", "Spectrum polls", "$polls"),
                )),
            ),
            firmware = firmwareInfo(),
            registers = null,
            configurationText = if (settings.isEmpty()) null else settings.entries.joinToString("\n") { "${it.key}: ${it.value}" },
            collectedAtWallMs = env.clock.wallMs(),
        )
    }

    companion object {
        const val NOMINAL_INTERVAL_MS = 1_000L
        const val POLL_AFTER_MS = 2_500L
        const val REPLY_TIMEOUT_MS = 3_000L
        const val TEXT_QUIET_MS = 250L
        const val SPECTRUM_TIMEOUT_MS = 4_000L
        /** Default placeholder sensitivity until the user calibrates the detector. */
        const val UNCALIBRATED_CPS_PER_MICRO_SV_H = 100.0
    }
}

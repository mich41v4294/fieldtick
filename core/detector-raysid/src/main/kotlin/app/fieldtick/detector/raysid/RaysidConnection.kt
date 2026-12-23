package app.fieldtick.detector.raysid

import app.fieldtick.detector.BaseDetectorConnection
import app.fieldtick.detector.DetectorCommand
import app.fieldtick.detector.DetectorDiagnostics
import app.fieldtick.detector.DetectorEvent
import app.fieldtick.detector.DetectorIdentity
import app.fieldtick.detector.DetectorLinkLostException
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
import app.fieldtick.detector.FirmwareTexts
import app.fieldtick.detector.FirmwareUpdatePath
import app.fieldtick.detector.GattProfile
import app.fieldtick.detector.HandshakeResult
import app.fieldtick.detector.LinkDiagnosticKind
import app.fieldtick.detector.NoteKeys
import app.fieldtick.detector.ReadingStamper
import app.fieldtick.detector.TransportEvent
import app.fieldtick.detector.framing.FramerOutput
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/**
 * One link to a Raysid. Inbound notifications are framed by [RaysidFramer] on the transport's
 * thread and handed to two channels: live data (CPS, status, unknown frames, discards) for
 * [events], spectrum fragments and meta for [DetectorCommand.ReadSpectrum]. Writes are serialised
 * and spaced [RaysidProtocol.MIN_WRITE_SPACING_MS] apart; the keep-alive ping runs while
 * [events] is collected.
 */
class RaysidConnection(
    private val transport: DetectorTransport,
    env: DriverEnvironment,
    private val storageKey: (String) -> String,
) : BaseDetectorConnection(RaysidDriver.ID, env) {

    private val framer = RaysidFramer()
    private val data = Channel<Any>(Channel.UNLIMITED)
    private val spectrumFrames = Channel<ByteArray>(256, BufferOverflow.DROP_OLDEST)
    private val firstFrame = CompletableDeferred<Unit>()
    private val writeLock = Mutex()
    private val spectrumLock = Mutex()
    private val stamper = ReadingStamper(RaysidProtocol.NOMINAL_INTERVAL_MS)
    @Volatile private var lastWriteMs = Long.MIN_VALUE / 2
    @Volatile private var activeTab = RaysidProtocol.TAB_CPS

    // diagnostics state (written on the transport thread, read for diagnostics)
    @Volatile private var lastStatus: RaysidProtocol.StatusPacket? = null
    @Volatile private var lastMeta: RaysidProtocol.MetaPacket? = null
    @Volatile private var lastCpsFields: Map<Int, Long> = emptyMap()
    @Volatile private var discardedBytes = 0L
    @Volatile private var overloads = 0
    private val frameCounts = java.util.concurrent.ConcurrentHashMap<Int, Int>()
    private var dis: Map<UUID, String> = emptyMap()
    private var gapName: String? = null

    init {
        transport.setInboundHandler { p -> onInbound(p.bytes) }
        transport.setLinkListener { if (it is TransportEvent.Disconnected) abort("link lost: ${it.reason}") }
    }

    private class Discard(val reason: String, val bytes: Int)

    private fun onInbound(bytes: ByteArray) {
        for (out in framer.feed(bytes)) when (out) {
            is FramerOutput.Frame -> {
                val f = out.bytes
                val type = RaysidProtocol.u8(f, 1)
                frameCounts.merge(type, 1, Int::plus)
                firstFrame.complete(Unit)
                if (type in RaysidProtocol.SPECTRUM_TYPES || type == RaysidProtocol.T_META) {
                    if (type == RaysidProtocol.T_META) RaysidProtocol.parseMeta(f)?.let { lastMeta = it }
                    spectrumFrames.trySend(f)
                } else {
                    data.trySend(f)
                }
            }
            is FramerOutput.Discarded -> {
                discardedBytes += out.bytes.size
                data.trySend(Discard(out.reason, out.bytes.size))
            }
        }
    }

    override fun onAbort(reason: String) {
        val e = DetectorLinkLostException(reason)
        data.close(e)
        spectrumFrames.close(e)
        firstFrame.completeExceptionally(e)
    }

    override suspend fun onClose() {
        data.close()
        spectrumFrames.close()
        firstFrame.cancel()
    }

    // ---- writes ------------------------------------------------------------------------------------

    private suspend fun send(packet: ByteArray) = writeLock.withLock {
        checkUsable()
        val wait = lastWriteMs + RaysidProtocol.MIN_WRITE_SPACING_MS - env.clock.elapsedMs()
        if (wait > 0) delay(wait)
        transport.write(packet)
        lastWriteMs = env.clock.elapsedMs()
    }

    private suspend fun ping(tab: Int = activeTab) = send(RaysidProtocol.ping(tab, env.clock.wallMs() / 1000))

    // ---- handshake ---------------------------------------------------------------------------------

    override suspend fun doHandshake(): HandshakeResult {
        // Identity first: optional GATT reads that must not disturb the UART stream.
        dis = GattProfile.DEVICE_INFORMATION.mapNotNull { spec -> readString(spec.uuid)?.let { spec.uuid to it } }.toMap()
        gapName = readString(RaysidProtocol.GAP_DEVICE_NAME)

        send(RaysidProtocol.HELLO)
        send(RaysidProtocol.HELLO) // documented: twice, 200 ms apart (send() spaces writes)
        withTimeoutOrNull(HANDSHAKE_TIMEOUT_MS) { firstFrame.await() }
            ?: run { checkUsable(); throw DetectorTimeoutException("Raysid: no valid frame within ${HANDSHAKE_TIMEOUT_MS} ms of HELLO") }

        val serial = dis[DIS_SERIAL] ?: gapName?.let(::serialFromName) ?: RaysidDriver.UNKNOWN
        val identity = DetectorIdentity(
            driverId = driverId,
            vendor = RaysidDriver.VENDOR,
            model = dis[DIS_MODEL]?.takeIf { it.contains("raysid", ignoreCase = true) } ?: RaysidDriver.MODEL,
            serial = serial,
            firmware = firmwareComponents(),
            hardwareRevision = dis[DIS_HARDWARE],
            storageKey = storageKey(serial),
            extra = buildMap {
                gapName?.let { put("gap_name", it) }
                put("serial_source", when {
                    dis[DIS_SERIAL] != null -> "device_information"
                    serial != RaysidDriver.UNKNOWN -> "gap_name"
                    else -> "none"
                })
            },
        )
        return HandshakeResult(identity, RaysidDriver.CAPABILITIES, RaysidDriver.DETECTOR_PROFILE)
    }

    /** Device Information names the detector maker/model (not only the Bluetooth module vendor). */
    private val disIsDetectorOwn: Boolean
        get() = listOfNotNull(dis[DIS_MANUFACTURER], dis[DIS_MODEL]).any { v -> DETECTOR_DIS_MARKERS.any { v.contains(it, ignoreCase = true) } }

    /**
     * The DIS firmware revision counts as the detector's application firmware only when DIS itself
     * names Raysid/IN-NEW; on a stock Microchip module it is the module's BLE firmware, kept as
     * [FW_BLE_MODULE]. Otherwise the application version is "unknown" (the UART protocol has none).
     */
    private fun firmwareComponents(): List<FirmwareComponent> = buildList {
        val fw = dis[DIS_FIRMWARE]
        add(FirmwareComponent(DetectorIdentity.FW_APPLICATION, fw?.takeIf { disIsDetectorOwn } ?: RaysidDriver.UNKNOWN))
        if (fw != null && !disIsDetectorOwn) add(FirmwareComponent(FW_BLE_MODULE, fw))
        dis[DIS_SOFTWARE]?.let { add(FirmwareComponent("software", it)) }
    }

    private suspend fun readString(uuid: UUID): String? = try {
        transport.read(uuid).toString(Charsets.UTF_8).trim { it <= ' ' || it == '\u0000' }.ifEmpty { null }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        null
    }

    // ---- live data ---------------------------------------------------------------------------------

    override fun events(): Flow<DetectorEvent> = flow {
        coroutineScope {
            val pinger = launch {
                while (true) {
                    delay(RaysidProtocol.PING_INTERVAL_MS)
                    try {
                        ping()
                    } catch (e: DetectorLinkLostException) {
                        throw e
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        env.log("Raysid ping failed: ${e.message}")
                    }
                }
            }
            try {
                while (true) {
                    checkUsable()
                    val item = try { data.receive() } catch (e: ClosedReceiveChannelException) { checkUsable(); throw DetectorLinkLostException("closed") }
                    map(item)?.let { emit(it) }
                }
            } finally {
                pinger.cancel()
            }
        }
    }

    private fun map(item: Any): DetectorEvent? {
        val now = env.clock.elapsedMs()
        val wall = env.clock.wallMs()
        if (item is Discard) return DetectorEvent.LinkDiagnostic(now, wall, LinkDiagnosticKind.FRAME_DISCARDED, "${item.bytes} B dropped: ${item.reason}")
        val f = item as ByteArray
        return when (val type = RaysidProtocol.u8(f, 1)) {
            RaysidProtocol.T_CPS -> {
                val c = RaysidProtocol.parseCps(f)
                    ?: return DetectorEvent.LinkDiagnostic(now, wall, LinkDiagnosticKind.FRAME_DISCARDED, "implausible CPS frame")
                lastCpsFields = c.fields
                if (c.overload) {
                    overloads++
                    return DetectorEvent.LinkDiagnostic(now, wall, LinkDiagnosticKind.INFO, "Raysid overload flag set; values dropped")
                }
                val s = stamper.stamp(1, now, wall).single()
                DetectorEvent.Reading(s.elapsedMs, s.wallMs, cps = c.cps, doseRateMicroSvH = c.doseRateMicroSvH, deviceFiltered = true)
            }
            RaysidProtocol.T_STATUS -> {
                val st = RaysidProtocol.parseStatus(f)
                    ?: return DetectorEvent.LinkDiagnostic(now, wall, LinkDiagnosticKind.FRAME_DISCARDED, "implausible status frame")
                lastStatus = st
                DetectorEvent.Status(now, wall, batteryPct = st.batteryPct, temperatureC = st.temperatureC)
            }
            else -> DetectorEvent.LinkDiagnostic(now, wall, LinkDiagnosticKind.INFO, "unhandled Raysid frame 0x%02x".format(type))
        }
    }

    // ---- commands ----------------------------------------------------------------------------------

    @Suppress("UNCHECKED_CAST")
    override suspend fun <R> perform(command: DetectorCommand<R>): R = when (command) {
        is DetectorCommand.ReadSpectrum -> readSpectrum() as R
        DetectorCommand.ReadFirmwareInfo -> firmwareInfo() as R
        is DetectorCommand.ReadDiagnostics -> diagnostics() as R
        DetectorCommand.ReadSettingsSnapshot -> settingsSnapshot() as R
        // Everything else is not advertised, so BaseDetectorConnection already refused it.
        else -> throw IllegalStateException("${command.name} reached perform() without capability")
    }

    /**
     * Switches the device to its spectrum tab, requests channels 0–1799 and merges the fragments
     * until every channel is covered at full resolution, or every channel is covered at a coarser
     * resolution and nothing arrived for [SPECTRUM_IDLE_MS], or [SPECTRUM_TIMEOUT_MS] passes (then
     * what arrived is returned; nothing at all is a timeout). Switches back to the CPS tab afterwards.
     */
    private suspend fun readSpectrum(): DetectorSpectrum = spectrumLock.withLock {
        while (spectrumFrames.tryReceive().isSuccess) Unit // stale fragments
        val asm = RaysidProtocol.SpectrumAssembler()
        activeTab = RaysidProtocol.TAB_SPECTRUM
        try {
            ping(RaysidProtocol.TAB_SPECTRUM)
            send(RaysidProtocol.spectrumRequest())
            val deadline = env.clock.elapsedMs() + SPECTRUM_TIMEOUT_MS
            while (!asm.complete) {
                val remaining = deadline - env.clock.elapsedMs()
                if (remaining <= 0) break
                // Every channel covered at a coarser setting (200/600 channels): stop once fragments stop coming.
                val wait = if (asm.coveredChannels == asm.channels) minOf(remaining, SPECTRUM_IDLE_MS) else remaining
                val f = withTimeoutOrNull(wait) {
                    try { spectrumFrames.receive() } catch (e: ClosedReceiveChannelException) { checkUsable(); throw DetectorLinkLostException("closed") }
                } ?: break
                RaysidProtocol.parseSpectrum(f)?.let(asm::apply)
            }
        } finally {
            activeTab = RaysidProtocol.TAB_CPS
        }
        ping(RaysidProtocol.TAB_CPS)
        if (asm.coveredChannels == 0) throw DetectorTimeoutException("Raysid: no spectrum fragments within ${SPECTRUM_TIMEOUT_MS} ms")
        if (!asm.complete) env.log("Raysid spectrum incomplete: ${asm.coveredChannels}/${asm.channels} channels, coarsest ÷${asm.coarsestDivisor}")
        DetectorSpectrum(
            counts = asm.counts(),
            durationS = lastMeta?.uptimeS?.toLong() ?: 0L,
            calibration = RaysidDriver.CALIBRATION,
            accumulated = false,
        )
    }

    private fun firmwareInfo() = FirmwareInfo(
        components = identity!!.firmware,
        details = listOf(
            DiagnosticEntry(
                "fw.source", "Version source",
                when {
                    dis[DIS_FIRMWARE] != null && disIsDetectorOwn -> "Device Information Service"
                    dis[DIS_FIRMWARE] != null -> "not reported (Device Information describes the Bluetooth module)"
                    else -> "not reported over Bluetooth"
                },
                note = "The Raysid UART protocol has no documented version message. A Device Information firmware revision may describe the Bluetooth module.",
                noteKey = NoteKeys.MEANING_UNVERIFIED,
            ),
        ),
        updatePath = FirmwareUpdatePath.VendorApp(
            androidPackage = RaysidDriver.OFFICIAL_APP_PACKAGE,
            fallbackUrls = listOf("https://play.google.com/store/apps/details?id=${RaysidDriver.OFFICIAL_APP_PACKAGE}", RaysidDriver.MANUAL_URL),
            bluetoothPossible = null,
            precautions = listOf(FirmwareTexts.PRECAUTION_CHARGED, FirmwareTexts.PRECAUTION_PHONE_NEARBY, FirmwareTexts.PRECAUTION_DO_NOT_INTERRUPT),
        ),
        status = null,
    )

    private suspend fun diagnostics(): DetectorDiagnostics {
        val id = identity!!
        val rssi = try { transport.readRssi() } catch (e: CancellationException) { throw e } catch (e: Throwable) { null }
        val st = lastStatus
        val meta = lastMeta
        val p = RaysidDriver.DETECTOR_PROFILE
        val unverified = "Layout from LuRaCs only; meaning unverified."
        return DetectorDiagnostics(
            identity = id,
            sections = listOf(
                DiagnosticSection(DiagnosticSectionId.IDENTITY, listOfNotNull(
                    DiagnosticEntry(DiagnosticKeys.VENDOR, "Vendor", id.vendor),
                    DiagnosticEntry(DiagnosticKeys.MODEL, "Model", id.model),
                    DiagnosticEntry(DiagnosticKeys.SERIAL, "Serial number", id.serial, sensitive = true,
                        note = "Source: ${id.extra["serial_source"]}"),
                    gapName?.let { DiagnosticEntry("gap_name", "Bluetooth name", it, sensitive = true) },
                    DiagnosticEntry(DiagnosticKeys.DRIVER, "Driver", driverId),
                )),
                DiagnosticSection(DiagnosticSectionId.FIRMWARE, buildList {
                    add(DiagnosticEntry(DiagnosticKeys.FW_APPLICATION, "Firmware", id.applicationFirmware?.version ?: RaysidDriver.UNKNOWN))
                    id.firmware.firstOrNull { it.id == FW_BLE_MODULE }?.let {
                        add(DiagnosticEntry(DiagnosticKeys.FW_BLUETOOTH, "Bluetooth module firmware", it.version))
                    }
                    dis[DIS_SOFTWARE]?.let { add(DiagnosticEntry("fw.software", "Software revision", it)) }
                }),
                DiagnosticSection(DiagnosticSectionId.HARDWARE, buildList {
                    add(DiagnosticEntry(DiagnosticKeys.HW_SENSOR, "Sensor", "${p.sensor} ${p.sensorVolumeCm3} cm³", noteKey = NoteKeys.MANUFACTURER_SPEC))
                    add(DiagnosticEntry(DiagnosticKeys.HW_SENSITIVITY, "Sensitivity (Cs-137)", "${p.cpsPerMicroSvH}", unit = "cps per µSv/h", noteKey = NoteKeys.MANUFACTURER_SPEC))
                    dis[DIS_MANUFACTURER]?.let { add(DiagnosticEntry(DiagnosticKeys.HW_MANUFACTURER, "Manufacturer (DIS)", it)) }
                    dis[DIS_MODEL]?.let { add(DiagnosticEntry("hw.model_number", "Model number (DIS)", it)) }
                    dis[DIS_HARDWARE]?.let { add(DiagnosticEntry("hw.revision", "Hardware revision (DIS)", it)) }
                }),
                DiagnosticSection(DiagnosticSectionId.LIVE, buildList {
                    st?.let { s ->
                        add(DiagnosticEntry(DiagnosticKeys.LIVE_TEMPERATURE, "Temperature", "%.1f".format(s.temperatureC), unit = "°C"))
                        add(DiagnosticEntry("live.battery", "Battery", "${s.batteryPct}", unit = "%"))
                        add(DiagnosticEntry("live.charging_candidates", "Charging (unverified)",
                            "byte5=${s.byte5 ?: "-"} byte6=${s.byte6 ?: "-"}",
                            note = "raysid-app reads byte 5 ≠ 0, LuRaCs byte 6 bit 0.", noteKey = NoteKeys.MEANING_UNVERIFIED))
                        s.ch239?.let { add(DiagnosticEntry("live.ch239", "CH239", "$it", note = unverified, noteKey = NoteKeys.MEANING_UNVERIFIED)) }
                        s.avgCh239?.let { add(DiagnosticEntry("live.avg_ch239", "AVG CH239", "$it", note = unverified, noteKey = NoteKeys.MEANING_UNVERIFIED)) }
                        s.stateFlags?.let { add(DiagnosticEntry(DiagnosticKeys.LIVE_STATUS_FLAGS, "State flags", "0x%02x".format(it),
                            note = "bit 0 TEMP_OK, bit 1 CHANNEL_FULL (LuRaCs)", noteKey = NoteKeys.MEANING_UNVERIFIED)) }
                        s.uartErrors?.let { add(DiagnosticEntry("live.uart_errors", "UART errors", "$it", noteKey = NoteKeys.MEANING_UNVERIFIED)) }
                    }
                    if (lastCpsFields.isNotEmpty()) add(DiagnosticEntry("live.cps_fields", "CPS frame fields (unpacked)",
                        lastCpsFields.entries.joinToString { "${it.key}=${it.value}" }, noteKey = NoteKeys.RAW_INDEX))
                    add(DiagnosticEntry("live.overloads", "Overload frames", "$overloads"))
                    rssi?.let { add(DiagnosticEntry(DiagnosticKeys.LIVE_RSSI, "Signal (RSSI)", "$it", unit = "dBm")) }
                }),
                DiagnosticSection(DiagnosticSectionId.LINK, listOf(
                    DiagnosticEntry(DiagnosticKeys.LINK_MTU, "MTU", "${transport.mtu}"),
                    DiagnosticEntry("link.discarded", "Discarded bytes", "$discardedBytes"),
                    DiagnosticEntry("link.frames", "Frames by type",
                        frameCounts.entries.sortedBy { it.key }.joinToString { "0x%02x=%d".format(it.key, it.value) }.ifEmpty { "-" }),
                )),
                DiagnosticSection(DiagnosticSectionId.DATA_BUFFER, listOfNotNull(
                    meta?.let { DiagnosticEntry("buf.spectrum_counts", "Spectrum counts (device)", "${it.spectrumCounts}", noteKey = NoteKeys.MEANING_UNVERIFIED) },
                    meta?.let { DiagnosticEntry("buf.spectrum_time", "Spectrum time (device)", "%.0f".format(it.uptimeS), unit = "s", noteKey = NoteKeys.MEANING_UNVERIFIED) },
                    meta?.let { DiagnosticEntry("buf.high_energy_counts", "Counts above range", "${it.highEnergyCounts}", noteKey = NoteKeys.MEANING_UNVERIFIED) },
                )),
            ),
            firmware = firmwareInfo(), registers = null, configurationText = null, collectedAtWallMs = env.clock.wallMs(),
        )
    }

    /** Nothing configurable is readable over the documented protocol; keep identity-level facts. */
    private fun settingsSnapshot() = DeviceSettingsSnapshot(
        identity = identity!!,
        takenAtWallMs = env.clock.wallMs(),
        values = buildMap {
            put("calibration.kev_per_channel", "${RaysidProtocol.KEV_PER_CHANNEL}")
            dis.forEach { (uuid, v) -> put("dis.${"%04x".format((uuid.mostSignificantBits ushr 32).toInt() and 0xFFFF)}", v) }
        },
    )

    companion object {
        const val HANDSHAKE_TIMEOUT_MS = 5_000L
        const val SPECTRUM_TIMEOUT_MS = 15_000L
        const val SPECTRUM_IDLE_MS = 2_000L

        const val FW_BLE_MODULE = "ble_module"
        private val DETECTOR_DIS_MARKERS = listOf("raysid", "in-new", "in_new", "innew")

        val DIS_MODEL: UUID = GattProfile.uuid16(0x2A24)
        val DIS_SERIAL: UUID = GattProfile.uuid16(0x2A25)
        val DIS_FIRMWARE: UUID = GattProfile.uuid16(0x2A26)
        val DIS_HARDWARE: UUID = GattProfile.uuid16(0x2A27)
        val DIS_SOFTWARE: UUID = GattProfile.uuid16(0x2A28)
        val DIS_MANUFACTURER: UUID = GattProfile.uuid16(0x2A29)

        /** "Raysid 12345" / "Raysid-12345" → "12345"; a bare "Raysid" gives null. */
        fun serialFromName(name: String): String? =
            name.trim().removePrefix("Raysid").removePrefix("RAYSID").trim(' ', '-', '_', '#', ':').ifEmpty { null }
    }
}

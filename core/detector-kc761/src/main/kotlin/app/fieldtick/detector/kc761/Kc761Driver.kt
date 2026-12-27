package app.fieldtick.detector.kc761

import app.fieldtick.detector.AdvertisementMatcher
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
import app.fieldtick.detector.HandOffPolicy
import app.fieldtick.detector.HandshakeResult
import app.fieldtick.detector.LinkDiagnosticKind
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.NordicUart
import app.fieldtick.detector.NoteKeys
import app.fieldtick.detector.ReadingStamper
import app.fieldtick.detector.SpectrumInfo
import app.fieldtick.detector.TransportEvent
import app.fieldtick.detector.WriteType
import app.fieldtick.detector.framing.FramerOutput
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import java.util.UUID

/**
 * KC761A/B/C/CN (MEASALL / DEEPACE) over BLE. **Read-only**: only the four read commands
 * (0x52–0x55) can be encoded; time, state, clear and calibration writes are not implemented.
 *
 * The device puts the Nordic UART RX/TX characteristics under a vendor service
 * ([Kc761Protocol.SERVICE], seen on one device; pass another [serviceUuid] for other firmware) and
 * stays silent below MTU 185, so the profile carries `minimumMtu = 185` and the handshake fails with
 * [app.fieldtick.detector.MtuTooSmallException] on a smaller link. See docs/drivers/KC761.md.
 */
class Kc761Driver(serviceUuid: UUID = Kc761Protocol.SERVICE) : DetectorDriver {
    override val id = ID
    override val displayName = "KC761"
    override val vendor = VENDOR

    override val links: List<LinkProfile> = listOf(
        LinkProfile.BleGatt(
            NordicUart.profile(
                name = "KC761",
                preferredMtu = Kc761Protocol.PREFERRED_MTU,
                // The examined device's RX has the "write" property (with response).
                writeType = WriteType.WITH_RESPONSE,
                serviceUuid = serviceUuid,
                minimumMtu = Kc761Protocol.MIN_MTU,
            )
        ),
        LinkProfile.Tcp(name = "KC761 LAN", defaultPort = Kc761Protocol.DEFAULT_TCP_PORT),
    )

    /**
     * The advertised name is not documented (kc761-ha connects by address and never scans), so the
     * name pattern is a guess; the vendor service UUID alone also matches. NUS only strengthens a name.
     */
    override val matcher = AdvertisementMatcher(
        serviceUuids = setOf(serviceUuid),
        genericServiceUuids = setOf(NordicUart.SERVICE),
        namePattern = Regex("^KC[-_ ]?761", RegexOption.IGNORE_CASE),
    )

    /**
     * Developer mode only until checked on hardware: the advertised name is a guess, the service UUID was
     * seen on one unit, and phones that can't negotiate MTU 185 can't talk to it at all.
     */
    override val experimental: Boolean = true

    /** BLE, LAN and cloud clients may be connected at the same time (manual). */
    override val handOffPolicy = HandOffPolicy(exclusiveLink = false)

    override fun create(transport: DetectorTransport, env: DriverEnvironment): DetectorConnection =
        Kc761Connection(transport, env, ::storageKey)

    companion object {
        const val ID = "kc761"
        const val VENDOR = "MEASALL / DEEPACE"
    }
}

class Kc761Connection(
    private val transport: DetectorTransport,
    env: DriverEnvironment,
    private val storageKey: (String) -> String,
) : BaseDetectorConnection(Kc761Driver.ID, env) {

    private sealed interface Item {
        class Status(val s: Kc761Protocol.Status) : Item
        class Bad(val reason: String) : Item
    }

    private val framer = Kc761Protocol.newFramer()
    // Bounded: a connection nobody reads from (or a device that floods) must not grow memory without limit.
    private val replies = Channel<Kc761Protocol.Frame>(256, BufferOverflow.DROP_OLDEST)
    private val data = Channel<Item>(256, BufferOverflow.DROP_OLDEST)
    private val linkLock = Mutex()
    private val stamper = ReadingStamper(NOMINAL_INTERVAL_MS)
    private var nextSync = 1
    private var info: Kc761Protocol.DeviceInfo? = null
    private var calibration: Kc761Protocol.Calibration? = null
    private var spectrumChannels: Int? = null
    private var calibrationFitErrorKeV = 0.0
    @Volatile private var lastStatus: Kc761Protocol.Status? = null
    @Volatile private var lastStatusAtMs = Long.MIN_VALUE
    @Volatile private var frames = 0
    @Volatile private var discardedBytes = 0
    @Volatile private var pushedStatus = 0
    @Volatile private var polls = 0
    @Volatile private var pushedSpectrumFragments = 0
    @Volatile private var streamFrames = 0

    init {
        transport.setInboundHandler { p ->
            if (p.channel !is LinkChannel.Stream && p.characteristic != NordicUart.TX) return@setInboundHandler
            for (out in framer.feed(p.bytes)) when (out) {
                is FramerOutput.Frame -> route(out.bytes)
                is FramerOutput.Discarded -> { discardedBytes += out.bytes.size; data.trySend(Item.Bad(out.reason)) }
            }
        }
        transport.setLinkListener {
            when (it) {
                is TransportEvent.Disconnected -> abort("link lost: ${it.reason}")
                is TransportEvent.PermissionLost -> abort("permission denied: ${it.reason}")
                is TransportEvent.Detached -> abort("detached: ${it.reason}")
                is TransportEvent.BlockedWhileLocked -> abort("blocked while locked: ${it.reason}")
                is TransportEvent.MtuChanged -> Unit
            }
        }
    }

    private fun route(bytes: ByteArray) {
        val f = Kc761Protocol.decode(bytes) ?: return
        frames++
        when (f.flag) {
            Kc761Protocol.FLAG_STATUS_QUERY, Kc761Protocol.FLAG_STATUS_UPLOAD -> {
                val s = Kc761Protocol.parseStatus(f)
                if (s == null) data.trySend(Item.Bad("implausible status frame")) else {
                    if (s.pushed) pushedStatus++
                    data.trySend(Item.Status(s))
                }
            }
            // Auto-uploaded spectrum rounds and pulse streams are not used (spectra are read on demand).
            Kc761Protocol.FLAG_MC_UPLOAD -> pushedSpectrumFragments++
            Kc761Protocol.FLAG_STREAM -> streamFrames++
            else -> replies.trySend(f)
        }
    }

    override fun onAbort(reason: String) {
        val e = DetectorLinkLostException(reason)
        replies.close(e)
        data.close(e)
    }

    override suspend fun onClose() { replies.close(); data.close() }

    private fun allocSync(): Int { val s = nextSync; nextSync = if (nextSync >= 255) 1 else nextSync + 1; return s }

    /**
     * Receives within [ms] or returns null. `select` with `onTimeout` is atomic: unlike
     * `withTimeoutOrNull { receive() }` it can't lose an element that arrives as the timeout fires.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun <T> Channel<T>.receiveWithin(ms: Long): T? = select {
        onReceive { it }
        onTimeout(ms) { null }
    }

    private fun drainReplies() { while (replies.tryReceive().isSuccess) Unit }

    /** The next reply with this [sync] and [flag] within [ms], else null. Other replies are dropped. */
    private suspend fun awaitReply(sync: Int, flag: Int, ms: Long): Kc761Protocol.Frame? {
        val deadline = env.clock.elapsedMs() + ms
        while (true) {
            val left = deadline - env.clock.elapsedMs()
            if (left <= 0) return null
            val r = try { replies.receiveWithin(left) } catch (e: ClosedReceiveChannelException) { throw DetectorLinkLostException("closed") }
                ?: return null
            if (r.sync == sync && r.flag == flag) return r
        }
    }

    /** One read with a single-frame reply (0x54, 0x55); retried once (BLE notifications may drop). */
    private suspend fun readOne(command: Int, flag: Int): Kc761Protocol.Frame = linkLock.withLock {
        repeat(2) {
            drainReplies()
            val sync = allocSync()
            transport.write(Kc761Protocol.encodeRead(command, sync))
            val f = awaitReply(sync, flag, REPLY_TIMEOUT_MS)
            if (f != null) return@withLock f
        }
        throw DetectorTimeoutException("KC761: no reply to 0x%02x".format(command))
    }

    /** Reads the gamma spectrum: fragments until a quiet gap, then [Kc761Protocol.assemble]. Retried once. */
    private suspend fun readSpectrumCounts(): LongArray = linkLock.withLock {
        var last = "no reply"
        repeat(2) {
            drainReplies()
            val sync = allocSync()
            transport.write(Kc761Protocol.encodeRead(Kc761Protocol.CMD_GET_MC_DATA, sync, Kc761Protocol.SOURCE_GAMMA))
            val segments = ArrayList<Kc761Protocol.Segment>()
            val started = env.clock.elapsedMs()
            while (true) {
                val wait = if (segments.isEmpty()) REPLY_TIMEOUT_MS else SPECTRUM_QUIET_MS
                val f = awaitReply(sync, Kc761Protocol.FLAG_MC_QUERY, wait) ?: break
                Kc761Protocol.parseSegment(f)?.let { segments += it }
                if (env.clock.elapsedMs() - started > SPECTRUM_TIMEOUT_MS) break
            }
            when (val a = Kc761Protocol.assemble(segments)) {
                is Kc761Protocol.Assembly.Complete -> return@withLock a.counts
                is Kc761Protocol.Assembly.Incomplete -> last = a.reason
            }
        }
        throw DetectorProtocolException("KC761: incomplete spectrum ($last)")
    }

    override suspend fun doHandshake(): HandshakeResult {
        // Over BLE GATT, the device does not answer below MTU 185: fail clearly instead of timing out.
        (transport.link as? LinkProfile.BleGatt)?.gatt?.requireMinimumMtu(transport.mtu)
        val i = Kc761Protocol.parseDeviceInfo(readOne(Kc761Protocol.CMD_GET_DEVICE_INFO, Kc761Protocol.FLAG_DEVICE_INFO))
            ?: throw DetectorProtocolException("KC761: malformed device info")
        info = i
        calibration = runCatching { readOne(Kc761Protocol.CMD_GET_CAL_DATA, Kc761Protocol.FLAG_CAL) }.getOrNull()?.let(Kc761Protocol::parseCalibration)
        // The protocol has no channel-count field: learn it from one spectrum read (non-fatal).
        if (calibration != null) {
            spectrumChannels = try { readSpectrumCounts().size } catch (e: DetectorLinkLostException) { throw e } catch (e: Exception) { null }
                ?: DEFAULT_CHANNELS
        }
        val identity = DetectorIdentity(
            driverId = driverId,
            vendor = Kc761Driver.VENDOR,
            model = i.modelName,
            serial = i.deviceId,
            firmware = listOf(
                FirmwareComponent(DetectorIdentity.FW_APPLICATION, i.firmwareText),
                FirmwareComponent(FW_COPROCESSOR, i.coprocessorText),
            ),
            hardwareRevision = i.hardwareText,
            storageKey = storageKey(i.deviceId),
            extra = mapOf("model.raw" to "${i.model}", "sensors" to i.sensorTypes.joinToString { sensorName(it) }),
        )
        val channels = spectrumChannels
        val caps = Capabilities(
            supported = buildSet {
                addAll(listOf(Capability.LIVE_COUNT_RATE, Capability.DOSE_RATE, Capability.BATTERY, Capability.TEMPERATURE,
                    Capability.DIAGNOSTICS, Capability.FIRMWARE_INFO))
                if (channels != null) add(Capability.SPECTRUM)
            },
            nominalReadingIntervalMs = NOMINAL_INTERVAL_MS,
            spectrum = channels?.let { SpectrumInfo(it, calibrationDegree = 3) },
        )
        val profile = DetectorProfile(
            cpsPerMicroSvH = ESTIMATED_CPS_PER_MICRO_SV_H,
            sensor = sensorName(i.sensorTypes.first()),
            channels = channels,
            source = "ESTIMATED from background cps / dose-rate pairs of one KC761 (KC7601.21 CsI) in kc761-ha's evidence ledger; not a Cs-137 calibration. The device reports its own dose rate.",
        )
        return HandshakeResult(identity, caps, profile)
    }

    override fun events(): Flow<DetectorEvent> = flow {
        while (true) {
            checkUsable()
            val now0 = env.clock.elapsedMs()
            // Auto-upload pushes A3 once a second; when it is off (or pushes stop), poll 0x53 instead.
            if (lastStatusAtMs == Long.MIN_VALUE) lastStatusAtMs = now0
            if (now0 - lastStatusAtMs >= POLL_AFTER_MS && linkLock.tryLock()) {
                try {
                    polls++
                    transport.write(Kc761Protocol.encodeRead(Kc761Protocol.CMD_GET_STA, allocSync()))
                } finally { linkLock.unlock() }
                lastStatusAtMs = now0 - POLL_AFTER_MS + NOMINAL_INTERVAL_MS // next poll in ≥ 1 s if still nothing
            }
            val item = try {
                data.receiveWithin(NOMINAL_INTERVAL_MS) ?: continue
            } catch (e: ClosedReceiveChannelException) { checkUsable(); throw DetectorLinkLostException("closed") }
            val now = env.clock.elapsedMs()
            val wall = env.clock.wallMs()
            when (item) {
                is Item.Bad -> emit(DetectorEvent.LinkDiagnostic(now, wall, LinkDiagnosticKind.FRAME_DISCARDED, "KC761: ${item.reason}"))
                is Item.Status -> {
                    lastStatusAtMs = now
                    val s = item.s
                    val prev = lastStatus
                    lastStatus = s
                    val g = s.gamma
                    if (g.rawCps == null) {
                        emit(DetectorEvent.LinkDiagnostic(now, wall, LinkDiagnosticKind.INFO, "KC761: gamma channel off (active sensor ${s.activeSensor})"))
                    } else {
                        val st = stamper.stamp(1, now, wall).single()
                        emit(DetectorEvent.Reading(st.elapsedMs, st.wallMs, cps = g.rawCps.toDouble(), doseRateMicroSvH = g.doseEqRateMicroSvH))
                    }
                    if (prev == null || prev.batteryPct != s.batteryPct || prev.temperatureC != s.temperatureC) {
                        emit(DetectorEvent.Status(now, wall, batteryPct = s.batteryPct, temperatureC = s.temperatureC))
                    }
                }
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    override suspend fun <R> perform(command: DetectorCommand<R>): R = when (command) {
        is DetectorCommand.ReadSpectrum -> readSpectrum() as R
        DetectorCommand.ReadFirmwareInfo -> firmwareInfo() as R
        is DetectorCommand.ReadDiagnostics -> diagnostics() as R
        DetectorCommand.ReadSettingsSnapshot -> settingsSnapshot() as R
        else -> throw IllegalStateException("${command.name} reached perform() without capability")
    }

    private suspend fun readSpectrum(): DetectorSpectrum {
        val cal = calibration ?: throw DetectorProtocolException("KC761: no calibration")
        val counts = readSpectrumCounts()
        val (poly, err) = Kc761Protocol.gammaPolynomial(cal, counts.size)
        calibrationFitErrorKeV = err
        // Spectrum runtime of the gamma channel since its last clear, from a fresh device-info read.
        val runtime = runCatching {
            Kc761Protocol.parseDeviceInfo(readOne(Kc761Protocol.CMD_GET_DEVICE_INFO, Kc761Protocol.FLAG_DEVICE_INFO))
        }.getOrNull()?.also { info = it }?.cumulative?.first()?.spectrumRuntimeS ?: 0L
        return DetectorSpectrum(counts, runtime, poly, accumulated = false)
    }

    private fun sensorName(t: Int) = Kc761Protocol.SENSOR_NAMES[t] ?: "unknown (0x%02x)".format(t)

    private fun firmwareInfo(): FirmwareInfo {
        val i = info!!
        return FirmwareInfo(
            components = identity!!.firmware,
            details = listOf(
                DiagnosticEntry(DiagnosticKeys.HW_PRODUCT_NAME, "Model", i.modelName, raw = "${i.model}"),
                DiagnosticEntry("hw.revision", "Hardware version", i.hardwareText, raw = "${i.hardwareVersion}"),
            ),
            // The vendor's PC software (KCSDI) handles firmware; no documented BLE update path.
            updatePath = FirmwareUpdatePath.Unknown,
        )
    }

    private fun settingsSnapshot(): DeviceSettingsSnapshot {
        val values = LinkedHashMap<String, String>()
        lastStatus?.let {
            values["sensor_status"] = "0x%02x".format(it.sensorStatus)
            values["volume_status"] = "0x%02x".format(it.volumeStatus)
            values["led_screen_status"] = "0x%02x".format(it.ledScreenStatus)
            values["auto_upload"] = "${it.autoUpload}"
        }
        calibration?.let { c ->
            values["cal.factory_version"] = "${c.factoryVersion}"
            values["cal.custom_selected"] = "${c.customSelected}"
            values["cal.zoom"] = c.zoom.joinToString(";")
            values["cal.offset"] = c.offset.joinToString(";")
            values["cal.custom"] = "${c.custom}"
            values["cal.gamma"] = "${c.gammaLow} | ${c.gammaMiddle} | ${c.gammaHigh} @ ${c.node1},${c.node2}"
        }
        return DeviceSettingsSnapshot(identity!!, env.clock.wallMs(), values)
    }

    private suspend fun diagnostics(): DetectorDiagnostics {
        val id = identity!!
        val i = info!!
        val s = lastStatus
        val c = calibration
        val rssi = transport.readRssi()
        return DetectorDiagnostics(
            identity = id,
            sections = listOf(
                DiagnosticSection(DiagnosticSectionId.IDENTITY, listOf(
                    DiagnosticEntry(DiagnosticKeys.VENDOR, "Vendor", id.vendor),
                    DiagnosticEntry(DiagnosticKeys.MODEL, "Model", id.model, raw = "${i.model}"),
                    DiagnosticEntry(DiagnosticKeys.SERIAL, "Device ID", id.serial, sensitive = true),
                    DiagnosticEntry(DiagnosticKeys.DRIVER, "Driver", driverId),
                )),
                DiagnosticSection(DiagnosticSectionId.FIRMWARE, listOf(
                    DiagnosticEntry(DiagnosticKeys.FW_APPLICATION, "Firmware", i.firmwareText, raw = "${i.firmwareVersion}"),
                    DiagnosticEntry("fw.coprocessor", "Coprocessor firmware", i.coprocessorText, raw = "${i.coprocessorVersion}", noteKey = NoteKeys.ENCODING_UNVERIFIED,
                        note = "Two-digit values are shown as x.y (seen on one device); the manual says /100"),
                )),
                DiagnosticSection(DiagnosticSectionId.HARDWARE, listOf(
                    DiagnosticEntry("hw.revision", "Hardware version", i.hardwareText, raw = "${i.hardwareVersion}"),
                    DiagnosticEntry(DiagnosticKeys.HW_SENSOR, "Gamma sensor", sensorName(i.sensorTypes[0]), raw = "${i.sensorTypes[0]}"),
                    DiagnosticEntry("hw.sensor_neutron", "Neutron sensor", sensorName(i.sensorTypes[1]), raw = "${i.sensorTypes[1]}"),
                    DiagnosticEntry("hw.sensor_pin", "PIN sensor", sensorName(i.sensorTypes[2]), raw = "${i.sensorTypes[2]}"),
                    DiagnosticEntry(DiagnosticKeys.HW_SENSITIVITY, "Sensitivity (estimated)", "$ESTIMATED_CPS_PER_MICRO_SV_H", unit = "cps per µSv/h"),
                    DiagnosticEntry("hw.spectrum_runtime", "Gamma spectrum runtime", "${i.cumulative[0].spectrumRuntimeS}", unit = "s"),
                    DiagnosticEntry("hw.dose_runtime", "Gamma dose runtime", "${i.cumulative[0].doseRuntimeS}", unit = "s"),
                    DiagnosticEntry("hw.cumulative_dose_eq", "Gamma cumulative dose equivalent", "${i.cumulative[0].doseEq}",
                        noteKey = NoteKeys.MEANING_UNVERIFIED, note = "Unit disputed (manual: µSv in a table, mSv in the text)"),
                )),
                DiagnosticSection(DiagnosticSectionId.LIVE, listOfNotNull(
                    s?.let { DiagnosticEntry(DiagnosticKeys.LIVE_TEMPERATURE, "Temperature", "${it.temperatureC}", unit = "°C") },
                    s?.let { DiagnosticEntry("live.pressure", "Air pressure", "${it.pressureHpa}", unit = "hPa") },
                    s?.let { DiagnosticEntry("live.active_sensor", "Active sensor", listOf("gamma", "neutron", "PIN").getOrElse(it.activeSensor) { "?" }) },
                    s?.let { DiagnosticEntry("live.auto_upload", "Auto upload", "${it.autoUpload}") },
                    s?.let { DiagnosticEntry("live.device_time", "Device time (UTC epoch s)", "${it.deviceTimeEpochS}") },
                    s?.let { DiagnosticEntry(DiagnosticKeys.LIVE_STATUS_FLAGS, "Battery byte bit 7", "${it.batteryFlagBit7}", noteKey = NoteKeys.MEANING_UNVERIFIED) },
                    s?.let { DiagnosticEntry("live.volume_status", "Volume status", "0x%02x".format(it.volumeStatus)) },
                    s?.let { DiagnosticEntry("live.led_status", "LED/screen status", "0x%02x".format(it.ledScreenStatus)) },
                )),
                DiagnosticSection(DiagnosticSectionId.LINK, listOfNotNull(
                    if (transport.link is LinkProfile.BleGatt) DiagnosticEntry(DiagnosticKeys.LINK_MTU, "MTU", "${transport.mtu}") else null,
                    transport.peerAddress?.takeIf { transport.link !is LinkProfile.BleGatt }?.let { DiagnosticEntry("link.peer", "Peer", it) },
                    rssi?.let { DiagnosticEntry(DiagnosticKeys.LIVE_RSSI, "Signal (RSSI)", "$it", unit = "dBm") },
                    DiagnosticEntry("link.frames", "Frames", "$frames"),
                    DiagnosticEntry("link.discarded", "Discarded bytes", "$discardedBytes"),
                    DiagnosticEntry("link.pushed_status", "Pushed status frames", "$pushedStatus"),
                    DiagnosticEntry("link.status_polls", "Status polls", "$polls"),
                    DiagnosticEntry("link.pushed_spectrum", "Pushed spectrum fragments (unused)", "$pushedSpectrumFragments"),
                    DiagnosticEntry("link.stream_frames", "Pulse stream frames (unused)", "$streamFrames"),
                )),
                DiagnosticSection(DiagnosticSectionId.OTHER, listOfNotNull(
                    spectrumChannels?.let { DiagnosticEntry("spec.channels", "Spectrum channels", "$it") },
                    c?.let { DiagnosticEntry("cal.factory_version", "Calibration version", "${it.factoryVersion}") },
                    c?.let { DiagnosticEntry("cal.custom", "Custom energy calibration active", "${it.customSelected}") },
                    c?.takeIf { it.gammaPiecewise }?.let {
                        DiagnosticEntry("cal.fit_error", "Max deviation of the cubic refit", "%.2f".format(java.util.Locale.ROOT, calibrationFitErrorKeV), unit = "keV",
                            note = "Factory calibration has three segments; FieldTick uses one cubic fitted to them")
                    },
                )),
            ),
            firmware = firmwareInfo(), registers = null, configurationText = null, collectedAtWallMs = env.clock.wallMs(),
        )
    }

    companion object {
        const val FW_COPROCESSOR = "coprocessor"
        const val NOMINAL_INTERVAL_MS = 1_000L
        const val POLL_AFTER_MS = 2_000L
        const val REPLY_TIMEOUT_MS = 3_000L
        const val SPECTRUM_QUIET_MS = 1_000L
        const val SPECTRUM_TIMEOUT_MS = 10_000L
        const val DEFAULT_CHANNELS = 2048
        const val ESTIMATED_CPS_PER_MICRO_SV_H = 110.0
    }
}

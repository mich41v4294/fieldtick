package app.fieldtick.detector.raysid

import app.fieldtick.detector.BaseDetectorConnection
import app.fieldtick.detector.DetectorCommand
import app.fieldtick.detector.DetectorDiagnostics
import app.fieldtick.detector.DetectorEvent
import app.fieldtick.detector.DetectorIdentity
import app.fieldtick.detector.DetectorLinkLostException
import app.fieldtick.detector.DetectorRejectedException
import app.fieldtick.detector.DetectorSpectrum
import app.fieldtick.detector.DetectorTimeoutException
import app.fieldtick.detector.DetectorTransport
import app.fieldtick.detector.DeviceAlarmKind
import app.fieldtick.detector.DeviceAlarmSettings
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
import app.fieldtick.detector.raysid.RaysidProtocol.toHex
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
 * thread and routed: live data (CPS, status, dose, events, discards) to [events]; spectrum
 * fragments and meta to [DetectorCommand.ReadSpectrum]; settings (0x0A) and version (0x11) replies
 * to the commands waiting for them. Writes are serialised and spaced
 * [RaysidProtocol.MIN_WRITE_SPACING_MS] apart; the keep-alive ping runs while [events] is collected.
 *
 * Features resting on a single unconfirmed source (accumulated dose, the version frame, raw
 * reads) are only offered when [DriverEnvironment.experimentalFeatures] is set.
 */
class RaysidConnection(
    private val transport: DetectorTransport,
    env: DriverEnvironment,
    private val storageKey: (String) -> String,
) : BaseDetectorConnection(RaysidDriver.ID, env) {

    private val experimental = env.experimentalFeatures
    private val framer = RaysidFramer()
    /** Live frames; bounded so a connection nobody collects (handshake only, a stalled UI) can't grow without limit. */
    private val data = Channel<Any>(1024, BufferOverflow.DROP_OLDEST)
    private val spectrumFrames = Channel<ByteArray>(256, BufferOverflow.DROP_OLDEST)
    private val settingsReplies = Channel<RaysidProtocol.Settings>(Channel.CONFLATED)
    private val versionReplies = Channel<RaysidProtocol.VersionPacket>(Channel.CONFLATED)
    private val firstFrame = CompletableDeferred<Unit>()
    private val writeLock = Mutex()
    private val spectrumLock = Mutex()
    private val settingsLock = Mutex()
    private val stamper = ReadingStamper(RaysidProtocol.NOMINAL_INTERVAL_MS)
    @Volatile private var lastWriteMs = Long.MIN_VALUE / 2
    @Volatile private var activeTab = RaysidProtocol.TAB_CPS

    // state (written on the transport thread or the collector, read for commands and diagnostics)
    @Volatile private var lastStatus: RaysidProtocol.StatusPacket? = null
    @Volatile private var lastMeta: RaysidProtocol.MetaPacket? = null
    @Volatile private var lastCps: RaysidProtocol.CpsPacket? = null
    @Volatile private var lastSettings: RaysidProtocol.Settings? = null
    @Volatile private var lastVersion: RaysidProtocol.VersionPacket? = null
    @Volatile private var lastDose: RaysidProtocol.DosePacket? = null
    @Volatile private var lastDynamicLevels: Pair<Long, Long>? = null
    @Volatile private var lastEvent: RaysidProtocol.EventPacket? = null
    @Volatile private var batteryInTenths = false
    @Volatile private var lastPingMs = Long.MIN_VALUE / 2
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
                when (type) {
                    in RaysidProtocol.SPECTRUM_TYPES -> spectrumFrames.trySend(f)
                    RaysidProtocol.T_META -> { RaysidProtocol.parseMeta(f)?.let { lastMeta = it }; spectrumFrames.trySend(f) }
                    RaysidProtocol.T_SETTINGS -> RaysidProtocol.parseSettings(f)?.let { lastSettings = it; settingsReplies.trySend(it) }
                    RaysidProtocol.T_VERSION -> RaysidProtocol.parseVersion(f)?.let { lastVersion = it; versionReplies.trySend(it) }
                    RaysidProtocol.T_DYNAMIC_ALARM -> if (f.size >= 9) {
                        lastDynamicLevels = RaysidProtocol.unpackValue(RaysidProtocol.u16(f, 2)) to RaysidProtocol.unpackValue(RaysidProtocol.u16(f, 4))
                    }
                    else -> data.trySend(f)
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
        settingsReplies.close(e)
        versionReplies.close(e)
        firstFrame.completeExceptionally(e)
    }

    override suspend fun onClose() {
        data.close()
        spectrumFrames.close()
        settingsReplies.close()
        versionReplies.close()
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

    private suspend fun ping(tab: Int = activeTab) {
        send(RaysidProtocol.ping(tab, env.clock.wallMs() / 1000))
        lastPingMs = env.clock.elapsedMs()
    }

    /** Commands that wait for seconds keep the link alive themselves (events() may not be collected). */
    private suspend fun pingIfDue() {
        if (env.clock.elapsedMs() - lastPingMs >= RaysidProtocol.PING_INTERVAL_MS) ping()
    }

    private suspend fun <T> receive(ch: Channel<T>): T = try {
        ch.receive()
    } catch (e: ClosedReceiveChannelException) {
        checkUsable()
        throw DetectorLinkLostException("closed")
    }

    /**
     * `1B 01` → the settings block. The first reply after connecting may be lost (API.md §10),
     * so it asks twice before giving up.
     */
    private suspend fun readSettings(): RaysidProtocol.Settings = settingsLock.withLock {
        repeat(SETTINGS_ATTEMPTS) {
            while (settingsReplies.tryReceive().isSuccess) Unit
            send(RaysidProtocol.settingsRequest())
            withTimeoutOrNull(RaysidProtocol.SETTINGS_REPLY_TIMEOUT_MS) { receive(settingsReplies) }?.let { return it }
        }
        throw DetectorTimeoutException("Raysid: no settings block after $SETTINGS_ATTEMPTS requests")
    }

    private suspend fun readSettingsOrNull(): RaysidProtocol.Settings? = try {
        readSettings()
    } catch (e: DetectorTimeoutException) {
        env.log("Raysid: ${e.message}")
        null
    }

    // ---- handshake ---------------------------------------------------------------------------------

    override suspend fun doHandshake(): HandshakeResult {
        // Identity first: optional GATT reads that must not disturb the UART stream.
        dis = GattProfile.DEVICE_INFORMATION.mapNotNull { spec -> readString(spec.uuid)?.let { spec.uuid to it } }.toMap()
        gapName = readString(RaysidProtocol.GAP_DEVICE_NAME)

        // The manufacturer's minimal sequence: ping (main tab, real time) and the settings request.
        // raysid-app's fixed-time HELLO is not needed and would hand the device a 2023 clock.
        ping(RaysidProtocol.TAB_CPS)
        send(RaysidProtocol.settingsRequest())
        if (experimental) send(RaysidProtocol.versionRequest())
        withTimeoutOrNull(HANDSHAKE_TIMEOUT_MS) { firstFrame.await() }
            ?: run { checkUsable(); throw DetectorTimeoutException("Raysid: no valid frame within ${HANDSHAKE_TIMEOUT_MS} ms of the first ping") }

        val version = if (experimental) {
            lastVersion ?: withTimeoutOrNull(VERSION_TIMEOUT_MS) { receive(versionReplies) }
                ?: run { send(RaysidProtocol.versionRequest()); withTimeoutOrNull(VERSION_TIMEOUT_MS) { receive(versionReplies) } }
        } else {
            null
        }

        val serial = dis[DIS_SERIAL] ?: gapName?.let(::serialFromName) ?: RaysidDriver.UNKNOWN
        val identity = DetectorIdentity(
            driverId = driverId,
            vendor = RaysidDriver.VENDOR,
            model = dis[DIS_MODEL]?.takeIf { it.contains("raysid", ignoreCase = true) } ?: RaysidDriver.MODEL,
            serial = serial,
            firmware = firmwareComponents(version),
            hardwareRevision = dis[DIS_HARDWARE],
            storageKey = storageKey(serial),
            extra = buildMap {
                gapName?.let { put("gap_name", it) }
                put("serial_source", when {
                    dis[DIS_SERIAL] != null -> "device_information"
                    serial != RaysidDriver.UNKNOWN -> "gap_name"
                    else -> "none"
                })
                version?.deviceId?.let { put("device_id", it) }
            },
        )
        return HandshakeResult(identity, RaysidDriver.capabilities(experimental), RaysidDriver.DETECTOR_PROFILE)
    }

    /** Device Information names the detector maker/model (not only the Bluetooth module vendor). */
    private val disIsDetectorOwn: Boolean
        get() = listOfNotNull(dis[DIS_MANUFACTURER], dis[DIS_MODEL]).any { v -> DETECTOR_DIS_MARKERS.any { v.contains(it, ignoreCase = true) } }

    /**
     * Application firmware: the version frame (experimental), else the DIS firmware revision when
     * DIS itself names Raysid/IN-NEW, else "unknown". A DIS revision on a stock Microchip module
     * is the module's BLE firmware, kept as [FW_BLE_MODULE].
     */
    private fun firmwareComponents(version: RaysidProtocol.VersionPacket?): List<FirmwareComponent> = buildList {
        val fw = dis[DIS_FIRMWARE]
        val app = version?.version ?: fw?.takeIf { disIsDetectorOwn } ?: RaysidDriver.UNKNOWN
        add(FirmwareComponent(DetectorIdentity.FW_APPLICATION, app))
        if (fw != null && (version != null || !disIsDetectorOwn)) add(FirmwareComponent(FW_BLE_MODULE, fw))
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
                    map(receive(data))?.let { emit(it) }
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
                lastCps = c
                if (c.overload) {
                    overloads++
                    return DetectorEvent.LinkDiagnostic(now, wall, LinkDiagnosticKind.INFO, "Raysid overload flag set; values dropped")
                }
                if (c.cps == null) return null // a bars-only frame
                val s = stamper.stamp(1, now, wall).single()
                DetectorEvent.Reading(s.elapsedMs, s.wallMs, cps = c.cps, doseRateMicroSvH = c.doseRateMicroSvH, deviceFiltered = true)
            }
            RaysidProtocol.T_STATUS -> {
                val st = RaysidProtocol.parseStatus(f, batteryInTenths)
                    ?: return DetectorEvent.LinkDiagnostic(now, wall, LinkDiagnosticKind.FRAME_DISCARDED, "implausible status frame")
                if (st.batteryRaw > 100 && !batteryInTenths) {
                    // This firmware sends tenths of a percent (API.md §4.2): keep reading it that way, also below 10 %.
                    batteryInTenths = true
                    env.log("Raysid battery field is in tenths of a percent on this device")
                }
                lastStatus = st
                DetectorEvent.Status(now, wall, batteryPct = st.batteryPct, charging = st.charging, temperatureC = st.temperatureC)
            }
            RaysidProtocol.T_DOSE -> {
                val d = RaysidProtocol.parseDose(f)
                    ?: return DetectorEvent.LinkDiagnostic(now, wall, LinkDiagnosticKind.FRAME_DISCARDED, "implausible dose frame")
                lastDose = d
                if (experimental) DetectorEvent.Status(now, wall, accumulatedDoseMicroSv = d.doseMicroSv) else null
            }
            RaysidProtocol.T_EVENT -> {
                val e = RaysidProtocol.parseEvent(f)
                    ?: return DetectorEvent.LinkDiagnostic(now, wall, LinkDiagnosticKind.FRAME_DISCARDED, "implausible event frame")
                lastEvent = e
                if (e.state == RaysidProtocol.EVENT_START) deviceAlarm(now, wall, e)
                else DetectorEvent.LinkDiagnostic(now, wall, LinkDiagnosticKind.INFO, "Raysid alarm event state ${e.state} (${e.param})")
            }
            else -> DetectorEvent.LinkDiagnostic(now, wall, LinkDiagnosticKind.INFO, "unhandled Raysid frame 0x%02x".format(type))
        }
    }

    /**
     * 0x22 state 1: the device started an alarm event. The frame names neither alarm nor value
     * (API.md §8), so the kind comes from the last CPS frame against the known levels.
     */
    private fun deviceAlarm(now: Long, wall: Long, e: RaysidProtocol.EventPacket): DetectorEvent.DeviceAlarm {
        val c = lastCps
        val s = lastSettings
        if (c?.overload == true) return DetectorEvent.DeviceAlarm(now, wall, DeviceAlarmKind.COUNT_RATE, DetectorEvent.DeviceAlarm.OUT_OF_SCALE, null, e.state)
        val cps = c?.cps
        val dose = c?.doseRateMicroSvH
        val cpsOver = s != null && cps != null && s.alarm1On && s.alarm1LevelCps > 0 && cps >= s.alarm1LevelCps
        val doseOver = s != null && dose != null && s.alarm2On && s.alarm2LevelMicroRh > 0 && dose * 100 >= s.alarm2LevelMicroRh
        val kind = when {
            doseOver -> DeviceAlarmKind.DOSE_RATE
            cpsOver -> DeviceAlarmKind.COUNT_RATE
            s != null && s.alarm2On && !s.alarm1On -> DeviceAlarmKind.DOSE_RATE
            s != null && s.alarm1On && !s.alarm2On -> DeviceAlarmKind.COUNT_RATE
            else -> DeviceAlarmKind.OTHER
        }
        val value = when (kind) { DeviceAlarmKind.DOSE_RATE -> dose; DeviceAlarmKind.COUNT_RATE -> cps; else -> null }
        return DetectorEvent.DeviceAlarm(now, wall, kind, 1, value, e.state)
    }

    // ---- commands ----------------------------------------------------------------------------------

    @Suppress("UNCHECKED_CAST")
    override suspend fun <R> perform(command: DetectorCommand<R>): R = when (command) {
        is DetectorCommand.ReadSpectrum -> readSpectrum() as R
        DetectorCommand.ReadFirmwareInfo -> firmwareInfo() as R
        is DetectorCommand.ReadDiagnostics -> diagnostics(command.experimental) as R
        DetectorCommand.ReadSettingsSnapshot -> settingsSnapshot() as R
        DetectorCommand.ResetSpectrum -> resetSpectrum() as R
        DetectorCommand.ResetDose -> send(RaysidProtocol.doseReset()) as R
        is DetectorCommand.SetSoundEnabled -> setSound(command.on) as R
        is DetectorCommand.SetVibrationEnabled -> setVibration(command.on) as R
        DetectorCommand.ReadDeviceAlarms -> alarmsOf(readSettings()) as R
        is DetectorCommand.WriteDeviceAlarms -> writeAlarms(command.settings) as R
        // Everything else is not advertised, so BaseDetectorConnection already refused it.
        else -> throw IllegalStateException("${command.name} reached perform() without capability")
    }

    /**
     * `10 range` restarts the spectrum but also sets the input range, so the range is read from the
     * settings block first and sent back unchanged. Without a readable range nothing is sent.
     */
    private suspend fun resetSpectrum() {
        val before = readSettings()
        val range = before.energyRange
            ?: throw DetectorRejectedException("Raysid reports input range code ${before.energyRangeCode}; spectrum not restarted, so the range can't change")
        send(RaysidProtocol.spectrumRestart(range))
        val after = readSettingsOrNull()
        if (after != null && after.energyRangeCode != range.code) {
            env.log("Raysid: input range changed from ${range.code} to ${after.energyRangeCode} after the spectrum restart")
        }
    }

    /** Clicks on the buzzer and both alarm sounds (API.md §7.3, nullt3r; `03` also in Vit882's captures). */
    private suspend fun setSound(on: Boolean) {
        send(RaysidProtocol.flag(RaysidProtocol.C_TICK_BUZZER, on))
        send(RaysidProtocol.flag(RaysidProtocol.C_ALARM1_SOUND, on))
        send(RaysidProtocol.flag(RaysidProtocol.C_ALARM2_SOUND, on))
    }

    /** Alarm vibration of both alarms. Per-click vibration (`04`) is left alone. */
    private suspend fun setVibration(on: Boolean) {
        send(RaysidProtocol.flag(RaysidProtocol.C_ALARM1_VIBRATION, on))
        send(RaysidProtocol.flag(RaysidProtocol.C_ALARM2_VIBRATION, on))
    }

    private fun alarmsOf(s: RaysidProtocol.Settings) = DeviceAlarmSettings(
        doseRateLevelsMicroSvH = listOf(s.alarm2LevelMicroRh / 100.0),
        countRateLevelsCps = listOf(s.alarm1LevelCps.toDouble()),
        soundOn = s.alarm1Sound || s.alarm2Sound,
        vibrationOn = s.alarm1Vibration || s.alarm2Vibration,
        countRateAlarmOn = s.alarm1On,
        doseRateAlarmOn = s.alarm2On,
    )

    /**
     * Raysid has one level per quantity (alarm 1 = cps, alarm 2 = µR/h); level 0 means "Dynamic".
     * Extra levels are ignored (the first one is written). Returns the settings as read back.
     */
    private suspend fun writeAlarms(s: DeviceAlarmSettings): DeviceAlarmSettings {
        require(s.doseLevelsMicroSv.isNullOrEmpty()) { "Raysid has no accumulated-dose alarm" }
        require(s.soundSources == null && s.vibrationSources == null) { "Raysid alert sources are not supported" }
        val cpsLevel = s.countRateLevelsCps?.firstOrNull()?.let { level(it, 1.0) }
        val doseLevel = s.doseRateLevelsMicroSvH?.firstOrNull()?.let { level(it, 100.0) }
        if ((s.countRateLevelsCps?.size ?: 0) > 1 || (s.doseRateLevelsMicroSvH?.size ?: 0) > 1) {
            env.log("Raysid has one alarm level per quantity; only the first level was written")
        }
        cpsLevel?.let { send(RaysidProtocol.word(RaysidProtocol.C_ALARM1_LEVEL, it)) }
        doseLevel?.let { send(RaysidProtocol.word(RaysidProtocol.C_ALARM2_LEVEL, it)) }
        s.countRateAlarmOn?.let { send(RaysidProtocol.flag(RaysidProtocol.C_ALARM1_ENABLE, it)) }
        s.doseRateAlarmOn?.let { send(RaysidProtocol.flag(RaysidProtocol.C_ALARM2_ENABLE, it)) }
        s.soundOn?.let {
            send(RaysidProtocol.flag(RaysidProtocol.C_ALARM1_SOUND, it))
            send(RaysidProtocol.flag(RaysidProtocol.C_ALARM2_SOUND, it))
        }
        s.vibrationOn?.let { setVibration(it) }
        return alarmsOf(readSettings())
    }

    /** App units × [scale] → the device's u16 (cps, µR/h). */
    private fun level(v: Double, scale: Double): Int {
        require(v.isFinite() && v >= 0) { "alarm level $v" }
        val raw = Math.round(v * scale)
        require(raw <= 0xFFFF) { "alarm level $v above the device maximum ${0xFFFF / scale}" }
        return raw.toInt()
    }

    /**
     * Reads the input range (for the calibration), switches the device to its spectrum tab,
     * requests channels 0–1799 and merges the fragments until every channel is covered at full
     * resolution, or every channel is covered at a coarser resolution and nothing arrived for
     * [SPECTRUM_IDLE_MS], or [SPECTRUM_TIMEOUT_MS] passes (then what arrived is returned; nothing
     * at all is a timeout). Switches back to the main tab afterwards.
     */
    private suspend fun readSpectrum(): DetectorSpectrum = spectrumLock.withLock {
        val range = (readSettingsOrNull() ?: lastSettings)?.energyRange
            ?: RaysidProtocol.EnergyRange.LOW.also { env.log("Raysid: input range unknown, calibrating for the default ${it.maxKeV.toInt()} keV range") }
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
                val idle = if (asm.coveredChannels == asm.channels) minOf(remaining, SPECTRUM_IDLE_MS) else remaining
                val waitStart = env.clock.elapsedMs()
                var f: ByteArray? = null
                while (f == null && env.clock.elapsedMs() - waitStart < idle) {
                    pingIfDue()
                    val left = idle - (env.clock.elapsedMs() - waitStart)
                    f = withTimeoutOrNull(minOf(left, RaysidProtocol.PING_INTERVAL_MS)) { receive(spectrumFrames) }
                }
                RaysidProtocol.parseSpectrum(f ?: break)?.let(asm::apply)
            }
        } finally {
            activeTab = RaysidProtocol.TAB_CPS
        }
        ping(RaysidProtocol.TAB_CPS)
        if (asm.coveredChannels == 0) throw DetectorTimeoutException("Raysid: no spectrum fragments within ${SPECTRUM_TIMEOUT_MS} ms")
        if (!asm.complete) env.log("Raysid spectrum incomplete: ${asm.coveredChannels}/${asm.channels} channels, coarsest ÷${asm.coarsestDivisor}")
        val ch239 = RaysidCalibration.ch239Of(lastStatus)
        DetectorSpectrum(
            counts = asm.counts(),
            durationS = lastMeta?.liveTimeS?.toLong() ?: 0L,
            calibration = RaysidCalibration.polynomial(range, ch239),
            accumulated = false,
            energyTableKeV = RaysidCalibration.table(range, ch239),
        )
    }

    private fun firmwareInfo(): FirmwareInfo {
        val v = lastVersion?.takeIf { experimental }
        return FirmwareInfo(
            components = identity!!.firmware,
            details = listOf(
                DiagnosticEntry(
                    "fw.source", "Version source",
                    when {
                        v != null -> "version frame 0x11 (experimental)"
                        dis[DIS_FIRMWARE] != null && disIsDetectorOwn -> "Device Information Service"
                        dis[DIS_FIRMWARE] != null -> "not reported (Device Information describes the Bluetooth module)"
                        else -> "not reported over Bluetooth"
                    },
                    note = "The version frame (reply to 1F 00) is decoded with one source's layout and only read when experimental features are on. " +
                        "A Device Information firmware revision may describe the Bluetooth module.",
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
    }

    private suspend fun diagnostics(withExperimental: Boolean): DetectorDiagnostics {
        val id = identity!!
        val rssi = try { transport.readRssi() } catch (e: CancellationException) { throw e } catch (e: Throwable) { null }
        val settings = readSettingsOrNull() ?: lastSettings
        val st = lastStatus
        val meta = lastMeta
        val p = RaysidDriver.DETECTOR_PROFILE
        val sections = mutableListOf(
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
                settings?.let { s ->
                    add(DiagnosticEntry("hw.input_range", "Input range", s.energyRange?.let { "${it.maxKeV.toInt()} keV" } ?: "unknown", raw = "${s.energyRangeCode}"))
                    add(DiagnosticEntry("hw.averaging", "Sensitivity/Accuracy averaging", "${s.averaging}"))
                    add(DiagnosticEntry("hw.spectrum_points", "Channels per spectrum point", if (s.spectrumDetalization == 0) "auto" else "${s.spectrumDetalization}"))
                }
            }),
            DiagnosticSection(DiagnosticSectionId.LIVE, buildList {
                st?.let { s ->
                    add(DiagnosticEntry(DiagnosticKeys.LIVE_TEMPERATURE, "Temperature", "%.1f".format(s.temperatureC), unit = "°C"))
                    add(DiagnosticEntry("live.battery", "Battery", "${s.batteryPct}", unit = "%"))
                    s.charging?.let { add(DiagnosticEntry("live.charging", "Charging", "$it")) }
                    s.ch239?.let { add(DiagnosticEntry("live.ch239", "239 keV line channel", "$it", note = "Calibration reference (LuRaCs CH239, nullt3r channelTh)")) }
                    s.avgCh239?.let { add(DiagnosticEntry("live.avg_ch239", "239 keV line channel (average)", "%.2f".format(it), noteKey = NoteKeys.ENCODING_UNVERIFIED)) }
                    s.stateFlags?.let { add(DiagnosticEntry(DiagnosticKeys.LIVE_STATUS_FLAGS, "State flags", "0x%02x".format(it),
                        note = "bit 0 temperature OK, bit 1 spectrum full, bit 2 spectrum stopped")) }
                    s.uartErrors?.let { add(DiagnosticEntry("live.uart_errors", "UART errors", "$it", noteKey = NoteKeys.MEANING_UNVERIFIED)) }
                }
                lastCps?.flags?.let { add(DiagnosticEntry("live.cps_flags", "Measurement flags", "0x%02x".format(it),
                    note = "bit 0 overload, 1 signal fault, 2 temperature, 3 battery")) }
                add(DiagnosticEntry("live.overloads", "Overload frames", "$overloads"))
                settings?.let { s ->
                    add(DiagnosticEntry("live.alarm1", "Count-rate alarm", if (s.alarm1On) levelText(s.alarm1LevelCps, "cps") else "off"))
                    add(DiagnosticEntry("live.alarm2", "Dose-rate alarm", if (s.alarm2On) levelText(s.alarm2LevelMicroRh, "µR/h") else "off"))
                }
                rssi?.let { add(DiagnosticEntry(DiagnosticKeys.LIVE_RSSI, "Signal (RSSI)", "$it", unit = "dBm")) }
            }),
            DiagnosticSection(DiagnosticSectionId.LINK, listOf(
                DiagnosticEntry(DiagnosticKeys.LINK_MTU, "MTU", "${transport.mtu}"),
                DiagnosticEntry("link.discarded", "Discarded bytes", "$discardedBytes"),
                DiagnosticEntry("link.delimiters", "Inter-frame bytes", "${framer.delimiterBytes}",
                    raw = framer.lastDelimiter?.let { "0x%02x".format(it) }),
                DiagnosticEntry("link.frames", "Frames by type",
                    frameCounts.entries.sortedBy { it.key }.joinToString { "0x%02x=%d".format(it.key, it.value) }.ifEmpty { "-" }),
            )),
            DiagnosticSection(DiagnosticSectionId.DATA_BUFFER, listOfNotNull(
                meta?.let { DiagnosticEntry("buf.spectrum_counts", "Spectrum counts (device)", "${it.spectrumCounts}") },
                meta?.let { DiagnosticEntry("buf.spectrum_time", "Spectrum live time (device)", "%.0f".format(it.liveTimeS), unit = "s") },
                meta?.let { DiagnosticEntry("buf.high_energy_counts", "Counts above range", "${it.highEnergyCounts}") },
            )),
        )
        if (withExperimental && experimental) {
            sections += DiagnosticSection(DiagnosticSectionId.EXPERIMENTAL, listOfNotNull(
                settings?.let { DiagnosticEntry("exp.settings_raw", "Settings block 0x0A", it.raw.toHex(), noteKey = NoteKeys.RAW_INDEX) },
                lastVersion?.let { DiagnosticEntry("exp.version", "Version frame 0x11", it.version, raw = it.deviceId, noteKey = NoteKeys.ENCODING_UNVERIFIED) },
                lastDose?.let { DiagnosticEntry("exp.dose", "Accumulated dose (0x06)", "%.4f".format(it.doseMicroSv), unit = "µSv",
                    raw = "sum=${it.sum} s=${it.seconds}",
                    note = "Scale per the manufacturer (µR = sum/3600); nullt3r's reading would give %.4f µSv.".format(it.doseMicroSvAlternative),
                    noteKey = NoteKeys.ENCODING_UNVERIFIED) },
                lastDynamicLevels?.let { (c, d) -> DiagnosticEntry("exp.dynamic_levels", "Dynamic alarm thresholds (0x03, unpacked)", "cps=$c dose=$d", noteKey = NoteKeys.ENCODING_UNVERIFIED) },
                lastCps?.fields?.takeIf { it.isNotEmpty() }?.let { f -> DiagnosticEntry("exp.cps_fields", "CPS frame blocks (unpacked)", f.entries.joinToString { "${it.key}=${it.value}" }, noteKey = NoteKeys.RAW_INDEX) },
                lastEvent?.let { DiagnosticEntry("exp.event", "Last alarm event (0x22)", "state ${it.state}, param ${it.param}") },
                meta?.let { DiagnosticEntry("exp.meta_dose", "Spectrum average dose rate (0x01)", "%.4f".format(it.avgDoseRateMicroSvH), unit = "µSv/h", noteKey = NoteKeys.ENCODING_UNVERIFIED) },
            ))
        }
        return DetectorDiagnostics(
            identity = id,
            sections = sections,
            firmware = firmwareInfo(), registers = null, configurationText = null, collectedAtWallMs = env.clock.wallMs(),
        )
    }

    private fun levelText(v: Int, unit: String) = if (v == 0) "Dynamic" else "$v $unit"

    /** The settings block (when readable) plus identity-level facts, for the before/after-update snapshot. */
    private suspend fun settingsSnapshot(): DeviceSettingsSnapshot {
        val s = readSettingsOrNull()
        return DeviceSettingsSnapshot(
            identity = identity!!,
            takenAtWallMs = env.clock.wallMs(),
            values = buildMap {
                s?.let {
                    put("input_range", "${it.energyRangeCode}")
                    put("averaging", "${it.averaging}")
                    put("spectrum_points", "${it.spectrumDetalization}")
                    put("ticks_scale", "${it.ticksScale}")
                    put("ticks_buzzer", "${it.tickBuzzer}")
                    put("alarm_bits", "0x%02x".format(it.alarmBits))
                    put("alarm1_level_cps", "${it.alarm1LevelCps}")
                    put("alarm2_level_uR_h", "${it.alarm2LevelMicroRh}")
                    put("ble_mode", "${it.advertisingMode}")
                }
                dis.forEach { (uuid, v) -> put("dis.${"%04x".format((uuid.mostSignificantBits ushr 32).toInt() and 0xFFFF)}", v) }
            },
        )
    }

    companion object {
        const val HANDSHAKE_TIMEOUT_MS = 5_000L
        const val VERSION_TIMEOUT_MS = 600L
        const val SETTINGS_ATTEMPTS = 2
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

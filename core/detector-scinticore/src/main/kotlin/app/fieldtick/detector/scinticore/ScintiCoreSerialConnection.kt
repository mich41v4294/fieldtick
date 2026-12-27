package app.fieldtick.detector.scinticore

import app.fieldtick.detector.BaseDetectorConnection
import app.fieldtick.detector.Capabilities
import app.fieldtick.detector.Capability
import app.fieldtick.detector.Channel as LinkChannel
import app.fieldtick.detector.DetectorCommand
import app.fieldtick.detector.DetectorDiagnostics
import app.fieldtick.detector.DetectorEvent
import app.fieldtick.detector.DetectorException
import app.fieldtick.detector.DetectorIdentity
import app.fieldtick.detector.DetectorLinkLostException
import app.fieldtick.detector.DetectorProfile
import app.fieldtick.detector.DetectorProtocolException
import app.fieldtick.detector.DetectorRejectedException
import app.fieldtick.detector.DetectorSpectrum
import app.fieldtick.detector.DetectorSettings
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
import app.fieldtick.detector.PlannedField
import app.fieldtick.detector.ReadingStamper
import app.fieldtick.detector.RestoreFieldResult
import app.fieldtick.detector.RestoreReport
import app.fieldtick.detector.RestoreStatus
import app.fieldtick.detector.SettingKeys
import app.fieldtick.detector.SettingVerifyException
import app.fieldtick.detector.SettingsRestore
import app.fieldtick.detector.SpectrumInfo
import app.fieldtick.detector.TransportEvent
import app.fieldtick.detector.framing.FramerOutput
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** A well-framed DPU reply whose payload the driver refuses (non-finite/absurd value); the link itself is fine. */
class ScintiCoreInvalidPayloadException(val command: String) :
    DetectorException("ScintiCore DPU: \$$command reply carried an invalid payload")

/**
 * ScintiCore DPU (RP2040) connected directly over USB serial — without the WIM — speaking the
 * binary `$CMD` protocol on its UART0 (115200 8N1, little-endian; see [ScintiCoreProtocol]).
 *
 * Poll device: 1 Hz `$RCS` (counts in the last 1-second window) + `$RDS` (device-computed µSv/h),
 * `$RDT` every 5 s, spectra as 32 × 128-channel `$RHB` blocks, `$SCH` clear, and the DPU's own
 * configuration: buzzer/vibrator (`$SPS`), hardware click output (`$RCE`/`$SCE`), indicator divider
 * (`$RID`/`$SID`) and linear energy calibration (`$REO`/`$SEO`, `$REM`/`$SEM`).
 *
 * The DPU answers every command with a matching header, so replies are matched by header, not by
 * sequence. Standard-frame and bulk checksums are *not* enforced (firmware v0.1 computes them over
 * stale bytes); mismatches are counted for diagnostics. Framing and payload validation still reject
 * malformed frames.
 * Not implemented on purpose: `$SBR` (a baud switch would desynchronise the open transport),
 * `$SED` (raw EEPROM writes are a provisioning tool; calibration goes through the verified
 * `$SEO`/`$SEM` path) and the ASCII USB-C debug CLI (a different interface entirely).
 */
class ScintiCoreSerialConnection(
    private val transport: DetectorTransport,
    env: DriverEnvironment,
    private val storageKey: (String) -> String,
) : BaseDetectorConnection(ScintiCoreDriver.ID, env) {

    private sealed interface SerialInbound {
        data class Bad(val reason: String) : SerialInbound
        data class Unsolicited(val response: ScintiCoreProtocol.Response) : SerialInbound
    }

    private val framer = ScintiCoreFrameFramer()
    private val replies = Channel<ScintiCoreProtocol.Response>(Channel.UNLIMITED)
    private val data = Channel<SerialInbound>(Channel.UNLIMITED)
    private val commandLock = Mutex()
    private val stamper = ReadingStamper(ScintiCoreCommon.NOMINAL_INTERVAL_MS)

    @Volatile private var discardedBytes = 0
    @Volatile private var checksumMismatches = 0
    @Volatile private var checksumRejected = 0
    @Volatile private var polls = 0
    private var consecutiveInvalidDose = 0
    @Volatile private var lastCps: Int? = null
    @Volatile private var lastDoseMicroSvH: Double? = null
    @Volatile private var lastTemperatureC: Double? = null
    @Volatile private var detectorHead: ScintiCoreProtocol.DetectorHead? = null
    @Volatile private var energyOffset: ScintiCoreProtocol.EnergyOffset? = null
    @Volatile private var energyMult: ScintiCoreProtocol.EnergyMultiplier? = null
    @Volatile private var peripherals: ScintiCoreProtocol.PeripheralState? = null
    @Volatile private var clickOutput: ScintiCoreProtocol.ClickOutput? = null
    @Volatile private var divider: ScintiCoreProtocol.IndicatorDivider? = null
    @Volatile private var biasSetpointUv: Long? = null
    @Volatile private var biasMeasuredUv: Long? = null
    @Volatile private var interruptLevel: Int? = null
    @Volatile private var energyRate: Long? = null
    private var accumulationStartMs = 0L

    /** Informational handshake reads that failed (degraded, surfaced in diagnostics). */
    private val degradedReads = mutableListOf<String>()

    init {
        transport.setInboundHandler { p ->
            if (p.channel !is LinkChannel.Stream) return@setInboundHandler
            for (out in framer.feed(p.bytes)) when (out) {
                is FramerOutput.Frame -> handleFrame(out.bytes)
                is FramerOutput.Discarded -> {
                    discardedBytes += out.bytes.size
                    data.trySend(SerialInbound.Bad(out.reason))
                }
            }
        }
        transport.setLinkListener { ev ->
            when (ev) {
                is TransportEvent.Disconnected -> abort("link lost: ${ev.reason}")
                is TransportEvent.Detached -> abort("detached: ${ev.reason}")
                is TransportEvent.PermissionLost -> abort("permission lost: ${ev.reason}")
                is TransportEvent.BlockedWhileLocked -> abort(ev.reason)
                is TransportEvent.MtuChanged -> Unit
            }
        }
    }

    private fun handleFrame(frame: ByteArray) {
        val cmd = ScintiCoreProtocol.headerOf(frame)
        if (cmd == null) {
            discardedBytes += frame.size
            data.trySend(SerialInbound.Bad("undecodable frame"))
            return
        }
        val chkOk = ScintiCoreProtocol.checksumValid(frame)
        if (!chkOk) checksumMismatches++
        val resp = ScintiCoreProtocol.parseResponse(frame)
        when {
            resp == null -> {
                if (cmd == ScintiCoreProtocol.CMD_RHB) checksumRejected++
                data.trySend(SerialInbound.Bad("bad \$$cmd payload"))
                // Wake the request waiting for this header now (it fails with a typed rejection) instead of
                // letting it sit out its whole timeout.
                replies.trySend(ScintiCoreProtocol.InvalidPayload(cmd))
            }
            // Firmware v0.1 can emit an unreliable checksum for bulk frames too. The framer has
            // already validated the header and terminator; retain the payload and expose the
            // mismatch in diagnostics instead of timing out every serial spectrum read.
            else -> replies.trySend(resp)
        }
    }

    override fun onAbort(reason: String) {
        val e = DetectorLinkLostException(reason)
        replies.close(e)
        data.close(e)
    }

    override suspend fun onClose() {
        replies.close()
        data.close()
    }

    // ---- request/reply ------------------------------------------------------------------------------------------

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun <T> Channel<T>.receiveWithin(ms: Long): T? = select {
        onReceive { it }
        onTimeout(ms) { null }
    }

    /** A reply was waited out: it may still arrive and (a `$RHB` block has no index) be read as the next read's answer. */
    @Volatile private var replyOutstanding = false

    /** Discards a late reply: waits until the replies have been quiet for a moment (bounded). Caller holds [commandLock]. */
    private suspend fun quiesce() {
        val until = env.clock.elapsedMs() + QUIET_MAX_MS
        while (env.clock.elapsedMs() < until) {
            try {
                replies.receiveWithin(QUIET_MS) ?: break
            } catch (e: ClosedReceiveChannelException) {
                break
            }
        }
        replyOutstanding = false
    }

    /** Sends one request and waits for the reply with the same header. Caller holds [commandLock]. */
    private suspend fun requestLocked(
        cmd: String,
        payload: ByteArray = ByteArray(0),
        timeoutMs: Long = ScintiCoreCommon.REPLY_TIMEOUT_MS,
    ): ScintiCoreProtocol.Response {
        if (replyOutstanding) quiesce()
        while (replies.tryReceive().isSuccess) Unit // drop stale replies
        transport.write(ScintiCoreProtocol.encodeRequest(cmd, payload), LinkChannel.Stream)
        val r = withTimeoutOrNull(timeoutMs) {
            var resp: ScintiCoreProtocol.Response
            do {
                resp = try {
                    replies.receive()
                } catch (e: ClosedReceiveChannelException) {
                    throw DetectorLinkLostException("closed")
                }
            } while (resp.command != cmd && resp.command != ScintiCoreProtocol.CMD_ERR)
            resp
        } ?: run {
            replyOutstanding = true
            throw DetectorTimeoutException("ScintiCore DPU: no reply to \$$cmd within ${timeoutMs} ms")
        }
        if (r.command == ScintiCoreProtocol.CMD_ERR) {
            throw DetectorProtocolException("ScintiCore DPU: \$ERR — \$$cmd is not supported by this firmware")
        }
        if (r is ScintiCoreProtocol.InvalidPayload) throw ScintiCoreInvalidPayloadException(cmd)
        return r
    }

    private suspend fun request(
        cmd: String,
        payload: ByteArray = ByteArray(0),
        timeoutMs: Long = ScintiCoreCommon.REPLY_TIMEOUT_MS,
    ): ScintiCoreProtocol.Response = commandLock.withLock { requestLocked(cmd, payload, timeoutMs) }

    /**
     * Informational handshake read: a failure degrades the session (the field stays null and the
     * command is recorded in [degradedReads], surfaced in diagnostics) instead of failing the
     * whole connection — the protocol has already been proven by the `$RUS` ping. Only for reads
     * nothing else depends on; [DetectorLinkLostException] still propagates.
     */
    private suspend inline fun <reified T : ScintiCoreProtocol.Response> bestEffort(cmd: String): T? =
        try {
            request(cmd).expect<T>(cmd)
        } catch (e: DetectorLinkLostException) {
            throw e
        } catch (e: DetectorException) {
            degradedReads += cmd
            null
        }

    private inline fun <reified T : ScintiCoreProtocol.Response> ScintiCoreProtocol.Response.expect(cmd: String): T {
        if (this !is T) throw DetectorProtocolException("ScintiCore DPU: unexpected \$$cmd reply ${this::class.simpleName}")
        return this
    }

    // ---- handshake ------------------------------------------------------------------------------------------------

    override suspend fun doHandshake(): HandshakeResult {
        // Ping with retries: right after the port opens the DPU may still be settling.
        var lastError: Throwable? = null
        var alive = false
        for (attempt in 1..3) {
            try {
                request(ScintiCoreProtocol.CMD_RUS, timeoutMs = ScintiCoreCommon.READ_TIMEOUT_MS)
                alive = true
                break
            } catch (e: DetectorTimeoutException) {
                lastError = e
            } catch (e: DetectorProtocolException) {
                // $ERR or garbage: the DPU's RX ISR blocks until 15 bytes follow a '$', so a partial frame
                // left by an earlier session swallows the start of our ping and mis-parses it. The next
                // attempt is aligned again — retry instead of failing the connection.
                lastError = e
            }
        }
        if (!alive) {
            if (lastError is DetectorProtocolException) {
                throw DetectorProtocolException(
                    "ScintiCore DPU: answered \$ERR to \$RUS three times — this is not a ScintiCore DPU, or its firmware is too old", lastError
                )
            }
            throw DetectorTimeoutException(
                "ScintiCore DPU: no \$RUS reply after 3 attempts — check the wiring: the binary protocol lives " +
                    "on the DPU's UART0 (FPC2 / RS-485 board), not on its USB-C port (ASCII debug CLI)", lastError
            )
        }

        // $RST (detector head), $RCE (click output) and $RID (indicator divider) are informational:
        // a firmware that does not answer them degrades the session, it does not break it. $REO/$REM
        // (calibration) and $RPS (peripherals) stay strict — spectrum reporting, settings read-back
        // and verified writes depend on them.
        detectorHead = bestEffort(ScintiCoreProtocol.CMD_RST)
        energyOffset = request(ScintiCoreProtocol.CMD_REO).expect<ScintiCoreProtocol.EnergyOffset>(ScintiCoreProtocol.CMD_REO)
        energyMult = request(ScintiCoreProtocol.CMD_REM).expect<ScintiCoreProtocol.EnergyMultiplier>(ScintiCoreProtocol.CMD_REM)
        peripherals = request(ScintiCoreProtocol.CMD_RPS).expect<ScintiCoreProtocol.PeripheralState>(ScintiCoreProtocol.CMD_RPS)
        clickOutput = bestEffort(ScintiCoreProtocol.CMD_RCE)
        divider = bestEffort(ScintiCoreProtocol.CMD_RID)
        accumulationStartMs = env.clock.elapsedMs()

        val serial = transport.peerAddress?.trim()?.ifEmpty { null } ?: "DPU-UART"
        val identity = DetectorIdentity(
            driverId = driverId,
            vendor = ScintiCoreCommon.VENDOR,
            model = ScintiCoreCommon.MODEL,
            serial = serial,
            firmware = listOf(FirmwareComponent(DetectorIdentity.FW_APPLICATION, ScintiCoreCommon.FIRMWARE_UNREPORTED)),
            hardwareRevision = null,
            storageKey = storageKey(serial),
            extra = buildMap {
                put("link", "USB serial (DPU UART)")
                detectorHead?.let { put("detector_head", it.name) }
            },
        )
        val caps = Capabilities(
            supported = setOf(
                Capability.LIVE_COUNT_RATE, Capability.DOSE_RATE, Capability.INTERVAL_COUNTS, Capability.TEMPERATURE,
                Capability.SPECTRUM, Capability.SPECTRUM_ACCUMULATED, Capability.SPECTRUM_RESET,
                Capability.SOUND_CONTROL, Capability.VIBRATION_CONTROL,
                Capability.SETTINGS_BACKUP, Capability.ENERGY_CALIBRATION_WRITE,
                Capability.DIAGNOSTICS, Capability.FIRMWARE_INFO,
            ),
            nominalReadingIntervalMs = ScintiCoreCommon.NOMINAL_INTERVAL_MS,
            spectrum = SpectrumInfo(channels = ScintiCoreProtocol.CHANNELS, calibrationDegree = 1),
        )
        val profile = DetectorProfile(
            cpsPerMicroSvH = ScintiCoreCommon.CPS_PER_MICRO_SV_H,
            sensor = detectorHead?.name,
            channels = ScintiCoreProtocol.CHANNELS,
            source = "Detector head from the SiPM carrier EEPROM (\$RST); placeholder sensitivity — the DPU applies its own EEPROM coefficients to report µSv/h",
        )
        return HandshakeResult(identity, caps, profile)
    }

    // ---- event stream (1 Hz polling) ---------------------------------------------------------------------------------

    override fun events(): Flow<DetectorEvent> = flow {
        var nextPollMs = 0L
        var nextTempMs = 0L
        while (true) {
            checkUsable()
            // Framer/link diagnostics, non-blocking.
            while (true) {
                val item = data.tryReceive().getOrNull() ?: break
                drainInbound(item)?.let { emit(it) }
            }
            val now = env.clock.elapsedMs()
            if (now < nextPollMs) {
                val item = try {
                    data.receiveWithin(nextPollMs - now)
                } catch (e: ClosedReceiveChannelException) {
                    checkUsable()
                    throw DetectorLinkLostException("closed")
                }
                if (item != null) {
                    drainInbound(item)?.let { emit(it) }
                    continue
                }
            }
            // 1 Hz poll: counts + device dose rate; every 5 s the temperature.
            val pollAt = env.clock.elapsedMs()
            val wall = env.clock.wallMs()
            nextPollMs = pollAt + ScintiCoreCommon.NOMINAL_INTERVAL_MS
            polls++
            var cps: Int? = null
            var dose: Double? = null
            try {
                cps = request(ScintiCoreProtocol.CMD_RCS).expect<ScintiCoreProtocol.CountsPerSecond>(ScintiCoreProtocol.CMD_RCS).counts
            } catch (e: DetectorException) {
                if (e is DetectorLinkLostException) throw e
                emit(DetectorEvent.LinkDiagnostic(pollAt, wall, LinkDiagnosticKind.POLL_FAILED, "\$RCS failed: ${e.message}"))
            }
            if (cps != null) {
                try {
                    dose = request(ScintiCoreProtocol.CMD_RDS).expect<ScintiCoreProtocol.EquivalentDoseRate>(ScintiCoreProtocol.CMD_RDS).microSvPerHour
                    consecutiveInvalidDose = 0
                } catch (e: DetectorException) {
                    if (e is DetectorLinkLostException) throw e
                    if (e is ScintiCoreInvalidPayloadException) {
                        // The firmware has no rejection signal; a NaN/absurd $RDS (blank or corrupt EEPROM dose
                        // coefficient) just means no dose this second. Report it once per streak, not every second.
                        if (++consecutiveInvalidDose == INVALID_DOSE_DIAGNOSTIC_AFTER) {
                            emit(
                                DetectorEvent.LinkDiagnostic(
                                    pollAt, wall, LinkDiagnosticKind.POLL_FAILED,
                                    "\$RDS: the detector keeps reporting an invalid dose rate — its dose coefficient may be unprogrammed",
                                )
                            )
                        }
                    } else {
                        emit(DetectorEvent.LinkDiagnostic(pollAt, wall, LinkDiagnosticKind.POLL_FAILED, "\$RDS failed: ${e.message}"))
                    }
                }
            }
            if (cps != null) {
                lastCps = cps
                lastDoseMicroSvH = dose
                val s = stamper.stamp(1, env.clock.elapsedMs(), wall).single()
                // $RCS is the exact count total of the DPU's last 1-second window.
                emit(
                    DetectorEvent.Reading(
                        s.elapsedMs, s.wallMs,
                        cps = cps.toDouble(),
                        doseRateMicroSvH = dose,
                        counts = cps.toLong(),
                        intervalMs = ScintiCoreCommon.NOMINAL_INTERVAL_MS,
                    )
                )
            }
            if (env.clock.elapsedMs() >= nextTempMs) {
                val tempAt = env.clock.elapsedMs()
                nextTempMs = tempAt + 5 * ScintiCoreCommon.NOMINAL_INTERVAL_MS
                try {
                    val t = request(ScintiCoreProtocol.CMD_RDT).expect<ScintiCoreProtocol.Temperature>(ScintiCoreProtocol.CMD_RDT).celsius
                    lastTemperatureC = t
                    emit(DetectorEvent.Status(tempAt, env.clock.wallMs(), temperatureC = t))
                } catch (e: DetectorException) {
                    if (e is DetectorLinkLostException) throw e
                    emit(DetectorEvent.LinkDiagnostic(tempAt, env.clock.wallMs(), LinkDiagnosticKind.POLL_FAILED, "\$RDT failed: ${e.message}"))
                }
            }
        }
    }

    /** Converts one inbound item into a diagnostic event, or null when there is nothing to report. */
    private fun drainInbound(item: SerialInbound? = null): DetectorEvent? {
        val i = item ?: data.tryReceive().getOrNull() ?: return null
        val now = env.clock.elapsedMs()
        val wall = env.clock.wallMs()
        return when (i) {
            is SerialInbound.Bad -> DetectorEvent.LinkDiagnostic(now, wall, LinkDiagnosticKind.FRAME_DISCARDED, "ScintiCore DPU: ${i.reason}")
            is SerialInbound.Unsolicited -> DetectorEvent.LinkDiagnostic(now, wall, LinkDiagnosticKind.INFO, "unsolicited \$${i.response.command} frame")
        }
    }

    // ---- commands ----------------------------------------------------------------------------------------------------

    @Suppress("UNCHECKED_CAST")
    override suspend fun <R> perform(command: DetectorCommand<R>): R = when (command) {
        is DetectorCommand.ReadSpectrum -> readSpectrum(command.accumulated) as R
        DetectorCommand.ResetSpectrum -> resetSpectrum() as R
        is DetectorCommand.SetSoundEnabled -> setPeripheral(vibrator = null, buzzer = command.on) as R
        is DetectorCommand.SetVibrationEnabled -> setPeripheral(vibrator = command.on, buzzer = null) as R
        DetectorCommand.ReadDeviceSettings -> readDeviceSettings() as R
        DetectorCommand.ReadSettingsSnapshot -> DeviceSettingsSnapshot(identity!!, env.clock.wallMs(), readDeviceSettings().toValues()) as R
        DetectorCommand.ReadFirmwareInfo -> firmwareInfo() as R
        is DetectorCommand.ReadDiagnostics -> diagnostics() as R
        is DetectorCommand.RestoreSettings -> restoreSettings(command) as R
        else -> throw IllegalStateException("${command.name} reached perform() without capability")
    }

    private suspend fun readSpectrum(accumulated: Boolean): DetectorSpectrum {
        val counts = LongArray(ScintiCoreProtocol.CHANNELS)
        commandLock.withLock {
            for (block in 0 until ScintiCoreProtocol.BLOCKS) {
                val r = requestLocked(
                    ScintiCoreProtocol.CMD_RHB, byteArrayOf(block.toByte()),
                    timeoutMs = ScintiCoreCommon.READ_TIMEOUT_MS,
                )
                val b = r as? ScintiCoreProtocol.HistogramBlock
                    ?: throw DetectorProtocolException("ScintiCore DPU: expected a \$RHB block, got ${r::class.simpleName}")
                b.counts.copyInto(counts, destinationOffset = block * ScintiCoreProtocol.BLOCK_CHANNELS)
            }
        }
        val off = energyOffset?.kev?.toDouble() ?: 0.0
        val mult = energyMult?.kevPerChannel ?: 1.0
        val durationS = ((env.clock.elapsedMs() - accumulationStartMs) / 1000L).coerceAtLeast(0L)
        return DetectorSpectrum(counts = counts, durationS = durationS, calibration = listOf(off, mult), accumulated = accumulated)
    }

    private suspend fun resetSpectrum() {
        commandLock.withLock { requestLocked(ScintiCoreProtocol.CMD_SCH) }
        accumulationStartMs = env.clock.elapsedMs()
    }

    /**
     * `$SPS` write of the given peripherals (null = leave unchanged), verified by reading `$RPS` back.
     */
    private suspend fun setPeripheral(vibrator: Boolean?, buzzer: Boolean?) {
        require(vibrator != null || buzzer != null) { "nothing to set" }
        commandLock.withLock {
            setPeripheralLocked(vibrator, buzzer, peripherals ?: throw DetectorProtocolException("ScintiCore DPU: peripheral state unknown"))
        }
    }

    private fun readDeviceSettings(): DetectorSettings {
        val p = peripherals
        val off = energyOffset
        val mult = energyMult
        val click = clickOutput
        val div = divider
        val vendor = LinkedHashMap<String, String>()
        click?.let { vendor["click_output"] = SettingKeys.fmt(it.enabled) }
        div?.let { vendor["indicator_divider"] = it.divider.toString() }
        return DetectorSettings(
            soundOn = p?.buzzerEnabled,
            vibrationOn = p?.vibratorEnabled,
            energyCalibration = if (off != null && mult != null) listOf(off.kev.toDouble(), mult.kevPerChannel) else null,
            vendorValues = vendor,
        )
    }

    /**
     * Restores `sound.on` (DPU buzzer), `vibration.on` (DPU coin vibrator) and — only with
     * `includeCalibration` + `confirmCalibration` on the same unit — the linear energy calibration
     * (`$SEO`/`$SEM`, persisted to the SiPM carrier EEPROM). Everything else is reported skipped.
     */
    private suspend fun restoreSettings(command: DetectorCommand.RestoreSettings): RestoreReport {
        val id = identity!!
        val snap = command.snapshot
        val settings = readDeviceSettings()
        val current = settings.toValues()
        val plan = SettingsRestore.plan(current, snap.values, command.effectiveGroups)
        val sameUnit = snap.identity.storageKey == id.storageKey
        val calibrationAllowed = command.includeCalibration && command.confirmed && sameUnit &&
            (Capability.ENERGY_CALIBRATION_WRITE in (capabilities?.supported ?: emptySet()))

        var soundTarget: Boolean? = null
        var vibrationTarget: Boolean? = null
        var calOffset: Int? = null
        var calMult: Double? = null
        val results = LinkedHashMap<String, RestoreFieldResult>()

        fun skip(p: PlannedField, note: String) {
            results[p.key] = RestoreFieldResult(p.key, p.group, p.current, p.target, p.current, RestoreStatus.SKIPPED, note)
        }
        fun unchanged(p: PlannedField) {
            results[p.key] = RestoreFieldResult(p.key, p.group, p.current, p.target, p.current, RestoreStatus.UNCHANGED)
        }

        for (p in plan) {
            when {
                p.key == SettingKeys.SOUND_ON -> {
                    val want = SettingKeys.bool(p.target)
                    when {
                        want == null -> skip(p, "malformed value")
                        settings.soundOn == want -> unchanged(p)
                        else -> soundTarget = want
                    }
                }
                p.key == SettingKeys.VIBRATION_ON -> {
                    val want = SettingKeys.bool(p.target)
                    when {
                        want == null -> skip(p, "malformed value")
                        settings.vibrationOn == want -> unchanged(p)
                        else -> vibrationTarget = want
                    }
                }
                p.key == SettingKeys.calibration(0) || p.key == SettingKeys.calibration(1) -> {
                    val want = SettingKeys.double(p.target)
                    val idx = p.key.substringAfter(".a").toIntOrNull() ?: -1
                    val now = settings.energyCalibration?.getOrNull(idx)
                    when {
                        !calibrationAllowed -> skip(p, if (!sameUnit) "snapshot is from another unit" else "energy calibration restore not confirmed")
                        want == null -> skip(p, "malformed value")
                        idx > 1 -> skip(p, "only the linear calibration (a0, a1) is supported")
                        now != null && SettingsRestore.sameValue(p.key, SettingKeys.fmt(now), p.target) -> unchanged(p)
                        idx == 0 -> {
                            val keV = want.toInt()
                            if (keV !in 0..65535) {
                                // $SEO is an unsigned 16-bit keV offset: a negative (or absurdly
                                // large) calibrated offset cannot be stored. Report it instead of
                                // silently clamping into a different calibration.
                                skip(p, "offset outside the device's storable range (0..65535 keV)")
                            } else {
                                calOffset = keV
                            }
                        }
                        // $SEM is an unsigned 32-bit keV/channel × 1000: zero, negative or absurd slopes are refused.
                        want <= 0.0 || want * 1000 > 0xFFFF_FFFFL.toDouble() -> skip(p, "slope outside the device's storable range")
                        else -> calMult = want
                    }
                }
                else -> skip(p, "not supported by this detector")
            }
        }

        commandLock.withLock {
            if (soundTarget != null || vibrationTarget != null) {
                val cur = peripherals ?: throw DetectorProtocolException("ScintiCore DPU: peripheral state unknown")
                setPeripheralLocked(vibrator = vibrationTarget, buzzer = soundTarget, cur = cur)
            }
            if (calOffset != null || calMult != null) {
                val off = calOffset
                val mult = calMult
                if (off != null) {
                    val ack = requestLocked(ScintiCoreProtocol.CMD_SEO, ScintiCoreProtocol.payloadU16(off)).expect<ScintiCoreProtocol.Ack>(ScintiCoreProtocol.CMD_SEO)
                    if (!ack.ok) throw DetectorRejectedException("ScintiCore DPU: \$SEO rejected")
                }
                if (mult != null) {
                    val ack = requestLocked(ScintiCoreProtocol.CMD_SEM, ScintiCoreProtocol.payloadU32(ScintiCoreProtocol.multiplierMilliForKeVPerChannel(mult))).expect<ScintiCoreProtocol.Ack>(ScintiCoreProtocol.CMD_SEM)
                    if (!ack.ok) throw DetectorRejectedException("ScintiCore DPU: \$SEM rejected")
                }
                energyOffset = requestLocked(ScintiCoreProtocol.CMD_REO).expect<ScintiCoreProtocol.EnergyOffset>(ScintiCoreProtocol.CMD_REO)
                energyMult = requestLocked(ScintiCoreProtocol.CMD_REM).expect<ScintiCoreProtocol.EnergyMultiplier>(ScintiCoreProtocol.CMD_REM)
            }
            // Finalise the pending writes with read-back values.
            fun finish(key: String, after: String, p: PlannedField) {
                results[key] = RestoreFieldResult(
                    key, p.group, p.current, p.target, after,
                    if (SettingsRestore.sameValue(key, p.target, after)) RestoreStatus.WRITTEN else RestoreStatus.MISMATCH,
                )
            }
            plan.firstOrNull { it.key == SettingKeys.SOUND_ON && soundTarget != null }?.let {
                finish(it.key, SettingKeys.fmt(peripherals!!.buzzerEnabled), it)
            }
            plan.firstOrNull { it.key == SettingKeys.VIBRATION_ON && vibrationTarget != null }?.let {
                finish(it.key, SettingKeys.fmt(peripherals!!.vibratorEnabled), it)
            }
            plan.firstOrNull { it.key == SettingKeys.calibration(0) && calOffset != null }?.let {
                finish(it.key, SettingKeys.fmt(energyOffset!!.kev.toDouble()), it)
            }
            plan.firstOrNull { it.key == SettingKeys.calibration(1) && calMult != null }?.let {
                val after = energyMult!!.kevPerChannel
                val target = SettingKeys.double(it.target)
                if (target != null && kotlin.math.abs(after - target) <= MULTIPLIER_RESOLUTION + 1e-9) {
                    // $SEM carries keV/channel x 1000: the device cannot hold a finer slope, so a read-back
                    // within one resolution step (0.001) of the request is a successful write.
                    results[it.key] = RestoreFieldResult(
                        it.key, it.group, it.current, it.target, SettingKeys.fmt(after), RestoreStatus.WRITTEN,
                        if (after != target && kotlin.math.abs(after - target) > 1e-4) "stored with the device's 0.001 keV/channel resolution" else null,
                    )
                } else finish(it.key, SettingKeys.fmt(after), it)
            }
        }
        return RestoreReport(plan.mapNotNull { results[it.key] })
    }

    /** `$SPS` write inside an already-held lock: [vibrator]/[buzzer] null = keep current. */
    private suspend fun setPeripheralLocked(vibrator: Boolean?, buzzer: Boolean?, cur: ScintiCoreProtocol.PeripheralState) {
        val vib = vibrator ?: cur.vibratorEnabled
        val buz = buzzer ?: cur.buzzerEnabled
        val payload = ByteArray(10) { ScintiCoreProtocol.PAD }
        payload[0] = (if (vib) 1 else 0).toByte()
        payload[1] = (if (buz) 1 else 0).toByte()
        if (vibrator != null) payload[5] = 1
        if (buzzer != null) payload[6] = 1
        val ack = requestLocked(ScintiCoreProtocol.CMD_SPS, payload).expect<ScintiCoreProtocol.Ack>(ScintiCoreProtocol.CMD_SPS)
        if (!ack.ok) throw DetectorRejectedException("ScintiCore DPU: \$SPS rejected")
        peripherals = requestLocked(ScintiCoreProtocol.CMD_RPS).expect<ScintiCoreProtocol.PeripheralState>(ScintiCoreProtocol.CMD_RPS)
        if (vibrator != null && peripherals!!.vibratorEnabled != vib) {
            throw SettingVerifyException("vibration.on", SettingKeys.fmt(vibrator), SettingKeys.fmt(peripherals!!.vibratorEnabled))
        }
        if (buzzer != null && peripherals!!.buzzerEnabled != buz) {
            throw SettingVerifyException("sound.on", SettingKeys.fmt(buzzer), SettingKeys.fmt(peripherals!!.buzzerEnabled))
        }
    }

    private fun firmwareInfo() = FirmwareInfo(
        components = identity!!.firmware,
        details = listOf(
            DiagnosticEntry("fw.update_path", "Firmware update", ScintiCoreCommon.UPDATE_PATH_NOTE),
            detectorHead?.let { DiagnosticEntry("hw.detector_head", "Detector head", it.name) },
        ).filterNotNull(),
        updatePath = FirmwareUpdatePath.Unknown,
    )

    private suspend fun diagnostics(): DetectorDiagnostics {
        val id = identity!!
        // Best-effort live hardware reads for the details screen; failures end up in `errors`.
        val errors = mutableListOf<String>()
        suspend fun probe(cmd: String, block: suspend () -> Unit) {
            try {
                commandLock.withLock { block() }
            } catch (e: DetectorException) {
                if (e is DetectorLinkLostException) throw e
                errors += "\$$cmd: ${e.message}"
            }
        }
        probe(ScintiCoreProtocol.CMD_RBV) {
            biasSetpointUv = requestLocked(ScintiCoreProtocol.CMD_RBV, byteArrayOf(0)).expect<ScintiCoreProtocol.BiasMicrovolts>(ScintiCoreProtocol.CMD_RBV).microvolts
        }
        probe(ScintiCoreProtocol.CMD_RBV) {
            biasMeasuredUv = requestLocked(ScintiCoreProtocol.CMD_RBV, byteArrayOf(1)).expect<ScintiCoreProtocol.BiasMicrovolts>(ScintiCoreProtocol.CMD_RBV).microvolts
        }
        probe(ScintiCoreProtocol.CMD_RIL) {
            interruptLevel = (requestLocked(ScintiCoreProtocol.CMD_RIL).expect<ScintiCoreProtocol.InterruptLevel>(ScintiCoreProtocol.CMD_RIL)).rawAdc
        }
        probe(ScintiCoreProtocol.CMD_RDE) {
            energyRate = (requestLocked(ScintiCoreProtocol.CMD_RDE).expect<ScintiCoreProtocol.EnergyRate>(ScintiCoreProtocol.CMD_RDE)).kevPerSecond
        }
        probe(ScintiCoreProtocol.CMD_RPS) { peripherals = requestLocked(ScintiCoreProtocol.CMD_RPS).expect<ScintiCoreProtocol.PeripheralState>(ScintiCoreProtocol.CMD_RPS) }
        probe(ScintiCoreProtocol.CMD_RCE) { clickOutput = requestLocked(ScintiCoreProtocol.CMD_RCE).expect<ScintiCoreProtocol.ClickOutput>(ScintiCoreProtocol.CMD_RCE) }
        probe(ScintiCoreProtocol.CMD_RID) { divider = requestLocked(ScintiCoreProtocol.CMD_RID).expect<ScintiCoreProtocol.IndicatorDivider>(ScintiCoreProtocol.CMD_RID) }

        val live = buildList {
            lastCps?.let { add(DiagnosticEntry("live.cps", "Count rate", SettingKeys.fmt(it.toDouble()), unit = "cps")) }
            lastDoseMicroSvH?.let { add(DiagnosticEntry("live.dose", "Dose rate", SettingKeys.fmt(it), unit = "µSv/h")) }
            lastTemperatureC?.let { add(DiagnosticEntry(DiagnosticKeys.LIVE_TEMPERATURE, "Detector temperature", SettingKeys.fmt(it), unit = "°C")) }
            biasSetpointUv?.let { add(DiagnosticEntry(DiagnosticKeys.LIVE_SIPM_BIAS, "SiPM bias (setpoint)", SettingKeys.fmt(it / 1_000_000.0), unit = "V")) }
            biasMeasuredUv?.let {
                add(
                    DiagnosticEntry(
                        "live.sipm_bias_measured", "SiPM bias (measured)", SettingKeys.fmt(it / 1_000_000.0), unit = "V",
                        note = "the DPU multiplies the ADC reading by 13 instead of 13.2093, so it reads about 1.6 % low",
                    )
                )
            }
            interruptLevel?.let { add(DiagnosticEntry("live.int_level", "Comparator threshold (raw ADC)", "$it")) }
            energyRate?.let { add(DiagnosticEntry("live.energy_rate", "Deposited energy rate", SettingKeys.fmt(it.toDouble()), unit = "keV/s")) }
            detectorHead?.let { add(DiagnosticEntry(DiagnosticKeys.HW_SENSOR, "Detector head", it.name)) }
            clickOutput?.let { add(DiagnosticEntry("config.click_output", "Hardware click output", SettingKeys.fmt(it.enabled))) }
            peripherals?.let {
                add(DiagnosticEntry("config.buzzer", "DPU buzzer", SettingKeys.fmt(it.buzzerEnabled)))
                add(DiagnosticEntry("config.vibrator", "DPU vibrator", SettingKeys.fmt(it.vibratorEnabled)))
            }
            divider?.let { add(DiagnosticEntry("config.indicator_divider", "Indicator divider", "${it.divider}")) }
            energyOffset?.let { add(DiagnosticEntry("calibration.offset", "Energy offset", "${it.kev}", unit = "keV")) }
            energyMult?.let { add(DiagnosticEntry("calibration.mult", "Energy multiplier", SettingKeys.fmt(it.kevPerChannel), unit = "keV/ch")) }
        }
        return DetectorDiagnostics(
            identity = id,
            sections = listOf(
                DiagnosticSection(DiagnosticSectionId.IDENTITY, listOf(
                    DiagnosticEntry(DiagnosticKeys.VENDOR, "Vendor", id.vendor),
                    DiagnosticEntry(DiagnosticKeys.MODEL, "Model", id.model),
                    DiagnosticEntry(DiagnosticKeys.SERIAL, "Serial number", id.serial, sensitive = true),
                    DiagnosticEntry(DiagnosticKeys.DRIVER, "Driver", driverId),
                    DiagnosticEntry("link.mode", "Link", "USB serial (DPU UART)"),
                )),
                DiagnosticSection(DiagnosticSectionId.FIRMWARE, listOf(
                    DiagnosticEntry(DiagnosticKeys.FW_APPLICATION, "Firmware", id.applicationFirmware?.version ?: "?"),
                    DiagnosticEntry(DiagnosticKeys.FW_OTA_POSSIBLE, "In-app firmware update", "no"),
                )),
                DiagnosticSection(DiagnosticSectionId.LIVE, live),
                DiagnosticSection(DiagnosticSectionId.LINK, buildList {
                    add(DiagnosticEntry("link.baud", "Baud rate", "${ScintiCoreProtocol.DEFAULT_BAUD}"))
                    add(DiagnosticEntry("link.peer", "Peer", transport.peerAddress ?: "?"))
                    add(DiagnosticEntry("link.polls", "Poll cycles", "$polls"))
                    add(DiagnosticEntry("link.checksum_mismatches", "Checksum mismatches (tolerated)", "$checksumMismatches"))
                    add(DiagnosticEntry("link.checksum_rejected", "RHB blocks rejected (invalid)", "$checksumRejected"))
                    add(DiagnosticEntry("link.discarded_bytes", "Discarded bytes", "$discardedBytes"))
                    if (degradedReads.isNotEmpty()) {
                        add(
                            DiagnosticEntry(
                                "link.degraded_reads", "Informational handshake reads that failed",
                                degradedReads.joinToString(", ") { "\$$it" },
                                note = "the session continues without these optional fields",
                            )
                        )
                    }
                }),
            ),
            firmware = firmwareInfo(),
            registers = null,
            configurationText = null,
            collectedAtWallMs = env.clock.wallMs(),
            errors = errors,
        )
    }

    private companion object {
        /** Report one diagnostic after this many consecutive rejected `$RDS` replies (≈ 30 s at 1 Hz). */
        const val INVALID_DOSE_DIAGNOSTIC_AFTER = 30

        /** `$SEM`/`$REM` carry keV/channel × 1000. */
        const val MULTIPLIER_RESOLUTION = 0.001

        /** After a timed-out request: quiet time that ends the wait for its late reply … */
        const val QUIET_MS = 300L

        /** … and the longest that wait may take. */
        const val QUIET_MAX_MS = 1_500L
    }

}
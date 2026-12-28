package app.fieldtick.detector.scinticore

import app.fieldtick.detector.BaseDetectorConnection
import app.fieldtick.detector.Capabilities
import app.fieldtick.detector.Capability
import app.fieldtick.detector.Channel as LinkChannel
import app.fieldtick.detector.DetectorCommand
import app.fieldtick.detector.DetectorDiagnostics
import app.fieldtick.detector.DetectorEvent
import app.fieldtick.detector.DetectorIdentity
import app.fieldtick.detector.DetectorLinkLostException
import app.fieldtick.detector.DetectorProfile
import app.fieldtick.detector.DetectorProtocolException
import app.fieldtick.detector.DetectorRejectedException
import app.fieldtick.detector.DetectorSpectrum
import app.fieldtick.detector.DetectorStateException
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
import app.fieldtick.detector.PlannedField
import app.fieldtick.detector.PowerOffResult
import app.fieldtick.detector.ReadingStamper
import app.fieldtick.detector.RestoreFieldResult
import app.fieldtick.detector.RestoreReport
import app.fieldtick.detector.RestoreStatus
import app.fieldtick.detector.SettingKeys
import app.fieldtick.detector.SettingsRestore
import app.fieldtick.detector.SpectrumInfo
import app.fieldtick.detector.TransportEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/**
 * ScintiCore over the WIM BLE GATT service ([ScintiCoreWim]).
 *
 * Push device: the WIM notifies 7-byte telemetry at 1 Hz once connected; hardware stats and both
 * config characteristics are read on demand; spectra are fetched by writing a `[start, len]`
 * request and reassembling the MTU-sized chunks (the firmware paces them 15 ms apart); clicks
 * arrive as one notification per pulse burst while `ble_clicks_enabled` is set.
 */
class ScintiCoreBleConnection(
    private val transport: DetectorTransport,
    env: DriverEnvironment,
    private val storageKey: (String) -> String,
    driverId: String = ScintiCoreDriver.ID,
    private val simulated: Boolean = false,
) : BaseDetectorConnection(driverId, env) {

    private sealed interface Inbound {
        /** [elapsedMs]/[wallMs]: when the notification arrived (not when the collector got to it). */
        data class Telemetry(val t: ScintiCoreWim.Telemetry, val elapsedMs: Long, val wallMs: Long) : Inbound
        data object Click : Inbound
        data class Bad(val reason: String) : Inbound
        data object PoweredOff : Inbound
    }

    /** A spectrum transfer in progress: channels `[start, start + len)` filled from chunk notifications. */
    private class PendingSpectrum(val start: Int, val len: Int) {
        val counts = LongArray(len)
        val seen = BooleanArray(len)
        var covered = 0
        val done = CompletableDeferred<Unit>()
    }

    // Telemetry, bad-frame diagnostics and the power-off signal: ~1 Hz, so a small bound is plenty, and a click
    // burst can never evict them (clicks have a channel of their own).
    private val data = Channel<Inbound>(256, BufferOverflow.DROP_OLDEST)
    // Bounded: the click stream can notify thousands of times a second and nobody may be collecting.
    private val clicks = Channel<Inbound>(1024, BufferOverflow.DROP_OLDEST)
    /** One spectrum transfer at a time: [pending] is a single slot. */
    private val spectrumLock = Mutex()
    private val stamper = ReadingStamper(ScintiCoreCommon.NOMINAL_INTERVAL_MS)

    @Volatile private var discarded = 0
    @Volatile private var telemetryCount = 0
    @Volatile private var chunkCount = 0
    @Volatile private var clickCount = 0
    @Volatile private var lastTelemetry: ScintiCoreWim.Telemetry? = null
    @Volatile private var hwStats: ScintiCoreWim.HardwareStats? = null
    /** Result of the latest background HW_STATS poll (null = not polled yet or it failed): reported with the battery. */
    @Volatile private var polledHwStats: ScintiCoreWim.HardwareStats? = null
    @Volatile private var detConfig: ScintiCoreWim.DetectorConfig? = null
    @Volatile private var uiConfig: ScintiCoreWim.UiConfig? = null
    @Volatile private var lastClickElapsedMs: Long? = null
    @Volatile private var pending: PendingSpectrum? = null
    @Volatile private var poweredOffSeen = false
    private var accumulationStartMs = 0L

    init {
        transport.setInboundHandler { p ->
            when (p.characteristic) {
                ScintiCoreWim.TELEMETRY -> {
                    val t = ScintiCoreWim.decodeTelemetry(p.bytes)
                    if (t == null) {
                        discarded += p.bytes.size
                        data.trySend(Inbound.Bad("bad telemetry (${p.bytes.size} B)"))
                    } else {
                        lastTelemetry = t
                        data.trySend(Inbound.Telemetry(t, env.clock.elapsedMs(), env.clock.wallMs()))
                    }
                }
                ScintiCoreWim.SPEC_DATA -> {
                    val c = ScintiCoreWim.decodeSpectrumChunk(p.bytes)
                    if (c == null) {
                        discarded += p.bytes.size
                        data.trySend(Inbound.Bad("bad spectrum chunk (${p.bytes.size} B)"))
                    } else {
                        chunkCount++
                        feedPending(c)
                    }
                }
                ScintiCoreWim.CLICK_STREAM -> {
                    clickCount++
                    clicks.trySend(Inbound.Click)
                }
                else -> {
                    discarded += p.bytes.size
                    data.trySend(Inbound.Bad("unexpected characteristic ${p.characteristic}"))
                }
            }
        }
        transport.setLinkListener { ev ->
            when (ev) {
                is TransportEvent.Disconnected ->
                    // After a power-off the graceful shutdown drops the link ~3 s later: that is a
                    // successful command, not a link loss — complete the stream normally.
                    if (poweredOffByUser && !poweredOffSeen) {
                        poweredOffSeen = true
                        data.trySend(Inbound.PoweredOff)
                    } else abort("link lost: ${ev.reason}")
                is TransportEvent.Detached -> abort("detached: ${ev.reason}")
                is TransportEvent.PermissionLost -> abort("permission lost: ${ev.reason}")
                is TransportEvent.BlockedWhileLocked -> abort(ev.reason)
                is TransportEvent.MtuChanged -> Unit
            }
        }
    }

    private fun feedPending(c: ScintiCoreWim.SpectrumChunk) {
        val p = pending ?: return
        var placed = 0
        for (i in c.counts.indices) {
            val idx = c.startChannel + i - p.start
            if (idx !in p.counts.indices) continue
            p.counts[idx] = c.counts[i]
            if (!p.seen[idx]) {
                p.seen[idx] = true
                placed++
            }
        }
        if (placed > 0) {
            p.covered += placed
            if (p.covered >= p.len && !p.done.isCompleted) p.done.complete(Unit)
        }
    }

    /** Optional read: null on any failure, but a cancelled coroutine must stay cancelled. */
    private inline fun <T> bestEffort(block: () -> T): T? =
        try { block() } catch (e: CancellationException) { throw e } catch (e: Exception) { null }

    override fun onAbort(reason: String) {
        val e = DetectorLinkLostException(reason)
        data.close(e)
        clicks.close(e)
        pending?.done?.completeExceptionally(e)
    }

    override suspend fun onClose() {
        data.close()
        clicks.close()
        pending?.done?.completeExceptionally(DetectorLinkLostException("closed"))
    }

    // ---- handshake -------------------------------------------------------------------------------------------

    override suspend fun doHandshake(): HandshakeResult {
        val gatt = (transport.link as LinkProfile.BleGatt).gatt
        gatt.requireMinimumMtu(transport.mtu)
        detConfig = readDetConfig()
        uiConfig = readUiConfig()
        // Hardware stats are optional (a missing/unreadable characteristic must not block the
        // session). Whether the read succeeded decides the TEMPERATURE claim: it is only advertised
        // when the stats are actually readable, and then polled on the battery cadence below.
        hwStats = bestEffort { readHwStats() }
        accumulationStartMs = env.clock.elapsedMs()

        val serial = transport.peerAddress?.trim()?.ifEmpty { null }
            ?: transport.peerName?.trim()?.ifEmpty { null }
            ?: "WIM-BLE"
        val identity = DetectorIdentity(
            driverId = driverId,
            vendor = ScintiCoreCommon.VENDOR,
            model = ScintiCoreCommon.MODEL,
            serial = serial,
            firmware = listOf(FirmwareComponent(DetectorIdentity.FW_APPLICATION, ScintiCoreCommon.FIRMWARE_UNREPORTED)),
            hardwareRevision = null,
            storageKey = storageKey(serial),
            simulated = simulated,
            extra = mapOf("link" to "BLE (WIM)"),
        )
        val caps = Capabilities(
            supported = buildSet {
                add(Capability.LIVE_COUNT_RATE); add(Capability.DOSE_RATE); add(Capability.INTERVAL_COUNTS)
                add(Capability.BATTERY)
                // The WIM boots with the BLE click stream OFF (ble_clicks_enabled is RAM-only). The driver never
                // switches it on (that would rewrite the WIM's flash on every connect and flood the link), so
                // click events are only claimed when it is already on.
                if (uiConfig?.bleClicksEnabled == true) add(Capability.PULSE_EVENTS)
                // Honest claim: HW_STATS is READ-only (no push), so temperature is only offered
                // when the handshake proved the characteristic readable — the event stream then
                // polls it on the battery cadence.
                if (hwStats != null) add(Capability.TEMPERATURE)
                add(Capability.SPECTRUM); add(Capability.SPECTRUM_ACCUMULATED); add(Capability.SPECTRUM_RESET)
                add(Capability.SOUND_CONTROL); add(Capability.SETTINGS_BACKUP)
                // Calibration is only offered when the WIM's cache holds real DPU values, not failure sentinels.
                if (detConfig?.calibrationKnown == true) add(Capability.ENERGY_CALIBRATION_WRITE)
                add(Capability.POWER_OFF); add(Capability.DIAGNOSTICS); add(Capability.FIRMWARE_INFO); add(Capability.RSSI)
            },
            nominalReadingIntervalMs = ScintiCoreCommon.NOMINAL_INTERVAL_MS,
            spectrum = SpectrumInfo(channels = ScintiCoreWim.CHANNELS, calibrationDegree = 1),
        )
        val profile = DetectorProfile(
            cpsPerMicroSvH = ScintiCoreCommon.CPS_PER_MICRO_SV_H,
            sensor = null, // the WIM does not expose the detector head type ($RST is DPU-side)
            channels = ScintiCoreWim.CHANNELS,
            source = "Placeholder sensitivity: the device applies its own EEPROM calibration coefficients to report µSv/h",
        )
        return HandshakeResult(identity, caps, profile)
    }

    private suspend fun <T> readCharacteristic(uuid: UUID, decode: (ByteArray) -> T?, what: String): T {
        val bytes = try {
            withTimeoutOrNull(ScintiCoreCommon.READ_TIMEOUT_MS) { transport.read(LinkChannel.Gatt(uuid)) }
                ?: throw DetectorTimeoutException("ScintiCore: no reply reading $what")
        } catch (e: DetectorLinkLostException) {
            throw e
        } catch (e: DetectorRejectedException) {
            throw DetectorProtocolException("ScintiCore: $what is not readable on this firmware", e)
        }
        return decode(bytes) ?: throw DetectorProtocolException("ScintiCore: malformed $what (${bytes.size} B)")
    }

    private suspend fun readDetConfig() =
        readCharacteristic(ScintiCoreWim.DET_CONFIG, ScintiCoreWim::decodeDetectorConfig, "detector config")

    private suspend fun readUiConfig() =
        readCharacteristic(ScintiCoreWim.UI_CONFIG, ScintiCoreWim::decodeUiConfig, "UI config")

    private suspend fun readHwStats() =
        readCharacteristic(ScintiCoreWim.HW_STATS, ScintiCoreWim::decodeHardwareStats, "hardware stats")

    // ---- event stream ------------------------------------------------------------------------------------------

    /**
     * Usability guard for the event stream: like [checkUsable] but a completed power-off does not
     * fail the stream — after [DetectorCommand.PowerOff] the link drop is the *success* signal and
     * the stream must still deliver it and complete normally.
     */
    private fun checkStreamUsable() {
        if (closed) throw DetectorStateException("connection closed")
        abortReason?.let { throw DetectorLinkLostException(it) }
    }

    override fun events(): Flow<DetectorEvent> = flow {
        coroutineScope {
            // HW_STATS is READ-only (no push): poll it on the battery cadence, but beside the stream, never inside
            // it. A GATT read may take seconds (or time out) while the WIM is busy; inline, it held back every queued
            // telemetry push for that long, so the live reading froze and then arrived in a burst. Best-effort — a
            // failed poll simply omits the temperature; the handshake already proved the characteristic readable
            // when the claim was made.
            polledHwStats = hwStats // the handshake's read, until the first poll
            val hwPoller = if (hwStats != null) launch {
                while (true) {
                    delay(HW_STATS_POLL_MS)
                    val hw = bestEffort { readHwStats() }
                    if (hw != null) hwStats = hw
                    polledHwStats = hw
                }
            } else null
            try {
                streamLoop()
            } finally {
                hwPoller?.cancel()
            }
        }
    }

    private suspend fun kotlinx.coroutines.flow.FlowCollector<DetectorEvent>.streamLoop() {
        while (true) {
            checkStreamUsable()
            val item = try {
                // Telemetry / control first (select prefers the earlier clause), so a click flood cannot starve them.
                select<Inbound> {
                    data.onReceive { it }
                    clicks.onReceive { it }
                }
            } catch (e: ClosedReceiveChannelException) {
                checkStreamUsable()
                throw DetectorLinkLostException("closed")
            }
            val now = env.clock.elapsedMs()
            val wall = env.clock.wallMs()
            when (item) {
                is Inbound.Bad -> emit(DetectorEvent.LinkDiagnostic(now, wall, LinkDiagnosticKind.FRAME_DISCARDED, item.reason))
                is Inbound.Telemetry -> {
                    telemetryCount++
                    val t = item.t
                    // Stamped with the arrival time: a push that waited in the queue is not newer than it is.
                    val s = stamper.stamp(1, item.elapsedMs, item.wallMs).single()
                    // The WIM's cps is the DPU's counts in its last 1-second window ($RCS), so the
                    // exact counts travel with the rate; the dose is the device's own µSv/h.
                    emit(
                        DetectorEvent.Reading(
                            s.elapsedMs, s.wallMs,
                            cps = t.cps.toDouble(),
                            doseRateMicroSvH = t.doseMicroSvH,
                            counts = t.cps.toLong(),
                            intervalMs = ScintiCoreCommon.NOMINAL_INTERVAL_MS,
                        )
                    )
                    // Battery changes slowly: report it every tenth telemetry push (~10 s), with the temperature of
                    // the latest background HW_STATS poll (see events()).
                    if (telemetryCount % 10 == 0) {
                        emit(DetectorEvent.Status(now, wall, batteryPct = t.batteryPct, temperatureC = polledHwStats?.temperatureC))
                    }
                }
                is Inbound.Click -> {
                    // One notification per 4 kHz pulse burst (3 ms lockout in the WIM ISR). The app's
                    // Pulses shape is a window of offsets; each click closes the window since the last one.
                    val prev = lastClickElapsedMs
                    lastClickElapsedMs = now
                    val windowMs = if (prev == null) ScintiCoreCommon.NOMINAL_INTERVAL_MS else (now - prev).coerceAtLeast(1L)
                    emit(DetectorEvent.Pulses(now, wall, intervalMs = windowMs, offsetsNs = longArrayOf(0L)))
                }
                is Inbound.PoweredOff -> {
                    emit(DetectorEvent.PoweredOffByUser(now, wall, acknowledged = true))
                    return
                }
            }
        }
    }

    // ---- commands ----------------------------------------------------------------------------------------------

    @Suppress("UNCHECKED_CAST")
    override suspend fun <R> perform(command: DetectorCommand<R>): R = when (command) {
        is DetectorCommand.ReadSpectrum -> readSpectrum(command.accumulated) as R
        DetectorCommand.ResetSpectrum -> resetSpectrum() as R
        is DetectorCommand.SetSoundEnabled -> setSoundEnabled(command.on) as R
        DetectorCommand.ReadDeviceSettings -> readDeviceSettings() as R
        DetectorCommand.ReadSettingsSnapshot -> DeviceSettingsSnapshot(identity!!, env.clock.wallMs(), readDeviceSettings().toValues()) as R
        DetectorCommand.ReadFirmwareInfo -> firmwareInfo() as R
        is DetectorCommand.ReadDiagnostics -> diagnostics() as R
        is DetectorCommand.RestoreSettings -> restoreSettings(command) as R
        is DetectorCommand.PowerOff -> powerOff() as R
        else -> throw IllegalStateException("${command.name} reached perform() without capability")
    }

    private suspend fun readSpectrum(accumulated: Boolean): DetectorSpectrum {
        val start = 0
        val len = ScintiCoreWim.CHANNELS
        val p = PendingSpectrum(start, len)
        spectrumLock.withLock {
            pending = p
            try {
                transport.write(ScintiCoreWim.encodeSpectrumRequest(start, len), LinkChannel.Gatt(ScintiCoreWim.SPEC_REQ))
                val ok = withTimeoutOrNull(ScintiCoreCommon.SPECTRUM_TIMEOUT_MS) { p.done.await() }
                if (ok == null) throw DetectorTimeoutException("ScintiCore: spectrum transfer stalled at ${p.covered}/$len channels")
            } finally {
                pending = null
            }
        }
        val cfg = detConfig
        val known = cfg?.takeIf { it.calibrationKnown }
        val calibration = listOf(known?.energyOffsetKeV?.toDouble() ?: 0.0, known?.energyMultKeVPerChannel ?: 1.0)
        val durationS = ((env.clock.elapsedMs() - accumulationStartMs) / 1000L).coerceAtLeast(0L)
        return DetectorSpectrum(counts = p.counts.copyOf(), durationS = durationS, calibration = calibration, accumulated = accumulated)
    }

    private suspend fun resetSpectrum() {
        // Fire-and-forget by design: the WIM acks the GATT write, then queues $SCH to the DPU,
        // which zeroes its histogram. The WIM serves spectrum reads from its own cache, refreshed
        // one 128-channel block per second, so an immediate read can still show pre-clear counts
        // for up to ~32 s. Firmware behaviour — documented, not raced around (SCINTICORE.md).
        transport.write(byteArrayOf(ScintiCoreWim.CMD_CLEAR_SPECTRUM), LinkChannel.Gatt(ScintiCoreWim.CMD))
        accumulationStartMs = env.clock.elapsedMs()
    }

    private suspend fun setSoundEnabled(on: Boolean) {
        val cur = uiConfig ?: throw DetectorProtocolException("ScintiCore: UI config unknown")
        if (cur.clickEnabled == on) return
        transport.write(ScintiCoreWim.encodeUiConfig(cur.copy(clickEnabled = on)), LinkChannel.Gatt(ScintiCoreWim.UI_CONFIG))
        val back = readUiConfig()
        uiConfig = back
        if (back.clickEnabled != on) {
            throw app.fieldtick.detector.SettingVerifyException("sound.on", SettingKeys.fmt(on), SettingKeys.fmt(back.clickEnabled))
        }
    }

    private fun readDeviceSettings(): app.fieldtick.detector.DetectorSettings {
        val ui = uiConfig
        val det = detConfig
        val vendor = LinkedHashMap<String, String>()
        if (ui != null) {
            vendor["ui_beep"] = SettingKeys.fmt(ui.beepEnabled)
            vendor["histogram_log"] = SettingKeys.fmt(ui.histogramLogScale)
            vendor["display_sleep"] = SettingKeys.fmt(ui.displaySleepEnabled)
            vendor["ble_clicks"] = SettingKeys.fmt(ui.bleClicksEnabled)
        }
        if (det != null) {
            vendor["dpu_buzzer"] = SettingKeys.fmt(det.buzzerEnabled)
            vendor["dpu_vibrator"] = SettingKeys.fmt(det.vibratorEnabled)
            if (det.dividerKnown) vendor["indicator_divider"] = det.indicatorDivider.toString()
        }
        return app.fieldtick.detector.DetectorSettings(
            soundOn = ui?.clickEnabled,
            energyCalibration = det?.takeIf { it.calibrationKnown }?.let { listOf(it.energyOffsetKeV.toDouble(), it.energyMultKeVPerChannel) },
            vendorValues = vendor,
        )
    }

    /**
     * Restores the fields this device understands: `sound.on` (WIM piezo clicks) and, only with
     * `includeCalibration` + `confirmCalibration` on the same unit, the linear energy calibration
     * (`calibration.a0` = offset keV, `calibration.a1` = keV/channel). Everything else in the
     * snapshot is reported as skipped, never silently written.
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

        var uiWrite: ScintiCoreWim.UiConfig? = null
        var detWrite: ScintiCoreWim.DetectorConfig? = null
        /** Calibration coefficients actually included in [detWrite]; only these are read back. */
        val calWritten = sortedSetOf<Int>()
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
                        else -> uiWrite = (uiWrite ?: uiConfig ?: continue).copy(clickEnabled = want)
                    }
                }
                p.key == SettingKeys.calibration(0) || p.key == SettingKeys.calibration(1) -> {
                    val want = SettingKeys.double(p.target)
                    val now = settings.energyCalibration?.getOrNull(p.key.substringAfter(".a").toIntOrNull() ?: -1)
                    when {
                        !calibrationAllowed -> skip(p, if (!sameUnit) "snapshot is from another unit" else "energy calibration restore not confirmed")
                        want == null -> skip(p, "malformed value")
                        now != null && SettingsRestore.sameValue(p.key, SettingKeys.fmt(now), p.target) -> unchanged(p)
                        else -> {
                            val cfg = detConfig ?: continue
                            if (p.key == SettingKeys.calibration(0)) {
                                val keV = want.toInt()
                                if (keV !in 0..65535) {
                                    // $SEO is an unsigned 16-bit keV offset: a negative (or absurdly
                                    // large) calibrated offset cannot be stored. Report it instead of
                                    // silently clamping into a different calibration.
                                    skip(p, "offset outside the device's storable range (0..65535 keV)")
                                } else {
                                    detWrite = (detWrite ?: cfg).copy(energyOffsetKeV = keV)
                                    calWritten += 0
                                }
                            } else if (want <= 0.0 || want * 1000 > 0xFFFF_FFFFL.toDouble()) {
                                // The WIM forwards the slope as an unsigned 32-bit keV/channel × 1000 ($SEM).
                                skip(p, "slope outside the device's storable range")
                            } else {
                                detWrite = (detWrite ?: cfg).copy(energyMultKeVPerChannel = want)
                                calWritten += 1
                            }
                        }
                    }
                }
                else -> skip(p, "not supported by this detector")
            }
        }

        // Apply the writes and verify by read-back.
        if (uiWrite != null) {
            transport.write(ScintiCoreWim.encodeUiConfig(uiWrite), LinkChannel.Gatt(ScintiCoreWim.UI_CONFIG))
            uiConfig = readUiConfig()
            val after = SettingKeys.fmt(uiConfig!!.clickEnabled)
            val key = SettingKeys.SOUND_ON
            val p = plan.first { it.key == key }
            results[key] = RestoreFieldResult(
                key, p.group, p.current, p.target, after,
                if (SettingsRestore.sameValue(key, p.target, after)) RestoreStatus.WRITTEN else RestoreStatus.MISMATCH,
            )
        }
        if (detWrite != null) {
            // Base the write on a FRESH copy of characteristic 0004: the WIM forwards any field that differs
            // from its (continuously refreshed) cache to the DPU, so a stale snapshot — or a failure
            // sentinel such as en_mult -1.0 / divider 65535 — would overwrite real EEPROM values.
            val fresh = readDetConfig()
            if (!fresh.calibrationKnown || !fresh.dividerKnown) {
                for (i in calWritten) {
                    val p = plan.firstOrNull { it.key == SettingKeys.calibration(i) } ?: continue
                    skip(p, "the WIM currently has no calibration from the DPU")
                }
            } else {
                val wire = fresh.copy(
                    energyOffsetKeV = if (0 in calWritten) detWrite.energyOffsetKeV else fresh.energyOffsetKeV,
                    // Always re-encode the slope: the WIM re-sends it as $SEM whenever the offset or the slope changes.
                    energyMultKeVPerChannel = ScintiCoreWim.multiplierForWire(
                        if (1 in calWritten) detWrite.energyMultKeVPerChannel else fresh.energyMultKeVPerChannel
                    ),
                )
                transport.write(ScintiCoreWim.encodeDetectorConfig(wire), LinkChannel.Gatt(ScintiCoreWim.DET_CONFIG))
                // Characteristic 0004 is the WIM's cache, refreshed from the DPU ($REM/$REO) about every
                // second, and the WIM forwards $SEO/$SEM asynchronously. An immediate read-back could still
                // show the old value or merely echo what we wrote; wait for a refresh cycle so it reflects the DPU.
                delay(ScintiCoreCommon.CALIBRATION_VERIFY_DELAY_MS)
                detConfig = readDetConfig()
                val after = detConfig!!
                for (i in calWritten) {
                    val key = SettingKeys.calibration(i)
                    val p = plan.firstOrNull { it.key == key } ?: continue
                    if (!after.calibrationKnown) {
                        results[key] = RestoreFieldResult(key, p.group, p.current, p.target, p.current, RestoreStatus.FAILED, "the DPU did not confirm the write")
                        continue
                    }
                    val value = if (i == 0) after.energyOffsetKeV.toDouble() else after.energyMultKeVPerChannel
                    val target = SettingKeys.double(p.target)
                    val withinResolution = i == 1 && target != null && kotlin.math.abs(value - target) <= 0.001 + 1e-9
                    results[key] = RestoreFieldResult(
                        key, p.group, p.current, p.target, SettingKeys.fmt(value),
                        if (withinResolution || SettingsRestore.sameValue(key, p.target, SettingKeys.fmt(value))) RestoreStatus.WRITTEN else RestoreStatus.MISMATCH,
                        if (withinResolution && kotlin.math.abs(value - target!!) > 1e-4) "stored with the device's 0.001 keV/channel resolution" else null,
                    )
                }
            }
        }
        return RestoreReport(plan.mapNotNull { results[it.key] })
    }

    private suspend fun powerOff(): PowerOffResult {
        // Graceful shutdown: the WIM shows a 3 s countdown, then cuts battery power. The write is
        // WITH_RESPONSE, so its acceptance is the acknowledgement; the link drop completes the stream.
        transport.write(byteArrayOf(ScintiCoreWim.POWER_OFF), LinkChannel.Gatt(ScintiCoreWim.POWER))
        markPoweredOff()
        return PowerOffResult(acknowledged = true)
    }

    private fun firmwareInfo() = FirmwareInfo(
        components = identity!!.firmware,
        details = listOf(DiagnosticEntry("fw.update_path", "Firmware update", ScintiCoreCommon.UPDATE_PATH_NOTE)),
        updatePath = FirmwareUpdatePath.Unknown,
    )

    private suspend fun diagnostics(): DetectorDiagnostics {
        val id = identity!!
        val t = lastTelemetry
        val hw = hwStats
        val det = detConfig
        val ui = uiConfig
        val rssi = bestEffort { transport.readRssi() }
        return DetectorDiagnostics(
            identity = id,
            sections = listOf(
                DiagnosticSection(DiagnosticSectionId.IDENTITY, listOf(
                    DiagnosticEntry(DiagnosticKeys.VENDOR, "Vendor", id.vendor),
                    DiagnosticEntry(DiagnosticKeys.MODEL, "Model", id.model),
                    DiagnosticEntry(DiagnosticKeys.SERIAL, "Serial number", id.serial, sensitive = true),
                    DiagnosticEntry(DiagnosticKeys.DRIVER, "Driver", driverId),
                    DiagnosticEntry("link.mode", "Link", "BLE (WIM)"),
                )),
                DiagnosticSection(DiagnosticSectionId.FIRMWARE, listOf(
                    DiagnosticEntry(DiagnosticKeys.FW_APPLICATION, "Firmware", id.applicationFirmware?.version ?: "?"),
                    DiagnosticEntry(DiagnosticKeys.FW_OTA_POSSIBLE, "In-app firmware update", "no"),
                )),
                DiagnosticSection(DiagnosticSectionId.LIVE, buildList {
                    t?.let {
                        add(DiagnosticEntry("live.cps", "Count rate", SettingKeys.fmt(it.cps.toDouble()), unit = "cps"))
                        it.doseMicroSvH?.let { d -> add(DiagnosticEntry("live.dose", "Dose rate", SettingKeys.fmt(d), unit = "µSv/h")) }
                        add(DiagnosticEntry("live.battery", "Battery", "${it.batteryPct}", unit = "%"))
                    }
                    hw?.let {
                        add(DiagnosticEntry(DiagnosticKeys.LIVE_TEMPERATURE, "Detector temperature", SettingKeys.fmt(it.temperatureC), unit = "°C"))
                        // The WIM firmware has no writer for this field: 0.0 V is "not reported", never a reading.
                        if (it.biasVolts != 0.0) {
                            add(DiagnosticEntry(DiagnosticKeys.LIVE_SIPM_BIAS, "SiPM bias", SettingKeys.fmt(it.biasVolts), unit = "V"))
                        } else {
                            add(DiagnosticEntry(DiagnosticKeys.LIVE_SIPM_BIAS, "SiPM bias", "not reported by the WIM firmware"))
                        }
                    }
                    det?.let {
                        if (it.calibrationKnown) {
                            add(DiagnosticEntry("calibration.offset", "Energy offset", "${it.energyOffsetKeV}", unit = "keV"))
                            add(DiagnosticEntry("calibration.mult", "Energy multiplier", SettingKeys.fmt(it.energyMultKeVPerChannel), unit = "keV/ch"))
                        } else {
                            add(DiagnosticEntry("calibration.offset", "Energy calibration", "unavailable — the WIM could not read it from the DPU"))
                        }
                        if (it.dividerKnown) add(DiagnosticEntry("config.indicator_divider", "Indicator divider", "${it.indicatorDivider}"))
                    }
                    ui?.let {
                        add(DiagnosticEntry("config.ble_clicks", "BLE click stream", SettingKeys.fmt(it.bleClicksEnabled)))
                    }
                }),
                DiagnosticSection(DiagnosticSectionId.LINK, buildList {
                    add(DiagnosticEntry(DiagnosticKeys.LINK_MTU, "MTU", "${transport.mtu}"))
                    rssi?.let { add(DiagnosticEntry(DiagnosticKeys.LIVE_RSSI, "Signal (RSSI)", "$it", unit = "dBm")) }
                    add(DiagnosticEntry("link.telemetry", "Telemetry pushes", "$telemetryCount"))
                    add(DiagnosticEntry("link.spectrum_chunks", "Spectrum chunks", "$chunkCount"))
                    add(DiagnosticEntry("link.clicks", "Click notifications", "$clickCount"))
                    add(DiagnosticEntry("link.discarded", "Discarded frames/bytes", "$discarded"))
                }),
            ),
            firmware = firmwareInfo(),
            registers = null,
            configurationText = null,
            collectedAtWallMs = env.clock.wallMs(),
        )
    }

    private companion object {
        /** HW_STATS (temperature) poll period: the battery cadence (every tenth 1 Hz telemetry push). */
        const val HW_STATS_POLL_MS = 10 * ScintiCoreCommon.NOMINAL_INTERVAL_MS
    }
}

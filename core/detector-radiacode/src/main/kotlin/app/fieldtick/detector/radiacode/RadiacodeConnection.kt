package app.fieldtick.detector.radiacode

import app.fieldtick.detector.AlertSource
import app.fieldtick.detector.BaseDetectorConnection
import app.fieldtick.detector.Capabilities
import app.fieldtick.detector.Capability
import app.fieldtick.detector.DetectorCommand
import app.fieldtick.detector.DetectorDiagnostics
import app.fieldtick.detector.DetectorEvent
import app.fieldtick.detector.DetectorIdentity
import app.fieldtick.detector.DetectorLinkLostException
import app.fieldtick.detector.DetectorProtocolException
import app.fieldtick.detector.DetectorRejectedException
import app.fieldtick.detector.DetectorSpectrum
import app.fieldtick.detector.DetectorTimeoutException
import app.fieldtick.detector.DetectorTransport
import app.fieldtick.detector.DeviceAlarmKind
import app.fieldtick.detector.DeviceAlarmSettings
import app.fieldtick.detector.DeviceSettingsSnapshot
import app.fieldtick.detector.SettingKeys
import app.fieldtick.detector.DiagnosticEntry
import app.fieldtick.detector.DiagnosticKeys as K
import app.fieldtick.detector.DiagnosticSection
import app.fieldtick.detector.DiagnosticSectionId
import app.fieldtick.detector.DisplaySpec
import app.fieldtick.detector.DriverEnvironment
import app.fieldtick.detector.FirmwareComponent
import app.fieldtick.detector.FirmwareInfo
import app.fieldtick.detector.FirmwareTexts
import app.fieldtick.detector.FirmwareUpdatePath
import app.fieldtick.detector.HandshakeResult
import app.fieldtick.detector.LinkDiagnosticKind
import app.fieldtick.detector.NoticeKind
import app.fieldtick.detector.NoteKeys
import app.fieldtick.detector.ReadingStamper
import app.fieldtick.detector.RegisterDirectory
import app.fieldtick.detector.RegisterRow
import app.fieldtick.detector.RawFrame
import app.fieldtick.detector.SpectrumInfo
import app.fieldtick.detector.TransportEvent
import app.fieldtick.detector.UnsupportedFirmwareException
import app.fieldtick.detector.evaluateFirmware
import app.fieldtick.protocol.ByteWriter
import app.fieldtick.protocol.ChannelId
import app.fieldtick.protocol.Cmd
import app.fieldtick.protocol.CtrlBits
import app.fieldtick.protocol.DataRecord
import app.fieldtick.protocol.DeviceEventCode
import app.fieldtick.protocol.DeviceRejectedException
import app.fieldtick.protocol.ExperimentalReads
import app.fieldtick.protocol.FirmwareVersion
import app.fieldtick.protocol.Framing
import app.fieldtick.protocol.LinkLostException
import app.fieldtick.protocol.ProtocolException
import app.fieldtick.protocol.RadiacodeClient
import app.fieldtick.protocol.RegisterReading
import app.fieldtick.protocol.ResponseTimeoutException
import app.fieldtick.protocol.SfrDirectory
import app.fieldtick.protocol.Units
import app.fieldtick.protocol.VS
import app.fieldtick.protocol.Vsfr
import app.fieldtick.protocol.VsfrCatalog
import app.fieldtick.protocol.bootDisplay
import app.fieldtick.protocol.hex32
import app.fieldtick.protocol.readConfigurationText
import app.fieldtick.protocol.readFirmwareImageInfoRaw
import app.fieldtick.protocol.readFirmwareSignature
import app.fieldtick.protocol.readFirmwareVersion
import app.fieldtick.protocol.readFlashPublicArea
import app.fieldtick.protocol.readHardwareConfigRaw
import app.fieldtick.protocol.readHardwareSerial
import app.fieldtick.protocol.readHealthRegisters
import app.fieldtick.protocol.readRegisters
import app.fieldtick.protocol.readSfrDirectory
import app.fieldtick.protocol.readStatus
import app.fieldtick.protocol.readTextMessage
import app.fieldtick.protocol.readVsfrBatch
import app.fieldtick.detector.PowerOffResult
import app.fieldtick.protocol.DeviceConfig
import app.fieldtick.protocol.powerOff
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlin.math.roundToLong
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * RadiaCode over the generic driver API, on top of [RadiacodeClient]. Polls `DATA_BUF` every
 * [pollMs] while [events] is collected; commands interleave with polls (the client serialises).
 */
class RadiacodeConnection(
    driverId: String,
    private val transport: DetectorTransport,
    env: DriverEnvironment,
    private val simulated: Boolean,
    private val storageKey: (String) -> String,
    private val pollMs: Long = POLL_MS,
) : BaseDetectorConnection(driverId, env) {

    private val client = RadiacodeClient(RadiacodeTransportAdapter(transport)) { env.log(it) }
    private val stamper = ReadingStamper(POLL_MS)
    private var firmware: FirmwareVersion? = null
    /** Serialises whole commands (a settings write never lands between the reads of a snapshot); polls don't take it. */
    private val opLock = Mutex()
    private var settings: RadiacodeSettings? = null
    /** DEVICE_ON = 0 went out (or is going out): link loss is the expected outcome, not a failure. */
    @Volatile private var powerOffRequested = false
    @Volatile private var powerOffAcknowledged = false

    // data-buffer statistics for the details screen
    private val recordCounts = java.util.concurrent.ConcurrentHashMap<String, Int>()
    @Volatile private var polls = 0
    @Volatile private var incompleteBuffers = 0
    @Volatile private var lastStopReason: String? = null

    init {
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

    override fun onAbort(reason: String) = client.abort(reason)

    override fun translate(e: Throwable): Throwable = when (e) {
        is CancellationException -> e
        is LinkLostException -> DetectorLinkLostException(e.message ?: "link lost", e)
        is ResponseTimeoutException -> DetectorTimeoutException(e.message ?: "timeout", e)
        is DeviceRejectedException -> DetectorRejectedException(e.message ?: "rejected", e)
        is app.fieldtick.protocol.UnsupportedFirmwareException -> UnsupportedFirmwareException(e.message ?: "unsupported firmware")
        is ProtocolException -> DetectorProtocolException(e.message ?: "protocol error", e)
        else -> super.translate(e)
    }

    // ---- handshake ------------------------------------------------------------------------------

    override suspend fun doHandshake(): HandshakeResult {
        val id = client.handshake(LocalDateTime.ofInstant(Instant.ofEpochMilli(env.clock.nowMs()), ZoneId.systemDefault()))
        // The backlog read is the handshake's last exchange: "now" is its read time (the history's time base).
        takeBacklog(env.clock.elapsedMs(), env.clock.nowMs())
        firmware = id.firmware
        val model = RadiacodeModels.modelOf(id.serial)
        val identity = DetectorIdentity(
            driverId = driverId,
            vendor = if (simulated) "FieldTick (simulated RadiaCode)" else "RadiaCode",
            model = model,
            serial = id.serial,
            firmware = components(id.firmware),
            simulated = simulated,
            storageKey = storageKey(id.serial),
            extra = mapOf(EXTRA_LAYOUTS to client.configSource),
        )
        // The configuration the client already read during the handshake (no extra BLE traffic).
        env.rawFrames?.let { sink ->
            val cfg = client.config?.rawText
            if (cfg != null && client.configSource == "device") {
                sink(RawFrame("config", cfg.toByteArray(Charsets.UTF_8), "${id.serial}-${id.firmware.display}", whole = true))
            }
        }
        val spec = RadiacodeSpec.from(client.config)
        settings = RadiacodeSettings(client, spec) { env.log(it) }
        return HandshakeResult(identity, capabilitiesFor(spec), RadiacodeModels.profileFor(model))
    }

    private fun components(v: FirmwareVersion) = listOf(
        FirmwareComponent(DetectorIdentity.FW_APPLICATION, v.display, v.build.ifBlank { null }),
        FirmwareComponent(DetectorIdentity.FW_BOOTLOADER, v.bootDisplay, v.bootBuild.ifBlank { null }),
    )

    /** History the detector replayed in the handshake's backlog, emitted (once) at the start of [events]. */
    @Volatile private var pendingBackfill: List<DetectorEvent.Reading> = emptyList()

    private fun takeBacklog(readElapsedMs: Long, readWallMs: Long) {
        val b = client.backlog ?: return
        // The backlog as read, for decoder fixtures (Diagnostics › raw capture): its layout is reverse-engineered.
        env.rawFrames?.invoke(RawFrame("databuf-backlog", b.raw, b.result.stopReason))
        val r = RadiacodeBackfill.readings(b.result, readElapsedMs, readWallMs)
        pendingBackfill = r.readings
        env.log("backlog: ${r.note}")
    }

    // ---- streaming ------------------------------------------------------------------------------

    override fun events(): Flow<DetectorEvent> = flow {
        val backfill = pendingBackfill
        pendingBackfill = emptyList()
        for (r in backfill) emit(r)
        var failures = 0
        suspend fun poweredOff() = emit(DetectorEvent.PoweredOffByUser(env.clock.elapsedMs(), env.clock.nowMs(), powerOffAcknowledged))
        while (true) {
            if (powerOffRequested && (poweredOffByUser || abortReason != null)) { poweredOff(); return@flow }
            checkUsable()
            val started = env.clock.elapsedMs()
            try {
                val raw = client.readDataBufRaw()
                val result = client.decodeDataBuf(raw)
                env.rawFrames?.invoke(RawFrame("databuf", raw, result.stopReason))
                polls++
                failures = 0
                val now = env.clock.elapsedMs()
                val wall = env.clock.nowMs()
                for (e in map(result.records, now, wall)) emit(e)
                if (!result.complete) {
                    incompleteBuffers++
                    lastStopReason = result.stopReason
                    emit(DetectorEvent.LinkDiagnostic(now, wall, LinkDiagnosticKind.INCOMPLETE_BUFFER, result.stopReason, recordCounts.toSortedMap()))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: LinkLostException) {
                if (powerOffRequested) { poweredOff(); return@flow }
                throw translate(e)
            } catch (e: DetectorLinkLostException) {
                if (powerOffRequested) { poweredOff(); return@flow }
                throw e
            } catch (e: Exception) {
                if (powerOffRequested) { poweredOff(); return@flow }
                // ProtocolException from the client, or a transport-level DetectorException (a GATT write that
                // failed while the link stayed up): tolerated like before, until it repeats.
                if (e !is ProtocolException && e !is app.fieldtick.detector.DetectorException) throw translate(e)
                checkUsable()
                failures++
                // On the first miss, the signal strength: read locally from the radio (no request to the detector), so
                // it answers even when the detector has gone silent — a good RSSI then rules out range.
                val rssi = if (failures == 1) {
                    try { transport.readRssi() } catch (c: CancellationException) { throw c } catch (_: Exception) { null }
                } else null
                emit(
                    DetectorEvent.LinkDiagnostic(
                        env.clock.elapsedMs(), env.clock.nowMs(), LinkDiagnosticKind.POLL_FAILED,
                        "poll $failures failed: ${e.message}" + (rssi?.let { "; RSSI $it dBm" } ?: ""),
                    ),
                )
                if (failures >= MAX_CONSECUTIVE_FAILURES) throw translate(e)
            }
            delay((pollMs - (env.clock.elapsedMs() - started)).coerceAtLeast(50))
        }
    }

    private fun map(records: List<DataRecord>, now: Long, wall: Long): List<DetectorEvent> {
        val out = ArrayList<DetectorEvent>()
        val realTimes = records.filterIsInstance<DataRecord.RealTime>()
        val stamps = stamper.stamp(realTimes.size, now, wall)
        var rt = 0
        for (r in records) {
            val key = r.javaClass.simpleName + (if (r is DataRecord.Skipped) ":${r.eid}/${r.gid}" else "")
            recordCounts.merge(key, 1, Int::plus)
            when (r) {
                is DataRecord.RealTime -> {
                    val s = stamps[rt++]
                    out += DetectorEvent.Reading(
                        elapsedMs = s.elapsedMs, wallMs = s.wallMs,
                        cps = r.countRate.finiteNonNeg(), cpsErrPct = r.countRateErrPct.finiteNonNeg(),
                        doseRateMicroSvH = Units.doseRateToMicroSvH(r.doseRate).finiteNonNeg(),
                        doseRateErrPct = r.doseRateErrPct.finiteNonNeg(),
                        deviceFiltered = true,
                    )
                }
                is DataRecord.Rare -> out += DetectorEvent.Status(
                    now, wall,
                    batteryPct = r.chargePct.takeIf { it.isFinite() }?.toInt()?.coerceIn(0, 100),
                    temperatureC = r.temperatureC.takeIf { it.isFinite() && it in -60.0..120.0 },
                    accumulatedDoseMicroSv = Units.doseToMicroSv(r.dose).finiteNonNeg(),
                )
                is DataRecord.Event -> out += mapEvent(r, now, wall)
                else -> Unit
            }
        }
        return out
    }

    private fun mapEvent(e: DataRecord.Event, now: Long, wall: Long): List<DetectorEvent> {
        fun alarm(kind: DeviceAlarmKind, level: Int, value: Double?) =
            listOf(DetectorEvent.DeviceAlarm(now, wall, kind, level, value?.finiteNonNeg(), e.code))
        fun notice(kind: NoticeKind) = DetectorEvent.DeviceNotice(now, wall, kind, e.code)
        val dr = e.values[ChannelId.DOSE_RATE]?.let(Units::doseRateToMicroSvH)
        val cr = e.values[ChannelId.COUNT_RATE]
        return when (e.kind) {
            DeviceEventCode.DOSE_RATE_ALARM1 -> alarm(DeviceAlarmKind.DOSE_RATE, 1, dr)
            DeviceEventCode.DOSE_RATE_ALARM2 -> alarm(DeviceAlarmKind.DOSE_RATE, 2, dr)
            DeviceEventCode.DOSE_RATE_OFFSCALE -> alarm(DeviceAlarmKind.DOSE_RATE, DetectorEvent.DeviceAlarm.OUT_OF_SCALE, dr)
            DeviceEventCode.DOSE_ALARM1 -> alarm(DeviceAlarmKind.DOSE, 1, null)
            DeviceEventCode.DOSE_ALARM2 -> alarm(DeviceAlarmKind.DOSE, 2, null)
            DeviceEventCode.DOSE_OFFSCALE -> alarm(DeviceAlarmKind.DOSE, DetectorEvent.DeviceAlarm.OUT_OF_SCALE, null)
            DeviceEventCode.COUNT_RATE_ALARM1 -> alarm(DeviceAlarmKind.COUNT_RATE, 1, cr)
            DeviceEventCode.COUNT_RATE_ALARM2 -> alarm(DeviceAlarmKind.COUNT_RATE, 2, cr)
            DeviceEventCode.COUNT_RATE_OFFSCALE -> alarm(DeviceAlarmKind.COUNT_RATE, DetectorEvent.DeviceAlarm.OUT_OF_SCALE, cr)
            DeviceEventCode.TEMPERATURE_TOO_LOW -> alarm(DeviceAlarmKind.TEMPERATURE_LOW, 0, null)
            DeviceEventCode.TEMPERATURE_TOO_HIGH -> alarm(DeviceAlarmKind.TEMPERATURE_HIGH, 0, null)
            DeviceEventCode.BATTERY_EMPTY_ALARM -> alarm(DeviceAlarmKind.BATTERY, 0, null)
            DeviceEventCode.CHARGE_START -> listOf(notice(NoticeKind.CHARGE_START), DetectorEvent.Status(now, wall, charging = true))
            DeviceEventCode.CHARGE_STOP -> listOf(notice(NoticeKind.CHARGE_STOP), DetectorEvent.Status(now, wall, charging = false))
            DeviceEventCode.DOSE_RESET -> listOf(notice(NoticeKind.DOSE_RESET), DetectorEvent.Status(now, wall, accumulatedDoseMicroSv = 0.0))
            DeviceEventCode.POWER_ON -> listOf(notice(NoticeKind.POWER_ON))
            DeviceEventCode.POWER_OFF -> listOf(notice(NoticeKind.POWER_OFF))
            DeviceEventCode.LOW_BATTERY_SHUTDOWN -> listOf(notice(NoticeKind.LOW_BATTERY_SHUTDOWN))
            DeviceEventCode.CHANGE_DEVICE_PARAMS -> listOf(notice(NoticeKind.SETTINGS_CHANGED))
            DeviceEventCode.USER_EVENT -> listOf(notice(NoticeKind.USER_EVENT))
            DeviceEventCode.TEXT_MESSAGE -> listOf(notice(NoticeKind.TEXT_MESSAGE))
            DeviceEventCode.MEMORY_SNAPSHOT -> listOf(notice(NoticeKind.MEMORY_SNAPSHOT))
            DeviceEventCode.SPECTRUM_RESET -> listOf(notice(NoticeKind.SPECTRUM_RESET))
            null -> listOf(notice(NoticeKind.OTHER))
        }
    }

    // ---- commands -------------------------------------------------------------------------------

    @Suppress("UNCHECKED_CAST")
    override suspend fun <R> perform(command: DetectorCommand<R>): R = opLock.withLock {
        checkUsable()
        val st = settings!!
        when (command) {
            DetectorCommand.LocatorBeep -> client.playLocatorSignal() as R
            is DetectorCommand.SyncTime -> client.setLocalTime(command.localTime) as R
            DetectorCommand.ResetDose ->
                Framing.requireOk(client.execute(Cmd.WR_VIRT_SFR, ByteWriter(4).i32(Vsfr.DOSE_RESET).toByteArray()), "dose reset") as R
            DetectorCommand.ResetSpectrum -> client.resetSpectrum() as R
            is DetectorCommand.ReadSpectrum -> client.readSpectrum(command.accumulated).let {
                DetectorSpectrum(it.counts, it.durationS, listOf(it.a0, it.a1, it.a2), command.accumulated)
            } as R
            is DetectorCommand.SetSoundEnabled -> st.apply(mapOf(SettingKeys.SOUND_ON to SettingKeys.fmt(command.on))) as R
            is DetectorCommand.SetVibrationEnabled -> st.apply(mapOf(SettingKeys.VIBRATION_ON to SettingKeys.fmt(command.on))) as R
            is DetectorCommand.SetAlertSources -> st.apply(buildMap {
                command.sound?.let { put(SettingKeys.SOUND_SOURCES, SettingKeys.fmt(it)) }
                command.vibration?.let { put(SettingKeys.VIBRATION_SOURCES, SettingKeys.fmt(it)) }
            }) as R
            is DetectorCommand.SetDisplay -> st.apply(buildMap {
                command.brightness?.let { put(SettingKeys.DISPLAY_BRIGHTNESS, it.toString()) }
                command.autoOffS?.let { put(SettingKeys.DISPLAY_AUTO_OFF_S, it.toString()) }
                command.orientation?.let { put(SettingKeys.DISPLAY_ORIENTATION, it.name) }
                command.on?.let { put(SettingKeys.DISPLAY_ON, SettingKeys.fmt(it)) }
                command.backlightOn?.let { put(SettingKeys.DISPLAY_BACKLIGHT, SettingKeys.fmt(it)) }
            }) as R
            DetectorCommand.ReadDeviceAlarms -> st.read().alarms() as R
            is DetectorCommand.WriteDeviceAlarms -> {
                st.apply(alarmPatch(command.settings))
                st.read().alarms() as R
            }
            is DetectorCommand.SetDeviceUnits -> st.apply(buildMap {
                command.dose?.let { put(SettingKeys.UNITS_DOSE, it.name) }
                command.countRate?.let { put(SettingKeys.UNITS_COUNT_RATE, it.name) }
            }) as R
            is DetectorCommand.SetDeviceLanguage -> st.apply(mapOf(SettingKeys.LANGUAGE to command.language)) as R
            DetectorCommand.ReadDeviceSettings -> st.read() as R
            is DetectorCommand.RestoreSettings -> st.restore(command, identity!!) as R
            is DetectorCommand.PowerOff -> powerOffNow() as R
            is DetectorCommand.WriteRegister -> st.writeRegister(command.address, command.value) as R
            is DetectorCommand.ReadDiagnostics -> diagnostics(command.experimental) as R
            DetectorCommand.ReadFirmwareInfo -> firmwareInfo(mutableListOf()) as R
            DetectorCommand.ReadRegisters -> registers().first as R
            DetectorCommand.ReadConfigurationText -> client.readConfigurationText() as R
            DetectorCommand.ReadSettingsSnapshot -> DeviceSettingsSnapshot(identity!!, env.clock.nowMs(), st.read().toValues()) as R
        }
    }

    private fun alarmPatch(s: DeviceAlarmSettings): Map<String, String> = buildMap {
        s.doseRateLevelsMicroSvH?.take(2)?.forEachIndexed { i, v -> put(SettingKeys.doseRateAlarm(i + 1), SettingKeys.fmt(v)) }
        s.doseLevelsMicroSv?.take(2)?.forEachIndexed { i, v -> put(SettingKeys.doseAlarm(i + 1), SettingKeys.fmt(v)) }
        s.countRateLevelsCps?.take(2)?.forEachIndexed { i, v -> put(SettingKeys.countRateAlarm(i + 1), SettingKeys.fmt(v)) }
        s.soundSources?.let { put(SettingKeys.SOUND_SOURCES, SettingKeys.fmt(it)) }
        s.vibrationSources?.let { put(SettingKeys.VIBRATION_SOURCES, SettingKeys.fmt(it)) }
        s.soundOn?.let { put(SettingKeys.SOUND_ON, SettingKeys.fmt(it)) }
        s.vibrationOn?.let { put(SettingKeys.VIBRATION_ON, SettingKeys.fmt(it)) }
    }

    /**
     * DEVICE_ON = 0 (cdump `set_device_on(False)`). Units may switch off before replying, so a
     * timeout or link loss afterwards counts as success; a refusal (retcode ≠ 1) is an error and
     * leaves the connection usable.
     */
    private suspend fun powerOffNow(): PowerOffResult {
        powerOffRequested = true
        val acknowledged = try {
            client.powerOff()
            true
        } catch (e: DeviceRejectedException) {
            powerOffRequested = false
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: LinkLostException) {
            false
        } catch (e: DetectorLinkLostException) {
            false
        } catch (e: ResponseTimeoutException) {
            false
        }
        powerOffAcknowledged = acknowledged
        markPoweredOff()
        env.log(if (acknowledged) "detector switched off (acknowledged)" else "detector switched off (link dropped before the reply)")
        client.abort("detector switched off from the app")
        return PowerOffResult(acknowledged)
    }

    // ---- verbose information ----------------------------------------------------------------------

    /** Runs a diagnostic read; failures are recorded (link loss still propagates). */
    private suspend fun <T> attempt(errors: MutableList<String>, what: String, block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: LinkLostException) {
        throw translate(e)
    } catch (e: Exception) {
        checkUsable()
        errors += "$what: ${e.message ?: e.javaClass.simpleName}"
        null
    }

    private suspend fun firmwareInfo(errors: MutableList<String>): FirmwareInfo {
        val v = attempt(errors, "GET_VERSION") { client.readFirmwareVersion() }?.also { firmware = it } ?: firmware
        val sig = attempt(errors, "FW_SIGNATURE") { client.readFirmwareSignature() }
        val model = identity?.model ?: "RadiaCode"
        // SYS_FW_VER_BT is not read: its address is unconfirmed (see readBluetoothFirmwareRaw).
        val components = v?.let(::components).orEmpty()
        val details = buildList {
            sig?.let {
                add(DiagnosticEntry(K.FW_SIGNATURE, "Firmware CRC", it.signatureHex))
                add(DiagnosticEntry(K.FW_FILE, "Firmware file", it.fileName))
                add(DiagnosticEntry(K.FW_ID_STRING, "Firmware id", it.idString))
            }
        }
        val otaPossible = v?.let { it.bootMajor >= 4 }
        return FirmwareInfo(
            components = components,
            details = details,
            updatePath = FirmwareUpdatePath.VendorApp(
                androidPackage = RadiacodeModels.OFFICIAL_APP_PACKAGE,
                fallbackUrls = listOf("https://play.google.com/store/apps/details?id=${RadiacodeModels.OFFICIAL_APP_PACKAGE}", RadiacodeModels.DOWNLOADS_URL),
                bluetoothPossible = otaPossible,
                precautions = listOfNotNull(
                    FirmwareTexts.PRECAUTION_CHARGED, FirmwareTexts.PRECAUTION_PHONE_NEARBY, FirmwareTexts.PRECAUTION_DO_NOT_INTERRUPT,
                    FirmwareTexts.PRECAUTION_USB_OTG.takeIf { otaPossible != true }, FirmwareTexts.PRECAUTION_NOTE_SETTINGS,
                ),
            ),
            status = v?.let {
                evaluateFirmware(
                    model, it.display, RadiacodeModels.latestKnown, RadiacodeModels.MIN_SUPPORTED,
                    listOf(RadiacodeModels.DOSE_FIX to FirmwareTexts.ADVISORY_DOSE_FIX), RadiacodeModels.CHANGELOG_URL,
                )
            },
        )
    }

    /** Register directory (device SFR file, else the catalogue) and every readable register. */
    private suspend fun registers(): Pair<RegisterDirectory, List<RegisterReading>> {
        val dir: SfrDirectory? = try { client.readSfrDirectory().takeIf { it.entries.isNotEmpty() } } catch (e: DeviceRejectedException) { null }
        val infos = VsfrCatalog.merged(dir)
        val readings = client.readRegisters(infos)
        val rows = readings.map { r ->
            RegisterRow(
                address = r.info.addressHex, name = r.info.name,
                type = typeLabel(r.info),
                sizeBytes = r.info.sizeBytes, rawHex = r.rawHex, decoded = r.display, valid = r.valid, note = r.info.note,
            )
        } + infos.filter { it.action || !it.readable }.map {
            RegisterRow(it.addressHex, it.name, typeLabel(it), it.sizeBytes, null, "—", false, it.note ?: "not read")
        }
        return RegisterDirectory(if (dir != null) "device" else "catalog", rows, dir?.unparsedLines.orEmpty()) to readings
    }

    private fun typeLabel(i: app.fieldtick.protocol.SfrInfo): String = when (i.type) {
        app.fieldtick.protocol.SfrType.FLOAT -> "f${i.sizeBytes * 8}"
        app.fieldtick.protocol.SfrType.BOOL -> "bool"
        app.fieldtick.protocol.SfrType.UNKNOWN -> "?${i.sizeBytes * 8}"
        else -> (if (i.signed) "i" else "u") + (i.sizeBytes * 8)
    }

    private suspend fun diagnostics(experimental: Boolean): DetectorDiagnostics {
        val id = identity!!
        val errors = ArrayList<String>()
        val profile = profile!!
        val hwSerial = attempt(errors, "GET_SERIAL") { client.readHardwareSerial() }
        val fw = firmwareInfo(errors)
        val imageInfo = attempt(errors, "FW_IMAGE_GET_INFO") { client.readFirmwareImageInfoRaw() }
        val flash = attempt(errors, "RD_FLASH") { client.readFlashPublicArea() }
        val hwConfig = attempt(errors, "RD_HW_CONFIG") { client.readHardwareConfigRaw() }
        val status = attempt(errors, "GET_STATUS") { client.readStatus() }
        val health = attempt(errors, "health registers") { client.readHealthRegisters() }
        val txPower = attempt(errors, "BLE_TX_PWR") { client.readVsfrBatch(listOf(Vsfr.BLE_TX_PWR)).single() }
        val text = attempt(errors, "TEXT_MESSAGE") { client.readTextMessage() }
        val rssi = attempt(errors, "RSSI") { transport.readRssi() }
        val regs = attempt(errors, "registers") { registers().first }
        val config = client.config?.rawText?.takeIf { client.configSource == "device" }
            ?: attempt(errors, "CONFIGURATION") { client.readConfigurationText() }
        val descriptor = if (experimental) attempt(errors, "FW_DESCRIPTOR") { ExperimentalReads.firmwareDescriptor(client) } else null

        fun e(key: String, label: String, value: String?, raw: String? = null, unit: String? = null, note: String? = null, sensitive: Boolean = false, noteKey: String? = null) =
            value?.let { DiagnosticEntry(key, label, it, raw, unit, note, sensitive, noteKey) }

        val sections = listOf(
            DiagnosticSection(DiagnosticSectionId.IDENTITY, listOfNotNull(
                e(K.VENDOR, "Vendor", id.vendor), e(K.MODEL, "Model", id.model), e(K.SERIAL, "Serial number", id.serial, sensitive = true),
                e(K.HARDWARE_SERIAL, "Hardware serial", hwSerial?.display, sensitive = true),
                e(K.DRIVER, "Driver", driverId), e(K.SIMULATED, "Simulated", if (simulated) "yes" else null),
            )),
            DiagnosticSection(DiagnosticSectionId.FIRMWARE, listOfNotNull(
                fw.components.firstOrNull { it.id == DetectorIdentity.FW_APPLICATION }?.let { e(K.FW_APPLICATION, "Firmware", it.version, note = it.build) },
                fw.components.firstOrNull { it.id == DetectorIdentity.FW_BOOTLOADER }?.let { e(K.FW_BOOTLOADER, "Boot loader", it.version, note = it.build) },
                (fw.updatePath as? FirmwareUpdatePath.VendorApp)?.bluetoothPossible?.let { e(K.FW_OTA_POSSIBLE, "Update over Bluetooth", if (it) "yes" else "no (USB OTG)") },
                fw.status?.latestKnown?.let { e(K.FW_LATEST_KNOWN, "Latest known firmware", it) },
            ) + fw.details + listOfNotNull(
                imageInfo?.let { e(K.FW_IMAGE_INFO, "Image info", "${it.size} B", it.hex, note = "meaning unverified", noteKey = NoteKeys.MEANING_UNVERIFIED) },
            )),
            DiagnosticSection(DiagnosticSectionId.HARDWARE, listOfNotNull(
                e(K.HW_SENSOR, "Sensor", listOfNotNull(profile.sensor, profile.sensorVolumeCm3?.let { "$it cm³" }).joinToString(" ").ifBlank { null }),
                e(K.HW_SENSITIVITY, "Sensitivity (Cs-137)", "%.0f".format(java.util.Locale.ROOT, profile.cpsPerMicroSvH), unit = "cps per µSv/h", note = profile.source,
                    noteKey = NoteKeys.MANUFACTURER_SPEC.takeIf { profile.source.startsWith("manufacturer spec") }),
                flash?.let { e(K.HW_PRODUCT_NAME, "Product", it.productName) },
                flash?.let { e(K.HW_TARGET_FILE, "Target file", it.targetFileName) },
                flash?.let { e(K.HW_USB_IDS, "USB VID:PID", "%04X:%04X".format(it.usbVendorId, it.usbProductId)) },
                flash?.let { e(K.HW_MANUFACTURER, "Manufacturer", it.manufacturer.ifBlank { null }) },
                flash?.let { e(K.HW_TARGET_ID, "Target id", "0x%08X".format(it.targetId)) },
                flash?.let { e(K.HW_BOOT_SIGNATURE, "Boot signature", "0x%08X".format(it.bootSignature), note = if (it.signatureValid) null else "public area signature mismatch") },
                flash?.let { e(K.HW_FLASH_SERIAL, "Product serial (flash)", it.productSerial.ifBlank { null }, sensitive = true) },
                hwConfig?.let { e(K.HW_CONFIG_RAW, "Hardware config", "${it.size} B", it.hex, note = it.printableRuns().joinToString(" ").ifBlank { null }) },
            )),
            DiagnosticSection(DiagnosticSectionId.LIVE, listOfNotNull(
                health?.detectorTemperatureC?.let { e(K.LIVE_TEMPERATURE, "Detector temperature", "%.1f".format(java.util.Locale.ROOT, it), unit = "°C") },
                health?.mcuTemperatureC?.let { e(K.LIVE_MCU_TEMPERATURE, "MCU temperature", "%.1f".format(java.util.Locale.ROOT, it), unit = "°C") },
                health?.mcuVrefMv?.let { e(K.LIVE_MCU_VREF, "MCU reference", "$it", unit = "mV") },
                health?.sipmBiasMv?.let { e(K.LIVE_SIPM_BIAS, "SiPM bias", "$it", unit = "mV") },
                txPower?.let { e(K.LIVE_BLE_TX_POWER, "Bluetooth TX power", "${it and 0xFF}", "%08x".format(it), note = "raw index", noteKey = NoteKeys.RAW_INDEX) },
                rssi?.let { e(K.LIVE_RSSI, "Signal (RSSI)", "$it", unit = "dBm") },
                status?.let { e(K.LIVE_STATUS_FLAGS, "Status flags", it.hex) },
                text?.let { e(K.LIVE_TEXT_MESSAGE, "Device message", it.ifBlank { null }) },
            )),
            DiagnosticSection(DiagnosticSectionId.LINK, listOfNotNull(
                e(K.LINK_MTU, "MTU", "${transport.mtu}"),
                client.exchange?.let { e(K.LINK_EXCHANGE, "Exchange limits", "tx ${it.txSize} / rx ${it.rxSize}", note = "target 0x%08X".format(it.targetId)) },
                e(K.LINK_LAYOUTS, "Record layouts", client.configSource),
                client.config?.let { e(K.LINK_SPEC_FORMAT, "Spectrum format", "v${it.specFormatVersion}") },
            )),
            DiagnosticSection(DiagnosticSectionId.DATA_BUFFER, listOfNotNull(
                e(K.BUF_POLLS, "Polls", "$polls"),
                e(K.BUF_RECORDS, "Records", recordCounts.toSortedMap().entries.joinToString { "${it.key} ${it.value}" }.ifBlank { "0" }),
                e(K.BUF_INCOMPLETE, "Incomplete buffers", "$incompleteBuffers"),
                e(K.BUF_LAST_STOP, "Last decode stop", lastStopReason),
            )),
        ) + listOfNotNull(descriptor?.let {
            DiagnosticSection(DiagnosticSectionId.EXPERIMENTAL, listOf(
                DiagnosticEntry(K.EXP_FW_DESCRIPTOR, "FW descriptor", "${it.size} B", it.hex, note = it.printableRuns().joinToString(" ").ifBlank { null }),
            ))
        })
        return DetectorDiagnostics(id, sections.filter { it.entries.isNotEmpty() }, fw, regs, config, env.clock.nowMs(), errors)
    }

    override suspend fun onClose() {
        client.abort("closed")
    }

    companion object {
        const val POLL_MS = 500L
        /** [DetectorIdentity.extra] key: where the DATA_BUF record layouts came from ("device", "bundled-4.15" …). */
        const val EXTRA_LAYOUTS = "layouts"

        const val MAX_CONSECUTIVE_FAILURES = 3
        private val BASE_CAPABILITIES = setOf(
            Capability.LIVE_COUNT_RATE, Capability.DOSE_RATE, Capability.DEVICE_UNCERTAINTY, Capability.ACCUMULATED_DOSE,
            Capability.BATTERY, Capability.CHARGING_STATE, Capability.TEMPERATURE, Capability.DEVICE_ALARM_EVENTS,
            Capability.SPECTRUM, Capability.SPECTRUM_ACCUMULATED, Capability.SPECTRUM_RESET, Capability.DOSE_RESET,
            Capability.DEVICE_ALARM_LEVELS, Capability.SOUND_CONTROL, Capability.VIBRATION_CONTROL, Capability.ALERT_SOURCES,
            Capability.DISPLAY_CONTROL, Capability.LOCATOR_BEEP, Capability.TIME_SYNC, Capability.DIAGNOSTICS,
            Capability.FIRMWARE_INFO, Capability.REGISTER_BROWSER, Capability.RAW_CONFIG_TEXT, Capability.EXPERIMENTAL_READS,
            Capability.RSSI, Capability.DEVICE_UNITS, Capability.DEVICE_LANGUAGE, Capability.SETTINGS_BACKUP,
            Capability.ENERGY_CALIBRATION_WRITE, Capability.POWER_OFF, Capability.REGISTER_WRITE,
        )

        internal fun capabilitiesFor(spec: RadiacodeSpec) = Capabilities(
            supported = if (spec.languages.size > 1) BASE_CAPABILITIES else BASE_CAPABILITIES - Capability.DEVICE_LANGUAGE,
            nominalReadingIntervalMs = POLL_MS,
            spectrum = SpectrumInfo(channels = 1024, calibrationDegree = 2),
            display = spec.display,
            deviceAlarmLevels = 2,
            alertSources = AlertSource.entries.toSet(),
            deviceAlarms = spec.alarms,
            deviceLanguages = spec.languages,
        )

        /** Capabilities with the bundled 4.15 limits; a connection reports the ones of its own device. */
        val CAPABILITIES: Capabilities by lazy {
            // What the driver can do across firmware: the language choice too (bilingual firmware offers it).
            capabilitiesFor(RadiacodeSpec.from(DeviceConfig.bundled415()).let { RadiacodeSpec(it.autoOffS, it.brightness, it.limits, RadiacodeSettings.LANGUAGES) })
        }

        /**
         * A usable measurement or null. Negative values are not clamped to 0: a wedged detector reporting
         * negative rates must not look like fresh data, and a 0 dose rate could clear an active alarm.
         */
        private fun Double.finiteNonNeg(): Double? = takeIf { it.isFinite() && it >= 0.0 }
    }
}

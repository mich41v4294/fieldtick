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
import app.fieldtick.detector.RestoreReport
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlin.math.roundToLong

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

    // data-buffer statistics for the details screen
    private val recordCounts = java.util.concurrent.ConcurrentHashMap<String, Int>()
    @Volatile private var polls = 0
    @Volatile private var incompleteBuffers = 0
    @Volatile private var lastStopReason: String? = null

    init {
        transport.setLinkListener { if (it is TransportEvent.Disconnected) abort("link lost: ${it.reason}") }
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
        val id = client.handshake(env.clock.localNow())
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
        return HandshakeResult(identity, CAPABILITIES, RadiacodeModels.profileFor(model))
    }

    private fun components(v: FirmwareVersion) = listOf(
        FirmwareComponent(DetectorIdentity.FW_APPLICATION, v.display, v.build.ifBlank { null }),
        FirmwareComponent(DetectorIdentity.FW_BOOTLOADER, v.bootDisplay, v.bootBuild.ifBlank { null }),
    )

    // ---- streaming ------------------------------------------------------------------------------

    override fun events(): Flow<DetectorEvent> = flow {
        var failures = 0
        while (true) {
            checkUsable()
            val started = env.clock.elapsedMs()
            try {
                val raw = client.readDataBufRaw()
                val result = client.decodeDataBuf(raw)
                env.rawFrames?.invoke(RawFrame("databuf", raw, result.stopReason))
                polls++
                failures = 0
                val now = env.clock.elapsedMs()
                val wall = env.clock.wallMs()
                for (e in map(result.records, now, wall)) emit(e)
                if (!result.complete) {
                    incompleteBuffers++
                    lastStopReason = result.stopReason
                    emit(DetectorEvent.LinkDiagnostic(now, wall, LinkDiagnosticKind.INCOMPLETE_BUFFER, result.stopReason, recordCounts.toSortedMap()))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: LinkLostException) {
                throw translate(e)
            } catch (e: DetectorLinkLostException) {
                throw e
            } catch (e: Exception) {
                // ProtocolException from the client, or a transport-level DetectorException (a GATT write that
                // failed while the link stayed up): tolerated like before, until it repeats.
                if (e !is ProtocolException && e !is app.fieldtick.detector.DetectorException) throw translate(e)
                checkUsable()
                failures++
                emit(DetectorEvent.LinkDiagnostic(env.clock.elapsedMs(), env.clock.wallMs(), LinkDiagnosticKind.POLL_FAILED, "poll $failures failed: ${e.message}"))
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
    override suspend fun <R> perform(command: DetectorCommand<R>): R = when (command) {
        DetectorCommand.LocatorBeep -> client.playLocatorSignal() as R
        is DetectorCommand.SyncTime -> client.setLocalTime(command.localTime) as R
        DetectorCommand.ResetDose ->
            Framing.requireOk(client.execute(Cmd.WR_VIRT_SFR, ByteWriter(4).i32(Vsfr.DOSE_RESET).toByteArray()), "dose reset") as R
        DetectorCommand.ResetSpectrum -> client.resetSpectrum() as R
        is DetectorCommand.ReadSpectrum -> client.readSpectrum(command.accumulated).let {
            DetectorSpectrum(it.counts, it.durationS, listOf(it.a0, it.a1, it.a2), command.accumulated)
        } as R
        is DetectorCommand.SetSoundEnabled -> client.setSoundEnabled(command.on) as R
        is DetectorCommand.SetVibrationEnabled -> client.setVibrationEnabled(command.on) as R
        is DetectorCommand.SetAlertSources -> {
            command.sound?.let { client.setSoundEvents(maskOf(it)) }
            command.vibration?.let { client.setVibrationEvents(maskOf(it)) }
            Unit as R
        }
        is DetectorCommand.SetDisplay -> {
            command.brightness?.let { require(it in 0..9) { "brightness must be 0..9" }; client.writeVsfr(Vsfr.DISP_BRT, it) }
            command.autoOffS?.let {
                val code = AUTO_OFF.indexOf(it)
                require(code >= 0) { "auto-off must be one of $AUTO_OFF s" }
                client.writeVsfr(Vsfr.DISP_OFF_TIME, code)
            }
            Unit as R
        }
        DetectorCommand.ReadDeviceAlarms -> readAlarms() as R
        is DetectorCommand.WriteDeviceAlarms -> writeAlarms(command.settings) as R
        is DetectorCommand.ReadDiagnostics -> diagnostics(command.experimental) as R
        DetectorCommand.ReadFirmwareInfo -> firmwareInfo(mutableListOf()) as R
        DetectorCommand.ReadRegisters -> registers().first as R
        DetectorCommand.ReadConfigurationText -> client.readConfigurationText() as R
        DetectorCommand.ReadSettingsSnapshot -> snapshot() as R
        is DetectorCommand.RestoreSettings -> restore(command.snapshot, command.keys) as R
    }

    private fun maskOf(s: Set<AlertSource>): Int = s.fold(0) { m, a -> m or (1 shl a.ordinal) }
    private fun sourcesOf(mask: Long): Set<AlertSource> = AlertSource.entries.filterTo(LinkedHashSet()) { mask and (1L shl it.ordinal) != 0L }

    private val alarmIds = listOf(
        Vsfr.DR_LEV1_uR_h, Vsfr.DR_LEV2_uR_h, Vsfr.CR_LEV1_cp10s, Vsfr.CR_LEV2_cp10s, Vsfr.DS_LEV1_uR, Vsfr.DS_LEV2_uR,
        Vsfr.SOUND_ON, Vsfr.VIBRO_ON, Vsfr.SOUND_CTRL, Vsfr.VIBRO_CTRL,
    )

    private suspend fun readAlarms(): DeviceAlarmSettings {
        val v = client.readVsfrBatch(alarmIds)
        fun pair(a: Long?, b: Long?, f: (Long) -> Double) = if (a != null && b != null) listOf(f(a), f(b)) else null
        return DeviceAlarmSettings(
            doseRateLevelsMicroSvH = pair(v[0], v[1]) { Units.microRHToMicroSvH(it.toDouble()) },
            countRateLevelsCps = pair(v[2], v[3]) { it / 10.0 },
            doseLevelsMicroSv = pair(v[4], v[5]) { it / 100.0 },
            soundOn = v[6]?.let { (it and 0xFF) != 0L },
            vibrationOn = v[7]?.let { (it and 0xFF) != 0L },
            soundSources = v[8]?.let { sourcesOf(it and 0xFFFF) },
            vibrationSources = v[9]?.let { sourcesOf(it and 0xFF) },
        )
    }

    /** Levels first, then masks, then the enables, so the detector never beeps at stale levels; only changed registers are written. */
    private suspend fun writeAlarms(s: DeviceAlarmSettings): DeviceAlarmSettings {
        val before = client.readVsfrBatch(alarmIds)
        val writes = ArrayList<Pair<Int, Long>>()
        s.doseRateLevelsMicroSvH?.let { l -> l.take(2).forEachIndexed { i, x -> writes += alarmIds[i] to Units.microSvHToMicroRH(x).roundToLong().coerceIn(1, MAX_DR_LEVEL) } }
        s.countRateLevelsCps?.let { l -> l.take(2).forEachIndexed { i, x -> writes += alarmIds[2 + i] to (x * 10).roundToLong().coerceAtLeast(1) } }
        s.doseLevelsMicroSv?.let { l -> l.take(2).forEachIndexed { i, x -> writes += alarmIds[4 + i] to (x * 100).roundToLong().coerceAtLeast(1) } }
        s.soundSources?.let { writes += Vsfr.SOUND_CTRL to maskOf(it).toLong() }
        s.vibrationSources?.let { writes += Vsfr.VIBRO_CTRL to (maskOf(it) and CtrlBits.CLICKS.inv()).toLong() }
        s.soundOn?.let { writes += Vsfr.SOUND_ON to if (it) 1L else 0L }
        s.vibrationOn?.let { writes += Vsfr.VIBRO_ON to if (it) 1L else 0L }
        for ((id, value) in writes) {
            if (before[alarmIds.indexOf(id)] == value) continue
            client.writeVsfr(id, value.toInt())
            env.log("device: ${hex32(id)} ${before[alarmIds.indexOf(id)]} → $value")
        }
        return readAlarms()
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
        return DetectorDiagnostics(id, sections.filter { it.entries.isNotEmpty() }, fw, regs, config, env.clock.wallMs(), errors)
    }

    private suspend fun snapshot(): DeviceSettingsSnapshot {
        val infos = SNAPSHOT_REGISTERS.mapNotNull { n -> VsfrCatalog.entries.firstOrNull { it.name == n } }
        val values = client.readVsfrBatch(infos.map { it.address })
        val map = LinkedHashMap<String, String>()
        val raw = LinkedHashMap<String, String>()
        infos.zip(values).forEach { (info, v) ->
            map["reg.${info.name}"] = v?.let { RegisterReading(info, it).display } ?: "invalid"
            if (v != null) raw["reg.${info.name}"] = v.toString()
        }
        return DeviceSettingsSnapshot(
            identity!!, env.clock.wallMs(), map, raw,
            restorableKeys = RESTORE_ORDER.map { "reg.$it" }.toSet() + CALIBRATION_REGISTERS.map { "reg.$it" },
            calibrationKeys = CALIBRATION_REGISTERS.map { "reg.$it" }.toSet(),
        )
    }

    /**
     * Writes the requested snapshot registers that differ from the device: levels, then masks, then the
     * enables and the rest (the detector never beeps at stale levels). The energy calibration goes as one
     * `WR_VIRT_STRING ENERGY_CALIB` (three f32, as cdump's `set_energy_calib`), then is read back.
     */
    private suspend fun restore(snap: DeviceSettingsSnapshot, keys: Set<String>): RestoreReport {
        val written = ArrayList<String>()
        val unchanged = ArrayList<String>()
        val skipped = ArrayList<String>()
        val failed = LinkedHashMap<String, String>()
        val byName = VsfrCatalog.entries.associateBy { it.name }
        val wanted = keys.filter { k ->
            val ok = k in snap.restorableKeys && snap.raw[k]?.toLongOrNull() != null && byName[k.removePrefix("reg.")] != null
            if (!ok) skipped += k
            ok
        }.toSet()
        // ---- plain registers, in a safe order
        val plain = RESTORE_ORDER.map { "reg.$it" }.filter { it in wanted }
        if (plain.isNotEmpty()) {
            val infos = plain.map { byName.getValue(it.removePrefix("reg.")) }
            val current = client.readVsfrBatch(infos.map { it.address })
            plain.forEachIndexed { i, k ->
                val want = snap.raw.getValue(k).toLong()
                if (current[i] == want) { unchanged += k; return@forEachIndexed }
                try {
                    client.writeVsfr(infos[i].address, want.toInt())
                    written += k
                    env.log("restore: ${infos[i].name} ${current[i]} → $want")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: LinkLostException) {
                    throw translate(e)
                } catch (e: Exception) {
                    failed[k] = e.message ?: e.javaClass.simpleName
                }
            }
        }
        // ---- energy calibration (all three coefficients at once; missing ones keep the device value)
        val cal = CALIBRATION_REGISTERS.map { "reg.$it" }
        if (cal.any { it in wanted }) {
            val infos = CALIBRATION_REGISTERS.map { byName.getValue(it) }
            val current = client.readVsfrBatch(infos.map { it.address })
            val target = cal.mapIndexed { i, k -> if (k in wanted) snap.raw.getValue(k).toLong() else current[i] }
            val requested = cal.filter { it in wanted }
            if (target.any { it == null }) {
                requested.forEach { failed[it] = "current calibration unreadable" }
            } else if (target == current) {
                unchanged += requested
            } else {
                try {
                    val floats = target.map { Float.fromBits(it!!.toInt()) }
                    require(floats.all { it.isFinite() }) { "non-finite calibration" }
                    val w = ByteWriter(20).i32(VS.ENERGY_CALIB).i32(12)
                    floats.forEach { w.f32(it) }
                    Framing.requireOk(client.execute(Cmd.WR_VIRT_STRING, w.toByteArray()), "energy calibration")
                    val back = client.readVsfrBatch(infos.map { it.address })
                    if (back == target) written += requested
                    else requested.forEach { failed[it] = "written, but the read-back differs (${back.joinToString()})" }
                    env.log("restore: energy calibration $current → $target (read back $back)")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: LinkLostException) {
                    throw translate(e)
                } catch (e: Exception) {
                    requested.forEach { failed[it] = e.message ?: e.javaClass.simpleName }
                }
            }
        }
        return RestoreReport(written, unchanged, skipped, failed)
    }

    override suspend fun onClose() {
        client.abort("closed")
    }

    companion object {
        const val POLL_MS = 500L
        /** [DetectorIdentity.extra] key: where the DATA_BUF record layouts came from ("device", "bundled-4.15" …). */
        const val EXTRA_LAYOUTS = "layouts"

        /** Registers of the settings snapshot, in display order. */
        val SNAPSHOT_REGISTERS = listOf(
            "CHN_TO_keV_A0", "CHN_TO_keV_A1", "CHN_TO_keV_A2", "DR_LEV1_uR_h", "DR_LEV2_uR_h", "CR_LEV1_cp10s", "CR_LEV2_cp10s",
            "DS_LEV1_uR", "DS_LEV2_uR", "SOUND_ON", "VIBRO_ON", "SOUND_CTRL", "VIBRO_CTRL", "DISP_BRT", "DISP_OFF_TIME", "DISP_DIR",
            "DISP_ON", "DISP_BACKLT_ON", "CPS_FILTER", "DEVICE_LANG", "DS_UNITS", "CR_UNITS", "USE_nSv_h",
        )
        private val CALIBRATION_REGISTERS = listOf("CHN_TO_keV_A0", "CHN_TO_keV_A1", "CHN_TO_keV_A2")
        /** Restorable plain registers in write order: levels, masks, enables, display and units (DISP_ON is state, not a setting). */
        private val RESTORE_ORDER = listOf(
            "DR_LEV1_uR_h", "DR_LEV2_uR_h", "CR_LEV1_cp10s", "CR_LEV2_cp10s", "DS_LEV1_uR", "DS_LEV2_uR",
            "SOUND_CTRL", "VIBRO_CTRL", "SOUND_ON", "VIBRO_ON",
            "DISP_BRT", "DISP_OFF_TIME", "DISP_DIR", "DISP_BACKLT_ON", "CPS_FILTER", "DEVICE_LANG", "DS_UNITS", "CR_UNITS", "USE_nSv_h",
        )
        const val MAX_CONSECUTIVE_FAILURES = 3
        private val AUTO_OFF = listOf(5, 10, 15, 30)
        private const val MAX_DR_LEVEL = 1_000_000L

        val CAPABILITIES = Capabilities(
            supported = setOf(
                Capability.LIVE_COUNT_RATE, Capability.DOSE_RATE, Capability.DEVICE_UNCERTAINTY, Capability.ACCUMULATED_DOSE,
                Capability.BATTERY, Capability.CHARGING_STATE, Capability.TEMPERATURE, Capability.DEVICE_ALARM_EVENTS,
                Capability.SPECTRUM, Capability.SPECTRUM_ACCUMULATED, Capability.SPECTRUM_RESET, Capability.DOSE_RESET,
                Capability.DEVICE_ALARM_LEVELS, Capability.SOUND_CONTROL, Capability.VIBRATION_CONTROL, Capability.ALERT_SOURCES,
                Capability.DISPLAY_CONTROL, Capability.LOCATOR_BEEP, Capability.TIME_SYNC, Capability.DIAGNOSTICS,
                Capability.FIRMWARE_INFO, Capability.REGISTER_BROWSER, Capability.RAW_CONFIG_TEXT, Capability.EXPERIMENTAL_READS,
                Capability.RSSI, Capability.SETTINGS_RESTORE, Capability.CALIBRATION_WRITE,
            ),
            nominalReadingIntervalMs = POLL_MS,
            spectrum = SpectrumInfo(channels = 1024, calibrationDegree = 2),
            display = DisplaySpec(brightnessLevels = 0..9, autoOffChoicesS = AUTO_OFF),
            deviceAlarmLevels = 2,
            alertSources = AlertSource.entries.toSet(),
        )

        /**
         * A usable measurement or null. Negative values are not clamped to 0: a wedged detector reporting
         * negative rates must not look like fresh data, and a 0 dose rate could clear an active alarm.
         */
        private fun Double.finiteNonNeg(): Double? = takeIf { it.isFinite() && it >= 0.0 }
    }
}

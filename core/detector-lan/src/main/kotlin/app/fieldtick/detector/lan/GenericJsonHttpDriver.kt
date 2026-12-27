package app.fieldtick.detector.lan

import app.fieldtick.detector.BaseDetectorConnection
import app.fieldtick.detector.Capabilities
import app.fieldtick.detector.Capability
import app.fieldtick.detector.CustomDetectorConfig
import app.fieldtick.detector.DetectorCommand
import app.fieldtick.detector.DetectorConnection
import app.fieldtick.detector.DetectorDiagnostics
import app.fieldtick.detector.DetectorDriver
import app.fieldtick.detector.DetectorEvent
import app.fieldtick.detector.DetectorIdentity
import app.fieldtick.detector.DetectorLinkLostException
import app.fieldtick.detector.DetectorProfile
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
import app.fieldtick.detector.ReadingStamper
import app.fieldtick.detector.TransportEvent
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * User-configurable JSON HTTP polling configuration, persisted through WP-0's
 * [app.fieldtick.detector.DetectorConfigStore] as a [CustomDetectorConfig] envelope.
 */
@Serializable
data class GenericJsonHttpConfig(
    val url: String = "",
    val pollPeriodMs: Long = DEFAULT_POLL_PERIOD_MS,
    val cpmPath: String? = null,
    val cpsPath: String? = null,
    val doseRateMicroSvHPath: String? = null,
    val batteryPctPath: String? = null,
    val temperatureCPath: String? = null,
    val cpsPerMicroSvH: Double = DEFAULT_CPS_PER_MICRO_SV_H,
    val nsdServiceType: String? = null,
) {
    /** Returns validation problems; empty = valid. */
    fun validate(): List<String> = buildList {
        val parsed = url.trim().toHttpUrlOrNull()
        if (parsed == null || (parsed.scheme != "http" && parsed.scheme != "https")) {
            add("Invalid HTTP/HTTPS URL: '$url'")
        }
        if (pollPeriodMs < MIN_POLL_PERIOD_MS) {
            add("pollPeriodMs must be >= $MIN_POLL_PERIOD_MS ms: $pollPeriodMs")
        }
        if (!cpsPerMicroSvH.isFinite() || cpsPerMicroSvH <= 0.0) {
            add("cpsPerMicroSvH must be > 0: $cpsPerMicroSvH")
        }
        if (cpmPath.isNullOrBlank() && cpsPath.isNullOrBlank()) {
            add("Configure at least one of cpmPath or cpsPath")
        }
        JsonPathExtractor.validateOptional(cpmPath, "cpmPath")?.let(::add)
        JsonPathExtractor.validateOptional(cpsPath, "cpsPath")?.let(::add)
        JsonPathExtractor.validateOptional(doseRateMicroSvHPath, "doseRateMicroSvHPath")?.let(::add)
        JsonPathExtractor.validateOptional(batteryPctPath, "batteryPctPath")?.let(::add)
        JsonPathExtractor.validateOptional(temperatureCPath, "temperatureCPath")?.let(::add)
    }

    /** Encodes this config into a [CustomDetectorConfig] ready for [app.fieldtick.detector.DetectorConfigStore.save]. */
    fun toCustomDetectorConfig(
        id: String,
        displayName: String,
        createdAt: Long = 0L,
    ): CustomDetectorConfig = CustomDetectorConfig(
        id = id,
        driverId = GenericJsonHttpDriver.ID,
        displayName = displayName,
        configJson = json.encodeToString(serializer(), this),
        createdAt = createdAt,
    )

    companion object {
        const val DEFAULT_POLL_PERIOD_MS = 5_000L
        const val MIN_POLL_PERIOD_MS = 1_000L
        const val DEFAULT_CPS_PER_MICRO_SV_H = 175.0 / 60.0
        /** Convenience profile for a minimal gateway; it is not a vendor protocol auto-detection. */
        const val DEFAULT_URL = "http://127.0.0.1/status.json"
        const val DEFAULT_CPM_PATH = "cpm"

        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        /** Decodes a [GenericJsonHttpConfig] from a persisted [CustomDetectorConfig]. */
        fun fromCustomDetectorConfig(custom: CustomDetectorConfig): GenericJsonHttpConfig {
            require(custom.driverId == GenericJsonHttpDriver.ID) {
                "Expected driverId '${GenericJsonHttpDriver.ID}', got '${custom.driverId}'"
            }
            return json.decodeFromString(serializer(), custom.configJson)
        }

        /** Parses raw config JSON or returns null if malformed. */
        fun parseOrNull(configJson: String): GenericJsonHttpConfig? =
            runCatching { json.decodeFromString(serializer(), configJson) }.getOrNull()
    }
}

/**
 * Generic LAN JSON HTTP polling driver for DIY ESP32/gateway radiation monitors.
 *
 * Unknown devices are never auto-claimed; users supply a URL and dot/JSONPath field mappings
 * via [GenericJsonHttpConfig] (persisted through [app.fieldtick.detector.DetectorConfigStore]).
 */
class GenericJsonHttpDriver(
    val config: GenericJsonHttpConfig = GenericJsonHttpConfig(
        url = GenericJsonHttpConfig.DEFAULT_URL,
        cpmPath = GenericJsonHttpConfig.DEFAULT_CPM_PATH,
    ),
    val configDisplayName: String = "JSON HTTP Detector",
) : DetectorDriver {
    override val id = ID
    override val displayName = configDisplayName
    override val vendor = VENDOR

    private val parsedPath: String = config.url.toHttpUrlOrNull()?.encodedPath?.ifBlank { "/" } ?: "/"
    private val effectivePeriodMs: Long = maxOf(config.pollPeriodMs, GenericJsonHttpConfig.MIN_POLL_PERIOD_MS)

    override val links: List<LinkProfile> = listOf(
        LinkProfile.HttpPoll(
            name = configDisplayName,
            path = parsedPath,
            periodMs = effectivePeriodMs,
            nsdServiceType = config.nsdServiceType,
        )
    )

    override val handOffPolicy = HandOffPolicy(exclusiveLink = false)

    override fun create(transport: DetectorTransport, env: DriverEnvironment): DetectorConnection =
        GenericJsonHttpConnection(transport, env, config, configDisplayName, ::storageKey)

    companion object {
        const val ID = "json-http"
        const val VENDOR = "Generic HTTP"
    }
}

class GenericJsonHttpConnection(
    private val transport: DetectorTransport,
    env: DriverEnvironment,
    private val config: GenericJsonHttpConfig,
    private val configDisplayName: String,
    private val storageKey: (String) -> String,
) : BaseDetectorConnection(GenericJsonHttpDriver.ID, env) {

    private companion object { const val MAX_JSON_DEPTH = 64 }

    data class ExtractedReading(
        val cps: Double?,
        val doseRateMicroSvH: Double?,
        val batteryPct: Int?,
        val temperatureC: Double?,
    )

    private sealed interface Item {
        class Ok(val reading: ExtractedReading) : Item
        class Bad(val reason: String) : Item
    }

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val incoming = Channel<Item>(Channel.UNLIMITED)
    private val effectivePeriodMs = maxOf(
        (transport.link as? LinkProfile.HttpPoll)?.periodMs ?: config.pollPeriodMs,
        GenericJsonHttpConfig.MIN_POLL_PERIOD_MS,
    )
    private val stamper = ReadingStamper(effectivePeriodMs)

    @Volatile private var received = 0
    @Volatile private var discarded = 0
    @Volatile private var lastReading: ExtractedReading? = null

    init {
        transport.setInboundHandler { packet ->
            val extracted = extract(packet.bytes)
            if (extracted == null) {
                discarded++
                incoming.trySend(Item.Bad("malformed JSON payload"))
            } else {
                received++
                incoming.trySend(Item.Ok(extracted))
            }
        }
        transport.setLinkListener { ev ->
            when (ev) {
                is TransportEvent.Disconnected -> abort("link lost: ${ev.reason}")
                is TransportEvent.PermissionLost -> abort("permission denied: ${ev.reason}")
                is TransportEvent.Detached -> abort("detached: ${ev.reason}")
                is TransportEvent.BlockedWhileLocked -> abort("blocked while locked: ${ev.reason}")
                is TransportEvent.MtuChanged -> Unit
            }
        }
    }

    private fun extract(raw: ByteArray): ExtractedReading? {
        val text = String(raw, Charsets.UTF_8).trim()
        if (!text.startsWith("{") && !text.startsWith("[")) return null
        if (nestingDepthExceeds(text, MAX_JSON_DEPTH)) return null // untrusted body: no stack-overflowing nesting
        val root: JsonElement = runCatching { json.parseToJsonElement(text) }.getOrNull() ?: return null
        val cpsFromCps = JsonPathExtractor.extractDouble(root, config.cpsPath)?.takeIf { it in 0.0..1e7 }
        val cpsFromCpm = JsonPathExtractor.extractDouble(root, config.cpmPath)?.takeIf { it in 0.0..6e8 }?.div(60.0)
        val cps = cpsFromCps ?: cpsFromCpm
        val dose = JsonPathExtractor.extractDouble(root, config.doseRateMicroSvHPath)?.takeIf { it in 0.0..1e7 }
        val battery = JsonPathExtractor.extractDouble(root, config.batteryPctPath)
            ?.takeIf { it in 0.0..100.0 }
            ?.toInt()
        val temp = JsonPathExtractor.extractDouble(root, config.temperatureCPath)
            ?.takeIf { it in -60.0..120.0 }
        return ExtractedReading(cps = cps, doseRateMicroSvH = dose, batteryPct = battery, temperatureC = temp)
    }

    private fun nestingDepthExceeds(text: String, limit: Int): Boolean {
        var depth = 0
        var inString = false
        var escaped = false
        for (c in text) {
            if (inString) {
                if (escaped) escaped = false else if (c == '\\') escaped = true else if (c == '"') inString = false
            } else when (c) {
                '"' -> inString = true
                '{', '[' -> if (++depth > limit) return true
                '}', ']' -> depth--
            }
        }
        return false
    }

    /** The endpoint without credentials or query (tokens often live there): for identity, serial and diagnostics. */
    private val displayUrl: String = config.url.trim().toHttpUrlOrNull()
        ?.newBuilder()?.username("")?.password("")?.query(null)?.fragment(null)?.build()?.toString()
        ?: config.url.substringBefore('?').substringBefore('#').substringAfter("://", config.url).let { it.substringAfter('@') }

    override fun onAbort(reason: String) {
        incoming.close(DetectorLinkLostException(reason))
    }

    override suspend fun onClose() {
        incoming.close()
    }

    override suspend fun doHandshake(): HandshakeResult {
        val serial = transport.peerAddress?.takeIf { it.isNotBlank() } ?: displayUrl.ifBlank { "json-http" }
        val model = transport.peerName?.takeIf { it.isNotBlank() } ?: configDisplayName
        val identity = DetectorIdentity(
            driverId = driverId,
            vendor = GenericJsonHttpDriver.VENDOR,
            model = model,
            serial = serial,
            firmware = listOf(FirmwareComponent(DetectorIdentity.FW_APPLICATION, "unknown")),
            storageKey = storageKey(serial),
            extra = buildMap {
                put("url", displayUrl)
                config.cpmPath?.let { put("cpmPath", it) }
                config.cpsPath?.let { put("cpsPath", it) }
                config.doseRateMicroSvHPath?.let { put("doseRatePath", it) }
                config.batteryPctPath?.let { put("batteryPath", it) }
                config.temperatureCPath?.let { put("temperaturePath", it) }
            },
        )
        val supported = buildSet {
            add(Capability.LIVE_COUNT_RATE)
            if (!config.doseRateMicroSvHPath.isNullOrBlank()) add(Capability.DOSE_RATE)
            if (!config.batteryPctPath.isNullOrBlank()) add(Capability.BATTERY)
            if (!config.temperatureCPath.isNullOrBlank()) add(Capability.TEMPERATURE)
            add(Capability.DIAGNOSTICS)
            add(Capability.FIRMWARE_INFO)
        }
        val caps = Capabilities(supported = supported, nominalReadingIntervalMs = effectivePeriodMs)
        val profile = DetectorProfile(
            cpsPerMicroSvH = config.cpsPerMicroSvH.takeIf { it.isFinite() && it > 0 } ?: GenericJsonHttpConfig.DEFAULT_CPS_PER_MICRO_SV_H,
            source = "User-configured JSON HTTP endpoint",
        )
        return HandshakeResult(identity, caps, profile)
    }

    override fun events(): Flow<DetectorEvent> = flow {
        while (true) {
            checkUsable()
            val item = try {
                incoming.receive()
            } catch (e: ClosedReceiveChannelException) {
                checkUsable()
                throw DetectorLinkLostException("stream closed")
            }
            val now = env.clock.elapsedMs()
            val wall = env.clock.wallMs()
            when (item) {
                is Item.Bad -> emit(DetectorEvent.LinkDiagnostic(now, wall, LinkDiagnosticKind.FRAME_DISCARDED, item.reason))
                is Item.Ok -> {
                    val prev = lastReading
                    val r = item.reading
                    lastReading = r
                    if (r.cps == null) {
                        emit(DetectorEvent.LinkDiagnostic(now, wall, LinkDiagnosticKind.FRAME_DISCARDED, "JSON missing configured cpm/cps field"))
                    } else {
                        val st = stamper.stamp(1, now, wall).single()
                        emit(
                            DetectorEvent.Reading(
                                elapsedMs = st.elapsedMs,
                                wallMs = st.wallMs,
                                cps = r.cps,
                                doseRateMicroSvH = if (!config.doseRateMicroSvHPath.isNullOrBlank()) r.doseRateMicroSvH else null,
                                intervalMs = effectivePeriodMs,
                            ),
                        )
                    }
                    val emitBattery = !config.batteryPctPath.isNullOrBlank() && r.batteryPct != null && (prev == null || prev.batteryPct != r.batteryPct)
                    val emitTemp = !config.temperatureCPath.isNullOrBlank() && r.temperatureC != null && (prev == null || prev.temperatureC != r.temperatureC)
                    if (emitBattery || emitTemp) {
                        emit(
                            DetectorEvent.Status(
                                elapsedMs = now,
                                wallMs = wall,
                                batteryPct = if (emitBattery) r.batteryPct else null,
                                temperatureC = if (emitTemp) r.temperatureC else null,
                            ),
                        )
                    }
                }
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    override suspend fun <R> perform(command: DetectorCommand<R>): R = when (command) {
        DetectorCommand.ReadFirmwareInfo -> FirmwareInfo(
            components = identity!!.firmware,
            details = listOf(DiagnosticEntry("link.url", "URL", displayUrl)),
            updatePath = FirmwareUpdatePath.Unknown,
        ) as R
        is DetectorCommand.ReadDiagnostics -> diagnostics() as R
        DetectorCommand.ReadSettingsSnapshot -> DeviceSettingsSnapshot(
            identity!!,
            env.clock.wallMs(),
            buildMap {
                put("url", displayUrl)
                put("poll_period_ms", "$effectivePeriodMs")
                config.cpmPath?.let { put("cpm_path", it) }
                config.cpsPath?.let { put("cps_path", it) }
                config.doseRateMicroSvHPath?.let { put("dose_rate_path", it) }
                config.batteryPctPath?.let { put("battery_path", it) }
                config.temperatureCPath?.let { put("temperature_path", it) }
            },
        ) as R
        else -> throw IllegalStateException("${command.name} reached perform() without capability")
    }

    private fun diagnostics(): DetectorDiagnostics = DetectorDiagnostics(
        identity = identity!!,
        sections = listOf(
            DiagnosticSection(
                DiagnosticSectionId.IDENTITY,
                listOf(
                    DiagnosticEntry(DiagnosticKeys.VENDOR, "Vendor", GenericJsonHttpDriver.VENDOR),
                    DiagnosticEntry(DiagnosticKeys.MODEL, "Model", configDisplayName),
                    DiagnosticEntry(DiagnosticKeys.SERIAL, "Endpoint", identity!!.serial, sensitive = true),
                    DiagnosticEntry(DiagnosticKeys.DRIVER, "Driver", driverId),
                ),
            ),
            DiagnosticSection(
                DiagnosticSectionId.LINK,
                listOf(
                    DiagnosticEntry("link.url", "URL", displayUrl),
                    DiagnosticEntry("link.poll_period_ms", "Poll period", "$effectivePeriodMs", unit = "ms"),
                    DiagnosticEntry("link.received", "Valid responses", "$received"),
                    DiagnosticEntry("link.discarded", "Discarded responses", "$discarded"),
                ),
            ),
        ),
        firmware = FirmwareInfo(identity!!.firmware, updatePath = FirmwareUpdatePath.Unknown),
        registers = null,
        configurationText = null,
        collectedAtWallMs = env.clock.wallMs(),
    )
}

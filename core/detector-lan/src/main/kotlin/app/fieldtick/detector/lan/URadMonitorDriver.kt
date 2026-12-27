package app.fieldtick.detector.lan

import app.fieldtick.detector.BaseDetectorConnection
import app.fieldtick.detector.Capabilities
import app.fieldtick.detector.Capability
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
import app.fieldtick.detector.NsdMatcher
import app.fieldtick.detector.ReadingStamper
import app.fieldtick.detector.TransportEvent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * uRADMonitor local HTTP `/j` JSON parser (pure functions).
 *
 * Format observed by `weewx-uradmon` and uRADMonitorX (survey §2.9):
 * `GET http://<ip>/j` →
 * `{"data":{"id":"82000012","type":"A3","cpm":18,"temperature":22.5,"pressure":101325,"humidity":45.2,"uptime":12345}}`.
 *
 * uRADMonitor hardware is sensitive to frequent polling; callers must enforce at least
 * [MIN_POLL_PERIOD_MS] (20 s) between requests.
 */
object URadMonitorProtocol {
    const val DEFAULT_PATH = "/j"
    /** Minimum allowed HTTP poll period (20 s). */
    const val MIN_POLL_PERIOD_MS = 20_000L
    const val MAX_CPM = 600_000_000.0
    const val MIN_TEMP_C = -60.0
    const val MAX_TEMP_C = 120.0

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    data class Snapshot(
        val id: String?,
        val type: String?,
        val cpm: Double?,
        val temperatureC: Double?,
        val pressurePa: Double?,
        val humidityPct: Double?,
        val uptimeS: Double?,
        val swVersion: String?,
        val hwVersion: String?,
    ) {
        val cps: Double? get() = cpm?.div(60.0)
    }

    /** Clamps any requested poll interval up to the uRADMonitor minimum (20 s). */
    fun clampPollPeriodMs(requestedMs: Long): Long = maxOf(requestedMs, MIN_POLL_PERIOD_MS)

    /** Parses a raw `/j` JSON body, or returns null when malformed or missing `data`. */
    fun parse(raw: ByteArray): Snapshot? = parse(String(raw, Charsets.UTF_8))

    fun parse(text: String): Snapshot? {
        val trimmed = text.trim()
        if (!trimmed.startsWith("{")) return null
        val root = runCatching { json.parseToJsonElement(trimmed).jsonObject }.getOrNull() ?: return null
        val data = (root["data"] as? JsonObject) ?: return null
        val cpm = JsonPathExtractor.extractDouble(data, "cpm")?.takeIf { it in 0.0..MAX_CPM }
        val temp = JsonPathExtractor.extractDouble(data, "temperature")?.takeIf { it in MIN_TEMP_C..MAX_TEMP_C }
        val pressure = JsonPathExtractor.extractDouble(data, "pressure")?.takeIf { it >= 0.0 }
        val humidity = JsonPathExtractor.extractDouble(data, "humidity")?.takeIf { it in 0.0..100.0 }
        val uptime = JsonPathExtractor.extractDouble(data, "uptime")?.takeIf { it >= 0.0 }
        return Snapshot(
            id = JsonPathExtractor.extractString(data, "id"),
            type = JsonPathExtractor.extractString(data, "type"),
            cpm = cpm,
            temperatureC = temp,
            pressurePa = pressure,
            humidityPct = humidity,
            uptimeS = uptime,
            swVersion = JsonPathExtractor.extractString(data, "sw"),
            hwVersion = JsonPathExtractor.extractString(data, "hw"),
        )
    }
}

/**
 * Stationary uRADMonitor (A3 / KIT1 / D) over local HTTP `GET /j` JSON.
 *
 * Enforces a minimum 20 s poll period on both the declared [LinkProfile.HttpPoll] and any
 * [HttpPollTransport] bound to it.
 */
class URadMonitorDriver(
    requestedPollPeriodMs: Long = URadMonitorProtocol.MIN_POLL_PERIOD_MS,
    path: String = URadMonitorProtocol.DEFAULT_PATH,
    val cpsPerMicroSvH: Double = ESTIMATED_CPS_PER_MICRO_SV_H,
) : DetectorDriver {
    override val id = ID
    override val displayName = "uRADMonitor"
    override val vendor = VENDOR

    val pollPeriodMs: Long = URadMonitorProtocol.clampPollPeriodMs(requestedPollPeriodMs)

    override val links: List<LinkProfile> = listOf(
        LinkProfile.HttpPoll(
            name = "uRADMonitor HTTP",
            path = path,
            periodMs = pollPeriodMs,
            nsdServiceType = "_http._tcp",
        )
    )

    override val nsdMatcher = NsdMatcher(
        serviceType = "_http._tcp",
        namePattern = Regex("uradmonitor", RegexOption.IGNORE_CASE),
    )

    /** Read-only HTTP endpoint: multiple clients may poll (subject to the 20 s minimum). */
    override val handOffPolicy = HandOffPolicy(exclusiveLink = false)

    override fun create(transport: DetectorTransport, env: DriverEnvironment): DetectorConnection =
        URadMonitorConnection(transport, env, pollPeriodMs, cpsPerMicroSvH, ::storageKey)

    companion object {
        const val ID = "uradmonitor"
        const val VENDOR = "uRADMonitor"
        /** Estimated SBM-20 sensitivity (~175 cpm / µSv/h ≈ 2.92 cps / µSv/h); user can override. */
        const val ESTIMATED_CPS_PER_MICRO_SV_H = 175.0 / 60.0
    }
}

class URadMonitorConnection(
    private val transport: DetectorTransport,
    env: DriverEnvironment,
    private val configuredPollPeriodMs: Long,
    private val cpsPerMicroSvH: Double,
    private val storageKey: (String) -> String,
) : BaseDetectorConnection(URadMonitorDriver.ID, env) {

    private sealed interface Item {
        class Ok(val snap: URadMonitorProtocol.Snapshot) : Item
        class Bad(val reason: String) : Item
    }

    private val incoming = Channel<Item>(Channel.UNLIMITED)
    private val effectivePeriodMs = URadMonitorProtocol.clampPollPeriodMs(
        (transport.link as? LinkProfile.HttpPoll)?.periodMs ?: configuredPollPeriodMs,
    )
    private val stamper = ReadingStamper(effectivePeriodMs)

    @Volatile private var lastSnap: URadMonitorProtocol.Snapshot? = null
    /** The first valid response, for the identity (the unit's own id is its stable storage key; the IP is not). */
    private val firstSnap = CompletableDeferred<URadMonitorProtocol.Snapshot>()
    @Volatile private var received = 0
    @Volatile private var discarded = 0

    init {
        transport.setInboundHandler { packet ->
            val snap = URadMonitorProtocol.parse(packet.bytes)
            if (snap == null) {
                discarded++
                incoming.trySend(Item.Bad("malformed uRADMonitor JSON"))
            } else {
                received++
                firstSnap.complete(snap)
                incoming.trySend(Item.Ok(snap))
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

    override fun onAbort(reason: String) {
        incoming.close(DetectorLinkLostException(reason))
        firstSnap.completeExceptionally(DetectorLinkLostException(reason))
    }

    override suspend fun onClose() {
        incoming.close()
        firstSnap.completeExceptionally(DetectorLinkLostException("closed"))
    }

    override suspend fun doHandshake(): HandshakeResult {
        // The transport polls right after connecting: wait briefly for the first body to learn the unit's id/type.
        val snap = lastSnap ?: withTimeoutOrNull(FIRST_RESPONSE_TIMEOUT_MS) { firstSnap.await() }
        val serial = snap?.id ?: transport.peerAddress?.takeIf { it.isNotBlank() } ?: "uradmonitor"
        val model = snap?.type?.let { "uRADMonitor $it" } ?: transport.peerName?.takeIf { it.isNotBlank() } ?: "uRADMonitor"
        val fw = snap?.swVersion ?: "unknown"
        val identity = DetectorIdentity(
            driverId = driverId,
            vendor = URadMonitorDriver.VENDOR,
            model = model,
            serial = serial,
            firmware = listOf(FirmwareComponent(DetectorIdentity.FW_APPLICATION, fw)),
            hardwareRevision = snap?.hwVersion,
            storageKey = storageKey(serial),
            extra = mapOf("pollPeriodMs" to "$effectivePeriodMs"),
        )
        val caps = Capabilities(
            supported = setOf(
                Capability.LIVE_COUNT_RATE,
                Capability.TEMPERATURE,
                Capability.DIAGNOSTICS,
                Capability.FIRMWARE_INFO,
            ),
            nominalReadingIntervalMs = effectivePeriodMs,
        )
        val profile = DetectorProfile(
            cpsPerMicroSvH = cpsPerMicroSvH,
            sensor = "GM tube (derived)",
            source = "Estimated (~175 cpm per µSv/h SBM-20 equivalent). uRADMonitor /j reports CPM only.",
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
                    val prev = lastSnap
                    val s = item.snap
                    lastSnap = s
                    val cps = s.cps
                    if (cps == null) {
                        emit(DetectorEvent.LinkDiagnostic(now, wall, LinkDiagnosticKind.FRAME_DISCARDED, "uRADMonitor JSON missing numeric cpm"))
                    } else {
                        val st = stamper.stamp(1, now, wall).single()
                        emit(DetectorEvent.Reading(st.elapsedMs, st.wallMs, cps = cps, intervalMs = effectivePeriodMs))
                    }
                    if (s.temperatureC != null && (prev == null || prev.temperatureC != s.temperatureC)) {
                        emit(DetectorEvent.Status(now, wall, temperatureC = s.temperatureC))
                    }
                }
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    override suspend fun <R> perform(command: DetectorCommand<R>): R = when (command) {
        DetectorCommand.ReadFirmwareInfo -> firmwareInfo() as R
        is DetectorCommand.ReadDiagnostics -> diagnostics() as R
        DetectorCommand.ReadSettingsSnapshot -> DeviceSettingsSnapshot(
            identity!!,
            env.clock.wallMs(),
            mapOf("poll_period_ms" to "$effectivePeriodMs"),
        ) as R
        else -> throw IllegalStateException("${command.name} reached perform() without capability")
    }

    private fun firmwareInfo(): FirmwareInfo = FirmwareInfo(
        components = listOf(FirmwareComponent(DetectorIdentity.FW_APPLICATION, lastSnap?.swVersion ?: "unknown")),
        details = listOfNotNull(
            lastSnap?.hwVersion?.let { DiagnosticEntry("hw.revision", "Hardware", it) },
            lastSnap?.type?.let { DiagnosticEntry(DiagnosticKeys.HW_PRODUCT_NAME, "Type", it) },
        ),
        updatePath = FirmwareUpdatePath.Unknown,
    )

    private fun diagnostics(): DetectorDiagnostics {
        val s = lastSnap
        return DetectorDiagnostics(
            identity = identity!!,
            sections = listOf(
                DiagnosticSection(
                    DiagnosticSectionId.IDENTITY,
                    listOfNotNull(
                        DiagnosticEntry(DiagnosticKeys.VENDOR, "Vendor", URadMonitorDriver.VENDOR),
                        DiagnosticEntry(DiagnosticKeys.MODEL, "Model", s?.type?.let { "uRADMonitor $it" } ?: "uRADMonitor"),
                        DiagnosticEntry(DiagnosticKeys.SERIAL, "ID", s?.id ?: identity!!.serial, sensitive = true),
                        DiagnosticEntry(DiagnosticKeys.DRIVER, "Driver", driverId),
                    ),
                ),
                DiagnosticSection(
                    DiagnosticSectionId.LIVE,
                    listOfNotNull(
                        s?.temperatureC?.let { DiagnosticEntry(DiagnosticKeys.LIVE_TEMPERATURE, "Temperature", "$it", unit = "°C") },
                        s?.pressurePa?.let { DiagnosticEntry("live.pressure", "Pressure", "$it", unit = "Pa") },
                        s?.humidityPct?.let { DiagnosticEntry("live.humidity", "Humidity", "$it", unit = "%") },
                        s?.uptimeS?.let { DiagnosticEntry("live.uptime", "Uptime", "$it", unit = "s") },
                    ),
                ),
                DiagnosticSection(
                    DiagnosticSectionId.LINK,
                    listOfNotNull(
                        transport.peerAddress?.let { DiagnosticEntry("link.url", "URL", it) },
                        DiagnosticEntry("link.poll_period_ms", "Poll period", "$effectivePeriodMs", unit = "ms"),
                        DiagnosticEntry("link.received", "Valid responses", "$received"),
                        DiagnosticEntry("link.discarded", "Discarded responses", "$discarded"),
                    ),
                ),
            ),
            firmware = firmwareInfo(),
            registers = null,
            configurationText = null,
            collectedAtWallMs = env.clock.wallMs(),
        )
    }

    private companion object {
        /** The transport polls immediately after connecting; this is how long the identity waits for that first body. */
        const val FIRST_RESPONSE_TIMEOUT_MS = 3_000L
    }
}

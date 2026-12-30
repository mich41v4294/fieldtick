package app.fieldtick.engine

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
import app.fieldtick.detector.DetectorTransport
import app.fieldtick.detector.DiagnosticEntry
import app.fieldtick.detector.DiagnosticSection
import app.fieldtick.detector.DiagnosticSectionId
import app.fieldtick.detector.DriverEnvironment
import app.fieldtick.detector.FirmwareComponent
import app.fieldtick.detector.HandshakeResult
import app.fieldtick.detector.LinkProfile
import app.fieldtick.detector.ReadingStamper
import app.fieldtick.detector.SimulatedDetectorDriver
import app.fieldtick.detector.TransportEvent
import app.fieldtick.detector.testkit.LoopbackStreamTransport
import app.fieldtick.detector.testkit.SimulatedStreamPeer
import app.fieldtick.detector.testkit.StreamPeerLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch

/**
 * A minimal count-only push detector for the capability-gating tests: text `CPS:<n>` lines at 1 Hz
 * over a loopback stream, no dose rate, no spectrum, no device alarms, no display/sound controls —
 * the shape the old ScintiCore placeholder simulator used to cover. Beeps and time syncs are
 * counted, never applied. Sensitivity 50 cps per µSv/h so the app's derived dose rate is checkable.
 */
class CountOnlyTestDriver : SimulatedDetectorDriver {
    override val id = "count-only-test"
    override val displayName = "Count-only test detector"
    override val vendor = "FieldTick"
    override val sensorKind = app.fieldtick.detector.DetectorSensorKind.UNKNOWN
    override val links: List<LinkProfile> = listOf(LinkProfile.Tcp("count-only-test (loopback)"))
    override val matcher = AdvertisementMatcher.NONE
    override val experimental = true

    override fun newSimulatorTransport(scope: CoroutineScope): DetectorTransport =
        LoopbackStreamTransport(links.first(), CountOnlyPeer(scope))

    override fun create(transport: DetectorTransport, env: DriverEnvironment): DetectorConnection =
        CountOnlyConnection(transport, env)
}

private class CountOnlyPeer(private val scope: CoroutineScope) : SimulatedStreamPeer {
    private lateinit var link: StreamPeerLink
    private var job: Job? = null
    var beeps = 0
        private set
    var timeSyncs = 0
        private set

    override fun attach(link: StreamPeerLink) {
        this.link = link
        job = scope.launch {
            var n = 0
            while (true) {
                delay(1_000)
                n++
                link.send("CPS:${40 + n % 3}\n".toByteArray())
            }
        }
    }

    override suspend fun onWrite(data: ByteArray) {
        when (String(data).trim()) {
            "BEEP" -> beeps++
            "TIME" -> timeSyncs++
        }
    }
}

private class CountOnlyConnection(
    private val transport: DetectorTransport,
    env: DriverEnvironment,
) : BaseDetectorConnection(CountOnlyTestDriver().id, env) {

    private val data = Channel<String>(Channel.UNLIMITED)
    private val stamper = ReadingStamper(1_000)

    init {
        transport.setInboundHandler { p ->
            if (p.channel is LinkChannel.Stream) data.trySend(String(p.bytes).trim())
        }
        transport.setLinkListener { if (it is TransportEvent.Disconnected) abort("link lost: ${it.reason}") }
    }

    override fun onAbort(reason: String) {
        data.close(DetectorLinkLostException(reason))
    }

    override suspend fun onClose() {
        data.close()
    }

    override suspend fun doHandshake(): HandshakeResult {
        val identity = DetectorIdentity(
            driverId = driverId, vendor = "FieldTick", model = "Count-only test", serial = "TEST-0001",
            firmware = listOf(FirmwareComponent(DetectorIdentity.FW_APPLICATION, "1.0")),
            simulated = true,
            storageKey = CountOnlyTestDriver().storageKey("TEST-0001"),
        )
        val caps = Capabilities(
            supported = setOf(
                Capability.LIVE_COUNT_RATE, Capability.INTERVAL_COUNTS, Capability.TIME_SYNC,
                Capability.LOCATOR_BEEP, Capability.DIAGNOSTICS,
            ),
            nominalReadingIntervalMs = 1_000,
        )
        val profile = DetectorProfile(cpsPerMicroSvH = 50.0, source = "test fixture")
        return HandshakeResult(identity, caps, profile)
    }

    override fun events(): Flow<DetectorEvent> = flow {
        while (true) {
            checkUsable()
            val line = try {
                data.receive()
            } catch (e: ClosedReceiveChannelException) {
                checkUsable()
                throw DetectorLinkLostException("closed")
            }
            val cps = line.removePrefix("CPS:").trim().toIntOrNull() ?: continue
            val now = env.clock.elapsedMs()
            val wall = env.clock.wallMs()
            val s = stamper.stamp(1, now, wall).single()
            emit(DetectorEvent.Reading(s.elapsedMs, s.wallMs, cps = cps.toDouble(), counts = cps.toLong(), intervalMs = 1_000))
        }
    }

    @Suppress("UNCHECKED_CAST")
    override suspend fun <R> perform(command: DetectorCommand<R>): R = when (command) {
        DetectorCommand.LocatorBeep -> {
            transport.write("BEEP\n".toByteArray())
            Unit as R
        }
        is DetectorCommand.SyncTime -> {
            transport.write("TIME\n".toByteArray())
            Unit as R
        }
        is DetectorCommand.ReadDiagnostics -> DetectorDiagnostics(
            identity = identity!!,
            sections = listOf(DiagnosticSection(DiagnosticSectionId.IDENTITY, listOf(
                DiagnosticEntry("model", "Model", identity!!.model),
            ))),
            firmware = null,
            registers = null,
            configurationText = null,
            collectedAtWallMs = env.clock.wallMs(),
        ) as R
        else -> throw IllegalStateException("${command.name} reached perform() without capability")
    }
}
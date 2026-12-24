package app.fieldtick.detector.lan

import app.fieldtick.detector.Advertisement
import app.fieldtick.detector.DetectorClock
import app.fieldtick.detector.DetectorDriver
import app.fieldtick.detector.DiscoveredEndpoint
import app.fieldtick.detector.testkit.DetectorConformanceSuite
import app.fieldtick.detector.testkit.LoopbackStreamTransport
import app.fieldtick.detector.testkit.SimulatedDetector
import app.fieldtick.detector.testkit.SimulatedStreamPeer
import app.fieldtick.detector.testkit.StreamPeerLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class URadMonitorSimulatedDetector(
    scope: CoroutineScope,
    private val cpm: Double = 60.0,
) : SimulatedDetector {
    private var job: Job? = null
    private var truncateNext = false
    private val driver = URadMonitorDriver()
    override val transport = LoopbackStreamTransport(
        link = driver.links.single(),
        peer = object : SimulatedStreamPeer {
            override fun attach(link: StreamPeerLink) {
                job = scope.launch {
                    while (true) {
                        delay(URadMonitorProtocol.MIN_POLL_PERIOD_MS)
                        val json = """{"data":{"id":"82000012","type":"A3","cpm":$cpm,"temperature":21.5,"pressure":101300,"humidity":48.0,"uptime":500}}"""
                        val payload = if (truncateNext) {
                            truncateNext = false
                            json.substring(0, json.length / 2)
                        } else {
                            json
                        }
                        link.send(payload.toByteArray(Charsets.UTF_8))
                    }
                }
            }
        },
        peerAddress = "http://192.0.2.50/j",
        peerName = "uRADMonitor-82000012",
    )
    override val advertisement: Advertisement? = null
    override val endpoint: DiscoveredEndpoint = DiscoveredEndpoint.Lan(
        host = "192.0.2.50",
        port = 80,
        serviceType = "_http._tcp",
        serviceName = "uRADMonitor-82000012",
    )
    override val trueCps: Double = cpm / 60.0
    override fun dropLink() { job?.cancel(); transport.drop() }
    override fun injectGarbage(bytes: ByteArray) = transport.injectGarbage(bytes)
    override fun truncateNextFrame(): Boolean { truncateNext = true; return true }
}

class URadMonitorConformanceTest : DetectorConformanceSuite() {
    override val driver: DetectorDriver = URadMonitorDriver()
    override val streamMs: Long = 80_000L
    override fun newDetector(clock: DetectorClock, scope: CoroutineScope) = URadMonitorSimulatedDetector(scope)
}

class GenericJsonHttpSimulatedDetector(
    scope: CoroutineScope,
    private val config: GenericJsonHttpConfig,
    private val cpm: Double = 120.0,
) : SimulatedDetector {
    private var job: Job? = null
    private var truncateNext = false
    private val driver = GenericJsonHttpDriver(config, "ESP32 Lab")
    override val transport = LoopbackStreamTransport(
        link = driver.links.single(),
        peer = object : SimulatedStreamPeer {
            override fun attach(link: StreamPeerLink) {
                job = scope.launch {
                    while (true) {
                        delay(config.pollPeriodMs)
                        val dose = (cpm / 60.0) / config.cpsPerMicroSvH
                        val json = """{"data":{"cpm":$cpm,"dose":$dose},"battery":91,"temp":23.4}"""
                        val payload = if (truncateNext) {
                            truncateNext = false
                            json.substring(0, json.length / 2)
                        } else {
                            json
                        }
                        link.send(payload.toByteArray(Charsets.UTF_8))
                    }
                }
            }
        },
        peerAddress = config.url,
        peerName = "ESP32 Lab",
    )
    override val advertisement: Advertisement? = null
    override val trueCps: Double = cpm / 60.0
    override fun dropLink() { job?.cancel(); transport.drop() }
    override fun injectGarbage(bytes: ByteArray) = transport.injectGarbage(bytes)
    override fun truncateNextFrame(): Boolean { truncateNext = true; return true }
}

class GenericJsonHttpConformanceTest : DetectorConformanceSuite() {
    private val cfg = GenericJsonHttpConfig(
        url = "http://192.0.2.80/status.json",
        pollPeriodMs = 2_000L,
        cpmPath = "data.cpm",
        doseRateMicroSvHPath = "data.dose",
        batteryPctPath = "battery",
        temperatureCPath = "temp",
    )
    override val driver: DetectorDriver = GenericJsonHttpDriver(cfg, "ESP32 Lab")
    override val discoveredByBleScan: Boolean = false
    override fun newDetector(clock: DetectorClock, scope: CoroutineScope) = GenericJsonHttpSimulatedDetector(scope, cfg)
}

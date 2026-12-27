package app.fieldtick.detector.radpro

import app.fieldtick.detector.DetectorClock
import app.fieldtick.detector.testkit.SimulatedStreamPeer
import app.fieldtick.detector.testkit.StreamPeerLink
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * In-memory Rad Pro serial simulator implementing [SimulatedStreamPeer] for unit and conformance tests.
 * Responds to the read-only `GET` commands defined in `docs/comm.md` using virtual [clock] time.
 */
class FakeRadPro(
    private val clock: DetectorClock,
    val hardwareId: String = "FS2011 (STM32F051C8)",
    val softwareId: String = "Rad Pro 2.0",
    val deviceId: String = "9748af1b",
    val sensitivityCpmPerMicroSvH: Double = 153.8,
    val trueCps: Double = 2.0,
    val batteryVoltage: Double = 1.421,
    val tubeType: String = "SBM-20",
    /** Needed only for delayed replies ([replyDelayMs], [lateCommand]). */
    private val scope: kotlinx.coroutines.CoroutineScope? = null,
) : SimulatedStreamPeer {

    /** Latency of every reply (a real device over USB serial is not instantaneous). */
    @Volatile var replyDelayMs: Long = 0L

    /** The next reply to this command arrives [lateByMs] after the command (e.g. after the driver gave up waiting). */
    @Volatile var lateCommand: String? = null
    @Volatile var lateByMs: Long = 0L

    private var link: StreamPeerLink? = null
    private val framer = RadProProtocol.newFramer()
    private var startElapsedMs: Long = clock.elapsedMs()
    private var pulseBase: Long = 1_500L

    /** When true, the next response is truncated (missing CRLF) to exercise framer recovery. */
    @Volatile var truncateNext: Boolean = false

    /** When non-null, overrides the next response to the given raw command name with `ERROR`. */
    @Volatile var failNextCommand: String? = null

    /** Optional hook to simulate a wrapped u32 pulse count. */
    fun setPulseBase(base: Long) {
        pulseBase = base and 0xFFFF_FFFFL
        startElapsedMs = clock.elapsedMs()
    }

    override fun attach(link: StreamPeerLink) {
        this.link = link
    }

    override suspend fun onWrite(data: ByteArray) {
        for (out in framer.feed(data)) {
            if (out is app.fieldtick.detector.framing.FramerOutput.Frame) {
                val cmd = String(out.bytes, Charsets.US_ASCII).trim()
                if (cmd.isNotEmpty()) handle(cmd)
            }
        }
    }

    private fun handle(cmd: String) {
        val late = lateCommand
        if (late != null && cmd == late) {
            lateCommand = null
            val reply = replyFor(cmd)
            scope?.launch { kotlinx.coroutines.delay(lateByMs); sendLine(reply) }
            return
        }
        val fail = failNextCommand
        if (fail != null && cmd == fail) {
            failNextCommand = null
            sendLine("ERROR")
            return
        }
        val reply = replyFor(cmd)
        if (replyDelayMs > 0 && scope != null) {
            scope.launch { kotlinx.coroutines.delay(replyDelayMs); sendLine(reply) }
        } else {
            sendLine(reply)
        }
    }

    private fun replyFor(cmd: String): String {
        val elapsedS = ((clock.elapsedMs() - startElapsedMs).coerceAtLeast(0L)) / 1000.0
        val currentPulses = (pulseBase + (elapsedS * trueCps).toLong()) and 0xFFFF_FFFFL
        return when (cmd) {
            RadProProtocol.CMD_DEVICE_ID -> "OK $hardwareId;$softwareId;$deviceId"
            RadProProtocol.CMD_TUBE_SENSITIVITY -> "OK %.3f".format(Locale.ROOT, sensitivityCpmPerMicroSvH)
            RadProProtocol.CMD_TUBE_RATE -> "OK %.3f".format(Locale.ROOT, trueCps * 60.0)
            RadProProtocol.CMD_TUBE_PULSE_COUNT -> "OK $currentPulses"
            RadProProtocol.CMD_BATTERY_VOLTAGE -> "OK %.3f".format(Locale.ROOT, batteryVoltage)
            RadProProtocol.CMD_TUBE_TYPE -> "OK $tubeType"
            else -> "ERROR"
        }
    }

    private fun sendLine(line: String) {
        val l = link ?: return
        if (truncateNext) {
            truncateNext = false
            // Partial line with no CRLF, followed by garbage/reset is left to the caller/next line.
            l.send(line.take(line.length / 2).toByteArray(Charsets.US_ASCII))
            return
        }
        l.send((line + RadProProtocol.CRLF).toByteArray(Charsets.US_ASCII))
    }
}

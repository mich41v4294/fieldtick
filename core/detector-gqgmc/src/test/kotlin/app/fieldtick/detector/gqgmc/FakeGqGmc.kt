package app.fieldtick.detector.gqgmc

import app.fieldtick.detector.testkit.SimulatedStreamPeer
import app.fieldtick.detector.testkit.StreamPeerLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.util.Locale

/**
 * In-memory GQ GMC serial simulator supporting both RFC1801 (GMC-500/600/800, 115200 baud,
 * 4-byte count, 5-byte ASCII voltage) and RFC1201 (GMC-280/300/320, 57600 baud, 2-byte count,
 * 1-byte voltage) for unit and conformance tests.
 */
class FakeGqGmc(
    private val scope: CoroutineScope,
    val versionString: String = "GMC-600+Re 1.14",
    val deviceBaud: Int = 115_200,
    val variant: GqGmcProtocol.Variant = GqGmcProtocol.Variant.RFC1801,
    val serialBytes: ByteArray = byteArrayOf(0x01, 0x23, 0x45, 0x67, 0x89.toByte(), 0xAB.toByte(), 0xCD.toByte()),
    val voltageVolts: Double = 3.97,
    val trueCps: Long = 28L,
) : SimulatedStreamPeer {

    private var link: StreamPeerLink? = null
    private val rxBuf = ByteArrayOutputStream()
    private var heartbeatJob: Job? = null

    /** Current host-configured baud rate (updated by [ConfigurableLoopbackStreamTransport]). */
    @Volatile var hostBaud: Int = 115_200

    /** True once `<HEARTBEAT0>>` was received after `<HEARTBEAT1>>`. */
    @Volatile var heartbeatStopped: Boolean = false
        private set

    override fun attach(link: StreamPeerLink) {
        this.link = link
    }

    override suspend fun onWrite(data: ByteArray) {
        if (hostBaud != deviceBaud) {
            // Wrong baud rate: silently ignore (or garble) so the driver probes the next baud rate.
            return
        }
        rxBuf.write(data)
        while (true) {
            val buf = rxBuf.toByteArray()
            val end = indexOfDoubleGt(buf)
            if (end < 0) return
            val cmdBytes = buf.copyOf(end + 2)
            val rest = buf.copyOfRange(end + 2, buf.size)
            rxBuf.reset()
            rxBuf.write(rest)
            handle(cmdBytes.toString(Charsets.US_ASCII))
        }
    }

    private fun indexOfDoubleGt(buf: ByteArray): Int {
        for (i in 0 until buf.size - 1) {
            if (buf[i] == '>'.code.toByte() && buf[i + 1] == '>'.code.toByte()) return i
        }
        return -1
    }

    private fun handle(cmd: String) {
        val l = link ?: return
        when (cmd) {
            "<GETVER>>" -> l.send(versionString.toByteArray(Charsets.US_ASCII))
            "<GETSERIAL>>" -> l.send(serialBytes.copyOf())
            "<GETVOLT>>" -> {
                val payload = when (variant) {
                    GqGmcProtocol.Variant.RFC1801 -> "%.2fv".format(Locale.ROOT, voltageVolts).take(5).toByteArray(Charsets.US_ASCII)
                    GqGmcProtocol.Variant.RFC1201 -> byteArrayOf((voltageVolts * 10.0).toInt().coerceIn(0, 255).toByte())
                }
                l.send(payload)
            }
            "<GETCPM>>" -> l.send(GqGmcProtocol.encodeCount(trueCps * 60L, variant.countBytes))
            "<HEARTBEAT1>>" -> {
                heartbeatStopped = false
                heartbeatJob?.cancel()
                heartbeatJob = scope.launch {
                    while (isActive) {
                        delay(GqGmcProtocol.NOMINAL_INTERVAL_MS)
                        l.send(GqGmcProtocol.encodeCount(trueCps, variant.countBytes))
                    }
                }
            }
            "<HEARTBEAT0>>" -> {
                heartbeatStopped = true
                heartbeatJob?.cancel()
                heartbeatJob = null
            }
        }
    }
}

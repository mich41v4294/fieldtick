package app.fieldtick.detector.scinticore

import app.fieldtick.detector.NordicUart
import app.fieldtick.detector.PeripheralLink
import app.fieldtick.detector.SimulatedPeripheral
import app.fieldtick.detector.framing.FramerOutput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.math.exp
import kotlin.random.Random

/**
 * Fake ScintiCore speaking the placeholder protocol, for tests and demos. Pushes a MEASUREMENT
 * every interval and a STATUS every 10 s from a coroutine in [scope]. Frames are deliberately split
 * across notifications and sometimes coalesced, like a real NUS link at a small MTU.
 * TODO(spec): make it speak the real protocol once known (it is the driver's test oracle).
 */
class FakeScintiCore(
    private val scope: CoroutineScope,
    private val cps: Double = 40.0,
    private val random: Random = Random(1),
    val info: ScintiCoreProtocol.Info = ScintiCoreProtocol.Info("ScintiCore One", "SC-000042", "0.9.1", "rev B"),
) : SimulatedPeripheral {
    private lateinit var link: PeripheralLink
    private val requests = ScintiCoreProtocol.newFramer()
    private var job: Job? = null
    private var pending = ByteArray(0)
    var beeps = 0
        private set
    var lastTimeSet: Long? = null
        private set
    /** Fault injection: the next pushed frame is cut in half (its tail is lost). */
    var truncateNext = false

    override fun attach(link: PeripheralLink) {
        this.link = link
        job = scope.launch {
            var n = 0
            while (true) {
                delay(ScintiCoreProtocol.NOMINAL_INTERVAL_MS)
                push(ScintiCoreProtocol.encode(ScintiCoreProtocol.T_MEASUREMENT,
                    ScintiCoreProtocol.encodeMeasurement(ScintiCoreProtocol.Measurement(poisson(cps), ScintiCoreProtocol.NOMINAL_INTERVAL_MS))))
                if (++n % 10 == 0) push(ScintiCoreProtocol.encode(ScintiCoreProtocol.T_STATUS,
                    ScintiCoreProtocol.encodeStatus(ScintiCoreProtocol.Status(83, 22.4))))
            }
        }
    }

    fun stop() { job?.cancel() }

    override suspend fun onWrite(characteristic: UUID, chunk: ByteArray) {
        for (out in requests.feed(chunk)) {
            if (out !is FramerOutput.Frame) continue
            val f = ScintiCoreProtocol.decode(out.bytes) ?: continue
            when (f.type) {
                ScintiCoreProtocol.T_GET_INFO -> push(ScintiCoreProtocol.encode(ScintiCoreProtocol.T_INFO, ScintiCoreProtocol.encodeInfo(info)), flush = true)
                ScintiCoreProtocol.T_BEEP -> { beeps++; ack(f.type) }
                ScintiCoreProtocol.T_SET_TIME -> { lastTimeSet = ScintiCoreProtocol.u32(f.payload, 0); ack(f.type) }
                else -> Unit // unknown requests are ignored (the driver times out)
            }
        }
    }

    private fun ack(type: Int) = push(ScintiCoreProtocol.encode(ScintiCoreProtocol.T_ACK, byteArrayOf(type.toByte())), flush = true)

    /** Queues a frame; sends whole notifications of random size, keeping a remainder to coalesce with the next frame. */
    private fun push(frame: ByteArray, flush: Boolean = false) {
        var f = frame
        if (truncateNext) { truncateNext = false; f = f.copyOf(f.size / 2) }
        pending += f
        val max = link.mtu - 3
        while (pending.isNotEmpty()) {
            val size = minOf(pending.size, random.nextInt(3, max + 1))
            // keep a short tail to share the next notification (unless a reply must go out now)
            if (!flush && size == pending.size && pending.size < 6 && random.nextBoolean()) return
            link.notify(NordicUart.TX, pending.copyOf(size))
            pending = pending.copyOfRange(size, pending.size)
        }
    }

    private fun poisson(lambda: Double): Long {
        val l = exp(-lambda)
        var k = 0L
        var p = 1.0
        do { k++; p *= random.nextDouble() } while (p > l && k < 10_000)
        return k - 1
    }
}

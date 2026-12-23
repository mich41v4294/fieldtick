package app.fieldtick.detector.multigeiger

import app.fieldtick.detector.PeripheralLink
import app.fieldtick.detector.SimulatedPeripheral
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.math.exp
import kotlin.random.Random

/**
 * MultiGeiger simulator following the documented behaviour: a Heart Rate Measurement notification
 * whenever 100 counts accumulated or 10 s passed, carrying the CPM of that interval and a rolling
 * counter; the tube index on 0x2A38.
 */
class FakeMultiGeiger(
    private val scope: CoroutineScope,
    private val cps: Double = 25.0,
    val tubeIndex: Int = 3,
    private val random: Random = Random(9),
) : SimulatedPeripheral {
    private lateinit var link: PeripheralLink
    private var job: Job? = null
    var writes = 0
        private set
    /** Fault injection: the next update is sent short. */
    var truncateNext = false
    /** Fault injection: skip this many updates (counter still advances). */
    var skipNext = 0

    override fun attach(link: PeripheralLink) {
        this.link = link
        job = scope.launch {
            var counter = 0
            var acc = 0L
            var seconds = 0
            while (true) {
                delay(1_000)
                acc += poisson(cps)
                seconds++
                if (acc >= 100 || seconds >= 10) {
                    counter = (counter + 1) and 0xFFFF
                    var b = MultiGeigerProtocol.encodeMeasurement((acc * 60 / seconds).toInt(), counter)
                    if (truncateNext) { truncateNext = false; b = b.copyOf(2) }
                    if (skipNext > 0) skipNext-- else link.notify(MultiGeigerProtocol.MEASUREMENT, b)
                    acc = 0; seconds = 0
                }
            }
        }
    }

    fun stop() { job?.cancel() }

    override suspend fun onWrite(characteristic: UUID, chunk: ByteArray) { writes++ }

    override fun onRead(characteristic: UUID): ByteArray? =
        if (characteristic == MultiGeigerProtocol.SENSOR_LOCATION) byteArrayOf(tubeIndex.toByte()) else null

    private fun poisson(lambda: Double): Long {
        val l = exp(-lambda)
        var k = 0L
        var p = 1.0
        do { k++; p *= random.nextDouble() } while (p > l && k < 10_000)
        return k - 1
    }
}

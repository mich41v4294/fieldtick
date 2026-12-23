package app.fieldtick.detector.atom

import app.fieldtick.detector.DeviceInformation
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
 * Byte-level simulator of an Atom detector: one 13-byte notification every 2 s on the data
 * characteristic, Device Information strings on read. The dose rate is computed from the pulses
 * and the model's sensitivity, so it agrees with the count rate as on a real unit.
 */
class FakeAtom(
    private val scope: CoroutineScope,
    val model: AtomProtocol.Model = AtomProtocol.ATOM_FAST,
    private val cps: Double = 13.0,
    private val random: Random = Random(3),
    val dis: Map<UUID, String> = mapOf(
        DeviceInformation.MODEL_NUMBER to model.name,
        DeviceInformation.SERIAL_NUMBER to "AF-004711",
        DeviceInformation.FIRMWARE_REVISION to "2.13",
        DeviceInformation.HARDWARE_REVISION to "rev 3",
        DeviceInformation.MANUFACTURER_NAME to "KB Radar",
    ),
) : SimulatedPeripheral {
    private lateinit var link: PeripheralLink
    private var job: Job? = null
    private var doseMilliSv = 0.0275
    var writes = 0
        private set
    /** Fault injection: the next frame is cut short. */
    var truncateNext = false
    /** Fault injection: battery byte of every frame (null = 64 %). */
    var rawBattery: Int? = null

    override fun attach(link: PeripheralLink) {
        this.link = link
        job = scope.launch {
            while (true) {
                delay(AtomProtocol.NOMINAL_INTERVAL_MS)
                val pulses = poisson(cps * AtomProtocol.ASSUMED_PULSE_WINDOW_MS / 1000.0).toInt()
                val rate = pulses * 1000.0 / AtomProtocol.ASSUMED_PULSE_WINDOW_MS / model.cpsPerMicroSvH
                doseMilliSv += rate / 1000.0 * AtomProtocol.NOMINAL_INTERVAL_MS / 3_600_000.0
                var frame = AtomProtocol.encode(AtomProtocol.Frame(0, doseMilliSv, rate, pulses, 64, 21), rawBattery)
                if (truncateNext) { truncateNext = false; frame = frame.copyOf(7) }
                link.notify(AtomProtocol.DATA, frame)
            }
        }
    }

    fun stop() { job?.cancel() }

    override suspend fun onWrite(characteristic: UUID, chunk: ByteArray) { writes++ }

    override fun onRead(characteristic: UUID): ByteArray? = dis[characteristic]?.toByteArray()

    private fun poisson(lambda: Double): Long {
        val l = exp(-lambda)
        var k = 0L
        var p = 1.0
        do { k++; p *= random.nextDouble() } while (p > l && k < 10_000)
        return k - 1
    }
}

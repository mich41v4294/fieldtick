package app.fieldtick.detector.bgeigie

import app.fieldtick.detector.DeviceInformation
import app.fieldtick.detector.PeripheralLink
import app.fieldtick.detector.SimulatedPeripheral
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.UUID
import kotlin.math.exp
import kotlin.random.Random

/**
 * Byte-level bGeigie Nano + BLEbee simulator: every 5 s one `$BNRDD` sentence followed by CR LF,
 * sent in 20-byte notifications like the firmware's BLE reporter. Keeps a 1-minute sliding window
 * for the CPM, as the Nano does. Starts "warm" (one minute of history) unless [warmUp] is set.
 */
class FakeBGeigie(
    private val scope: CoroutineScope,
    private val cps: Double = 10.0,
    private val random: Random = Random(5),
    val deviceId: String = "2108",
    val header: String = "BNRDD",
    private val latitude: Double = 50.0755,
    private val longitude: Double = 14.4378,
    warmUp: Boolean = false,
    val dis: Map<UUID, String> = emptyMap(),
) : SimulatedPeripheral {
    private lateinit var link: PeripheralLink
    private var job: Job? = null
    private val window = ArrayDeque<Long>()
    private var total = 0L
    private var time = Instant.parse("2026-12-23T12:00:00Z")
    var writes = 0
        private set
    /** Fault injection: the next sentence loses its second half (a dropped notification). */
    var truncateNext = false
    /** Fault injection: the next sentence carries a wrong checksum. */
    var corruptNext = false
    /** GPS fix state reported in the sentences. */
    var gpsFix = true

    init {
        if (!warmUp) repeat(12) { window.addLast(poisson(cps * 5)) }
        total = window.sum()
    }

    override fun attach(link: PeripheralLink) {
        this.link = link
        job = scope.launch {
            while (true) {
                delay(BGeigieProtocol.NOMINAL_INTERVAL_MS)
                send(nextSentence())
            }
        }
    }

    fun stop() { job?.cancel() }

    override suspend fun onWrite(characteristic: UUID, chunk: ByteArray) { writes++ }

    override fun onRead(characteristic: UUID): ByteArray? = dis[characteristic]?.toByteArray()

    fun nextSentence(): String {
        val c5 = poisson(cps * 5)
        window.addLast(c5)
        while (window.size > 12) window.removeFirst()
        total += c5
        time = time.plus(5, ChronoUnit.SECONDS)
        val cpm = window.sum()
        val valid = window.size >= 12 && cpm > 0
        val jitter = random.nextDouble(-1e-5, 1e-5)
        val body = listOf(
            header, deviceId, time.toString(), "$cpm", "$c5", "$total", if (valid) "A" else "V",
            BGeigieProtocol.formatCoordinate(latitude + jitter, 2), if (latitude >= 0) "N" else "S",
            BGeigieProtocol.formatCoordinate(longitude + jitter, 3), if (longitude >= 0) "E" else "W",
            "%.1f".format(Locale.ROOT, 235.0 + random.nextDouble(-2.0, 2.0)), if (gpsFix) "A" else "V", "7", "1.12",
        ).joinToString(",")
        return BGeigieProtocol.withChecksum(body)
    }

    private fun send(sentence: String) {
        var bytes = "$sentence\r\n".toByteArray(Charsets.US_ASCII)
        if (corruptNext) { corruptNext = false; bytes = sentence.replaceRange(sentence.length - 2, sentence.length, "00").plus("\r\n").toByteArray() }
        if (truncateNext) { truncateNext = false; bytes = bytes.copyOf(bytes.size / 2) }
        val seg = minOf(BGeigieProtocol.BLE_SEGMENT, link.mtu - 3)
        for (i in bytes.indices step seg) link.notify(BGeigieProtocol.DATA_NOTIFY, bytes.copyOfRange(i, minOf(i + seg, bytes.size)))
    }

    private fun poisson(lambda: Double): Long {
        val l = exp(-lambda)
        var k = 0L
        var p = 1.0
        do { k++; p *= random.nextDouble() } while (p > l && k < 10_000)
        return k - 1
    }

    companion object {
        fun dis(firmware: String) = mapOf(DeviceInformation.FIRMWARE_REVISION to firmware)
    }
}

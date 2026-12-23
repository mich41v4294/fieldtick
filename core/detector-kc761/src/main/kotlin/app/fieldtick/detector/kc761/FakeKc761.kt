package app.fieldtick.detector.kc761

import app.fieldtick.detector.NordicUart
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
 * Byte-level KC761 simulator (read side of the protocol). Answers 0x52–0x55, ignores everything
 * else (and records it in [illegalWrites]), and with [autoUpload] pushes an A3 status every second
 * and an A1 spectrum round every [pushSpectrumEvery] seconds. Notifications are cut at the device's
 * packet size (182 bytes below MTU 507, else 504). Below MTU 185 it never answers, like the device.
 */
class FakeKc761(
    private val scope: CoroutineScope,
    private val cps: Double = 20.0,
    var autoUpload: Boolean = true,
    val channels: Int = 2048,
    private val random: Random = Random(7),
    val info: Kc761Protocol.DeviceInfo = Kc761Protocol.DeviceInfo(
        model = 12, hardwareVersion = 12, firmwareVersion = 199, coprocessorVersion = 11, sensorTypes = listOf(2, 0, 5),
        deviceId = "7601-0000-004711",
        cumulative = listOf(Kc761Protocol.Cumulative(16118, 1095789, 36.9, 41.0), Kc761Protocol.Cumulative(0, 0, 0.0, 0.0), Kc761Protocol.Cumulative(0, 2, 0.0, 0.0)),
    ),
    val calibration: Kc761Protocol.Calibration = DEFAULT_CALIBRATION,
    private val pushSpectrumEvery: Int = 5,
    /** Channels per spectrum fragment (the examined device: 512). */
    private val fragment: Int = 512,
) : SimulatedPeripheral {
    private lateinit var link: PeripheralLink
    private var job: Job? = null
    private val requests = ArrayList<Byte>()
    val spectrum: LongArray = LongArray(channels) { ch -> (200.0 * exp(-ch / 300.0) + 80.0 * exp(-((ch - 700.0) * (ch - 700.0)) / 800.0)).toLong() }
    val commands = ArrayList<Int>()
    val illegalWrites = ArrayList<ByteArray>()
    /** Fault injection: the next pushed frame loses its tail. */
    var truncateNext = false
    /** Fault injection: the next spectrum reply(s) omit fragment #1. */
    var dropFragmentTimes = 0
    /** Fault injection: the gamma channel reports "off" (−1). */
    var gammaOff = false

    private val packet: Int get() = if (link.mtu - 3 >= 504) 504 else 182
    private val alive: Boolean get() = link.mtu >= Kc761Protocol.MIN_MTU

    override fun attach(link: PeripheralLink) {
        this.link = link
        job = scope.launch {
            var n = 0
            while (true) {
                delay(1_000)
                n++
                if (!autoUpload || !alive) continue
                send(Kc761Protocol.frame(0, Kc761Protocol.FLAG_STATUS_UPLOAD, status()))
                if (n % pushSpectrumEvery == 0) for (f in spectrumFrames(0, Kc761Protocol.FLAG_MC_UPLOAD, drop = false)) send(f)
            }
        }
    }

    fun stop() { job?.cancel() }

    override suspend fun onWrite(characteristic: UUID, chunk: ByteArray) {
        if (!alive) return
        chunk.forEach { requests += it }
        while (requests.size >= 4) {
            val cmd = requests[1].toInt() and 0xFF
            val len = if (cmd == Kc761Protocol.CMD_GET_MC_DATA) 5 else 4
            if (requests[0].toInt() != 0 || cmd !in Kc761Protocol.READ_COMMANDS) {
                illegalWrites += requests.toByteArray(); requests.clear(); return
            }
            if (requests.size < len) return
            val req = requests.take(len).toByteArray()
            repeat(len) { requests.removeAt(0) }
            val sync = req[2].toInt() and 0xFF
            commands += cmd
            when (cmd) {
                Kc761Protocol.CMD_GET_STA -> send(Kc761Protocol.frame(sync, Kc761Protocol.FLAG_STATUS_QUERY, status()))
                Kc761Protocol.CMD_GET_DEVICE_INFO -> send(Kc761Protocol.frame(sync, Kc761Protocol.FLAG_DEVICE_INFO, Kc761Protocol.encodeDeviceInfo(info)))
                Kc761Protocol.CMD_GET_CAL_DATA -> send(Kc761Protocol.frame(sync, Kc761Protocol.FLAG_CAL, Kc761Protocol.encodeCalibration(calibration)))
                Kc761Protocol.CMD_GET_MC_DATA -> {
                    val drop = dropFragmentTimes > 0
                    if (drop) dropFragmentTimes--
                    spectrumFrames(sync, Kc761Protocol.FLAG_MC_QUERY, drop).forEach { send(it) }
                }
            }
        }
    }

    private fun status(): ByteArray {
        val c = poisson(cps).toInt()
        val microSvH = c / Kc761Connection.ESTIMATED_CPS_PER_MICRO_SV_H
        return Kc761Protocol.encodeStatus(
            autoUpload = autoUpload, battery = 0x80 or 87,
            gamma = if (gammaOff) Triple(-1, -1.0, -1.0) else Triple(c, microSvH * 0.9 / 1000.0, microSvH / 1000.0),
        )
    }

    private fun spectrumFrames(sync: Int, flag: Int, drop: Boolean): List<ByteArray> {
        val out = ArrayList<ByteArray>()
        var k = 0
        for (offset in 0 until channels step fragment) {
            val n = minOf(fragment, channels - offset)
            val ratio = if (k == 1) 2 else 1 // one fragment uses a ratio, as the device may
            val rel = IntArray(n) { (spectrum[offset + it] / ratio).toInt() }
            if (!(drop && k == 1)) out += Kc761Protocol.frame(sync, flag, Kc761Protocol.encodeSegment(Kc761Protocol.Segment(0, offset, ratio, rel)))
            k++
        }
        return out
    }

    private fun send(frame: ByteArray) {
        var f = frame
        if (truncateNext && f[1].toInt() and 0xFF == Kc761Protocol.FLAG_STATUS_UPLOAD) { truncateNext = false; f = f.copyOf(f.size / 2) }
        val size = packet
        for (i in f.indices step size) link.notify(NordicUart.TX, f.copyOfRange(i, minOf(i + size, f.size)))
    }

    private fun poisson(lambda: Double): Long {
        val l = exp(-lambda)
        var k = 0L
        var p = 1.0
        do { k++; p *= random.nextDouble() } while (p > l && k < 10_000)
        return k - 1
    }

    companion object {
        private val ZERO = Kc761Protocol.Cubic(0.0, 0.0, 0.0, 0.0)
        /** Single-segment linear calibration: 1.5 keV per channel, zoom 1, offset 0. */
        val DEFAULT_CALIBRATION = Kc761Protocol.Calibration(
            factoryVersion = 0, customSelected = false, zoom = listOf(1.0, 1.0, 1.0), offset = listOf(0.0, 0.0, 0.0),
            custom = ZERO, channel1 = ZERO, channel2 = ZERO, gammaLow = ZERO,
            gammaMiddle = Kc761Protocol.Cubic(0.0, 0.0, 1.5, 0.0), gammaHigh = ZERO, node1 = 0, node2 = 0,
        )
    }
}

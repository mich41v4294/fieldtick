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
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.random.Random

/** The radiation field of the simulated KC761: natural background (with K-40 1461 keV), Cs-137 662 keV, or a K-40 source. */
enum class Kc761SimSource { BACKGROUND, CS137, K40 }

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
    /** What the simulated crystal sees (see [Kc761SimSource]). */
    val source: Kc761SimSource = Kc761SimSource.BACKGROUND,
) : SimulatedPeripheral {
    private lateinit var link: PeripheralLink
    private var job: Job? = null
    private val requests = ArrayList<Byte>()
    /** Physically shaped counts per channel, binned with the device's own cubic and its lower-edge convention. */
    val spectrum: LongArray = physicalSpectrum(calibration, channels, source)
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
        /**
         * Expected counts per channel of [source] on a CsI(Tl)-class crystal, with the channel energies taken from
         * [calibration] exactly like the vendor software (`Calibration.energyKeV`). Channel `i` spans
         * `[E(i), E(i + 1))`, i.e. `E(i)` is its LOWER edge (ANSI N42.42, docs/design/SPECTRUM_ANALYSIS.md), so a line
         * of energy `e` lands where `E(x) = e` and each channel receives the line's density times its own width.
         */
        fun physicalSpectrum(calibration: Kc761Protocol.Calibration, channels: Int, source: Kc761SimSource): LongArray {
            val edges = DoubleArray(channels + 1) { calibration.energyKeV(0, it.toDouble()) }
            // Resolution of a CsI(Tl) detector of this size: about 8.4 % FWHM at 662 keV, scaling with the square root of energy.
            fun sigma(e: Double) = 0.084 * 662.0 * sqrt(e.coerceAtLeast(1.0) / 662.0) / 2.355
            fun gauss(e: Double, mean: Double, area: Double): Double {
                val sg = sigma(mean)
                val z = (e - mean) / sg
                return area * exp(-0.5 * z * z) / (sg * sqrt(2.0 * Math.PI))
            }
            // Counts per keV at energy [e]: Compton continuum (falling) plus the lines of the source.
            fun density(e: Double): Double {
                val continuum = when (source) {
                    Kc761SimSource.BACKGROUND -> 14.0 * (1.0 - (e / 3000.0).coerceAtMost(1.0)).pow(2.2) + 1.2 * exp(-e / 250.0) * 10.0
                    Kc761SimSource.CS137 -> if (e < 477.0) 3.0 + 0.012 * e else 3.0 * exp(-(e - 477.0) / 400.0) // Compton edge of 662 keV at 477 keV
                    Kc761SimSource.K40 -> 8.0 * (1.0 - (e / 1700.0).coerceAtMost(1.0)).pow(1.5) + 6.0 * exp(-e / 300.0)
                }
                val lines = when (source) {
                    Kc761SimSource.BACKGROUND -> gauss(e, 1460.8, 900.0) + gauss(e, 609.3, 500.0) + gauss(e, 2614.5, 120.0) + gauss(e, 351.9, 250.0)
                    Kc761SimSource.CS137 -> gauss(e, 661.7, 9_000.0) + gauss(e, 32.2, 700.0)
                    Kc761SimSource.K40 -> gauss(e, 1460.8, 7_000.0)
                }
                return continuum + lines
            }
            return LongArray(channels) { i ->
                val lo = edges[i]
                val hi = edges[i + 1]
                val width = hi - lo
                if (!(width > 0.0) || lo < 0.0 || hi.isNaN()) 0L else Math.round(density((lo + hi) / 2.0) * width * ACCUMULATION)
            }
        }

        /** Counts accumulated per unit of the densities above (a few minutes of a real measurement), so rounding does not flatten the peaks. */
        private const val ACCUMULATION = 40.0
        private val ZERO = Kc761Protocol.Cubic(0.0, 0.0, 0.0, 0.0)
        /** Single-segment linear calibration: 1.5 keV per channel, zoom 1, offset 0. */
        val DEFAULT_CALIBRATION = Kc761Protocol.Calibration(
            factoryVersion = 0, customSelected = false, zoom = listOf(1.0, 1.0, 1.0), offset = listOf(0.0, 0.0, 0.0),
            custom = ZERO, channel1 = ZERO, channel2 = ZERO, gammaLow = ZERO,
            gammaMiddle = Kc761Protocol.Cubic(0.0, 0.0, 1.5, 0.0), gammaHigh = ZERO, node1 = 0, node2 = 0,
        )
    }
}

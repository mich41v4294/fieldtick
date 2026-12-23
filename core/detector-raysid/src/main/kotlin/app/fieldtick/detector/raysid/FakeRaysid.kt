package app.fieldtick.detector.raysid

import app.fieldtick.detector.GattProfile
import app.fieldtick.detector.PeripheralLink
import app.fieldtick.detector.SimulatedPeripheral
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.math.exp
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Byte-level fake Raysid for tests and demos, speaking [RaysidProtocol] (the frame model there,
 * hand-constructed frames, see RAYSID.md). Checks every write (wrapping, CRC1/CRC2, size byte).
 * After the first valid write it pushes a CPS frame every second and a status frame every 10 s;
 * a 0x3E request is answered with a meta frame and full-resolution spectrum fragments.
 *
 * The outbound stream is cut into notifications of random size (3 … MTU−3 bytes); a short tail is
 * sometimes held back and coalesced with the next frame, like a real UART bridge.
 */
class FakeRaysid(
    private val scope: CoroutineScope,
    private val cps: Double = 60.0,
    private val random: Random = Random(1),
    /** Device Information strings by characteristic; empty = the device has no DIS. */
    val deviceInformation: Map<UUID, String> = DEFAULT_DIS,
    /** GAP Device Name, null = not readable. */
    val gapName: String? = "Raysid 01234",
    /** Send spectra at ÷3 resolution instead of full resolution. */
    val spectrumDivisor: Int = 1,
) : SimulatedPeripheral {
    private lateinit var link: PeripheralLink
    private var job: Job? = null
    private var pending = ByteArray(0)

    /** Every valid payload received, in order. */
    val received = ArrayList<ByteArray>()
    var invalidWrites = 0
        private set
    var helloCount = 0
        private set
    var lastTab: Int? = null
        private set
    var lastPingTime: Long? = null
        private set
    var spectrumRequests = 0
        private set
    /** Fault injection: the next pushed frame loses its second half. */
    var truncateNext = false
    /** Fault injection: the next CPS frame carries the overload flag. */
    var overloadNext = false

    /** The spectrum this fake reports, 1800 channels. */
    val spectrum: LongArray = LongArray(RaysidProtocol.FULL_CHANNELS) { ch ->
        val e = ch * RaysidProtocol.KEV_PER_CHANNEL
        val continuum = 4000.0 * exp(-e / 120.0) + 40.0
        val peak = 900.0 * exp(-((ch - 1485.0) * (ch - 1485.0)) / (2 * 30.0 * 30.0))
        Math.round(continuum + peak)
    }

    override fun attach(link: PeripheralLink) { this.link = link }

    override fun onRead(characteristic: UUID): ByteArray? = when (characteristic) {
        RaysidProtocol.GAP_DEVICE_NAME -> gapName?.toByteArray()
        else -> deviceInformation[characteristic]?.toByteArray()
    }

    fun stop() { job?.cancel() }

    override suspend fun onWrite(characteristic: UUID, chunk: ByteArray) {
        // Every packet this protocol writes is ≤ 20 bytes, so one write = one packet.
        val payload = RaysidProtocol.unwrap(chunk)
        if (characteristic != RaysidProtocol.TX_WRITE || payload == null || payload.isEmpty()) { invalidWrites++; return }
        received += payload
        if (chunk.contentEquals(RaysidProtocol.HELLO)) helloCount++
        when (RaysidProtocol.u8(payload, 0)) {
            RaysidProtocol.C_PING -> if (payload.size == 6) {
                lastTab = RaysidProtocol.u8(payload, 1)
                lastPingTime = (RaysidProtocol.u8(payload, 2).toLong() shl 24) or (RaysidProtocol.u8(payload, 3).toLong() shl 16) or
                    (RaysidProtocol.u8(payload, 4).toLong() shl 8) or RaysidProtocol.u8(payload, 5).toLong()
                startStreaming()
            }
            RaysidProtocol.C_SPECTRUM_REQUEST -> if (payload.size == 5) {
                spectrumRequests++
                val start = (RaysidProtocol.u8(payload, 1) shl 8) or RaysidProtocol.u8(payload, 2)
                val end = ((RaysidProtocol.u8(payload, 3) shl 8) or RaysidProtocol.u8(payload, 4)) - 1
                sendSpectrum(start, end)
            }
            else -> Unit
        }
    }

    private fun startStreaming() {
        if (job != null) return
        job = scope.launch {
            var n = 0
            while (true) {
                delay(RaysidProtocol.NOMINAL_INTERVAL_MS)
                // The device reports a smoothed rate; model it as the true rate with Poisson-sized noise.
                val measured = (cps + random.nextGaussian() * sqrt(cps / 5.0)).coerceAtLeast(0.0)
                val frame = RaysidProtocol.encodeCps(measured, measured / RaysidDriver.DETECTOR_PROFILE.cpsPerMicroSvH)
                if (overloadNext) { overloadNext = false; push(overloadFrame()) } else push(frame)
                if (++n % 10 == 1) push(RaysidProtocol.encodeStatus(23.5, 87, charging = false))
            }
        }
    }

    private fun sendSpectrum(start: Int, end: Int) {
        val meta = RaysidProtocol.MetaPacket(spectrum.sum(), 600.0, 0, 12)
        push(RaysidProtocol.encodeMeta(meta))
        val div = spectrumDivisor
        val first = start / div
        val last = end / div
        val sums = LongArray(last - first + 1) { k ->
            (0 until div).sumOf { i -> spectrum.getOrElse((first + k) * div + i) { 0L } }
        }
        RaysidProtocol.encodeSpectrum(sums, div, first * div).forEach { push(it) }
        flush()
    }

    /** A 19-byte CPS frame with length 18 and byte 14 = 2 (raysid-app's overload rule). */
    private fun overloadFrame(): ByteArray {
        val f = ByteArray(19)
        f[0] = 18; f[1] = RaysidProtocol.T_CPS.toByte()
        f[2] = 0; f[3] = 0x10; f[4] = 0x27 // cps field (value irrelevant)
        f[5] = 1
        f[14] = 2
        f[18] = 18
        return RaysidProtocol.sealCps(f)
    }

    /** Queues a frame; sends notifications of random size, sometimes keeping a short tail for the next frame. */
    private fun push(frame: ByteArray) {
        var f = frame
        if (truncateNext) { truncateNext = false; f = f.copyOf(f.size / 2) }
        pending += f
        val max = link.mtu - 3
        while (pending.isNotEmpty()) {
            val size = minOf(pending.size, random.nextInt(3, max + 1))
            if (size == pending.size && pending.size < 6 && random.nextBoolean()) return
            link.notify(RaysidProtocol.RX_NOTIFY, pending.copyOf(size))
            pending = pending.copyOfRange(size, pending.size)
        }
    }

    private fun flush() {
        if (pending.isNotEmpty()) { link.notify(RaysidProtocol.RX_NOTIFY, pending); pending = ByteArray(0) }
    }

    private fun Random.nextGaussian(): Double {
        var u: Double
        do { u = nextDouble() } while (u == 0.0)
        return sqrt(-2.0 * kotlin.math.ln(u)) * kotlin.math.cos(2 * Math.PI * nextDouble())
    }

    companion object {
        val DEFAULT_DIS: Map<UUID, String> = mapOf(
            GattProfile.uuid16(0x2A29) to "IN-NEW",
            GattProfile.uuid16(0x2A24) to "Raysid",
            GattProfile.uuid16(0x2A25) to "RS-000123",
            GattProfile.uuid16(0x2A26) to "2.1.0",
        )
    }
}

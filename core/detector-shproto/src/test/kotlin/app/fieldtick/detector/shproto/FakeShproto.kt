package app.fieldtick.detector.shproto

import app.fieldtick.detector.framing.FramerOutput
import app.fieldtick.detector.testkit.SimulatedStreamPeer
import app.fieldtick.detector.testkit.StreamPeerLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import kotlin.random.Random

/**
 * In-memory simulator of a KB Radar Atom Spectra / Atom-Nano / GS-MAX spectrometer speaking
 * binary `shproto` over USB serial, driven by virtual time.
 */
class FakeShproto(
    private val scope: CoroutineScope,
    private val cps: Long = 42L,
    val channels: Int = 4_096,
    private val chunkBins: Int = 64,
    private val random: Random = Random(7),
    private val infoText: String = DEFAULT_INFO_TEXT,
    private val autoStream: Boolean = true,
) : SimulatedStreamPeer {
    private lateinit var link: StreamPeerLink
    private val rxFramer = ShprotoProtocol.newFramer()
    private var job: Job? = null

    val histogram = LongArray(channels)
    var acquiring = false
    var totalTimeS = 0L
    var lostImpulses = 0L
    var pulseWidth = 0L
    val receivedCommands = ArrayList<String>()

    @Volatile var corruptNextStatCrc = false
    @Volatile var truncateNextSweep = false

    override fun attach(link: StreamPeerLink) {
        this.link = link
        if (channels > 700) {
            histogram[662] = 120
            histogram[661] = 45
            histogram[663] = 48
        }
        job = scope.launch {
            while (isActive) {
                delay(1_000)
                if (acquiring && autoStream) {
                    totalTimeS++
                    val jitter = ((random.nextDouble() - 0.5) * 0.2 * cps).toLong()
                    val currentCps = (cps + jitter).coerceAtLeast(1L)
                    lostImpulses += if (random.nextInt(10) == 0) 1L else 0L
                    pulseWidth += currentCps * 12L
                    addCounts(currentCps.toInt())
                    sendStat(currentCps)
                    sendHistogramSweep()
                }
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    override suspend fun onWrite(data: ByteArray) {
        for (out in rxFramer.feed(data)) {
            if (out is FramerOutput.Frame) {
                val frame = ShprotoProtocol.decodeFrame(out.bytes) ?: continue
                if (frame.cmd == ShprotoProtocol.CMD_TEXT) {
                    val cmd = ShprotoProtocol.decodeTextPayload(frame.payload).trim()
                    receivedCommands += cmd
                    handleTextCommand(cmd)
                }
            }
        }
    }

    private fun handleTextCommand(cmd: String) {
        when {
            cmd == ShprotoProtocol.TEXT_INFO -> {
                val payload = (infoText + "\u0000").toByteArray(Charsets.US_ASCII)
                link.send(ShprotoProtocol.encodePacket(ShprotoProtocol.CMD_TEXT, payload))
            }
            cmd.startsWith(ShprotoProtocol.TEXT_START) -> {
                if ("-r" in cmd) {
                    histogram.fill(0L)
                    totalTimeS = 0L
                }
                acquiring = true
                // Immediately send one sweep + stat so handshake can infer channel count quickly.
                sendHistogramSweep()
                sendStat(cps)
            }
            cmd == ShprotoProtocol.TEXT_STOP -> acquiring = false
            cmd == ShprotoProtocol.TEXT_RESET -> {
                histogram.fill(0L)
                totalTimeS = 0L
                lostImpulses = 0L
                pulseWidth = 0L
            }
        }
    }

    fun buildStatPacket(
        timeS: Long = totalTimeS,
        cpuLoadPct: Int = 18,
        currentCps: Long = cps,
        lost: Long = lostImpulses,
        width: Long = pulseWidth,
    ): ByteArray {
        val payload = ByteArray(18)
        putU32Le(payload, 0, timeS)
        putU16Le(payload, 4, cpuLoadPct)
        putU32Le(payload, 6, currentCps)
        putU32Le(payload, 10, lost)
        putU32Le(payload, 14, width)
        val packet = ShprotoProtocol.encodePacket(ShprotoProtocol.CMD_STAT, payload)
        if (corruptNextStatCrc) {
            corruptNextStatCrc = false
            val bad = packet.copyOf()
            // Flip a bit in a non-special body byte to force a CRC16 mismatch.
            if (bad.size > 5) bad[3] = (bad[3].toInt() xor 0x01).toByte()
            return bad
        }
        return packet
    }

    fun sendStat(currentCps: Long = cps) {
        link.send(buildStatPacket(currentCps = currentCps))
    }

    fun buildHistogramSweepBytes(bins: LongArray = histogram): ByteArray {
        val out = ByteArrayOutputStream(bins.size * 5)
        var offset = 0
        while (offset < bins.size) {
            val n = minOf(chunkBins, bins.size - offset)
            val payload = ByteArray(2 + n * 4)
            putU16Le(payload, 0, offset)
            for (i in 0 until n) putU32Le(payload, 2 + i * 4, bins[offset + i])
            out.write(ShprotoProtocol.encodePacket(ShprotoProtocol.CMD_HISTOGRAM, payload))
            offset += n
        }
        return out.toByteArray()
    }

    fun sendHistogramSweep() {
        val bytes = buildHistogramSweepBytes()
        if (truncateNextSweep) {
            truncateNextSweep = false
            link.send(bytes.copyOf(bytes.size / 3))
        } else {
            link.send(bytes)
        }
    }

    fun sendPulsePacket() {
        val payload = ByteArray(16) { (it * 3).toByte() }
        link.send(ShprotoProtocol.encodePacket(ShprotoProtocol.CMD_PULSE, payload))
    }

    private fun addCounts(count: Int) {
        repeat(count) {
            val bin = if (random.nextDouble() < 0.35 && channels > 700) 662 + random.nextInt(-3, 4) else random.nextInt(channels)
            histogram[bin]++
        }
    }

    companion object {
        const val DEFAULT_INFO_TEXT =
            "VERSION 13 RISE 8 FALL 12 NOISE 15 F 3000000.00 MAX 30000 HYST 1 MODE 0 STEP 1 t 9219 " +
                "POT 102 POT2 26 T1 OFF T2 OFF T3 33.5 OUT 0..0/1 Prise 0 Srise 0 Pfall 0 Sfall 0 " +
                "TC OFF TCpot OFF Tco [0 0 0 0] TP 1000 PileUp [] PileUpThr 8192"

        const val NO_TEMP_INFO_TEXT =
            "VERSION 13 RISE 8 FALL 12 NOISE 15 F 3000000.00 MAX 30000 HYST 1 MODE 0 STEP 1 t 12 " +
                "POT 102 POT2 26 T1 OFF T2 OFF T3 OFF OUT 0..0/1"

        private fun putU16Le(b: ByteArray, off: Int, v: Int) {
            b[off] = (v and 0xFF).toByte()
            b[off + 1] = ((v ushr 8) and 0xFF).toByte()
        }

        private fun putU32Le(b: ByteArray, off: Int, v: Long) {
            b[off] = (v and 0xFF).toByte()
            b[off + 1] = ((v ushr 8) and 0xFF).toByte()
            b[off + 2] = ((v ushr 16) and 0xFF).toByte()
            b[off + 3] = ((v ushr 24) and 0xFF).toByte()
        }
    }
}

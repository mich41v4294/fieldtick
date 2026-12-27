package app.fieldtick.detector.scinticore

import app.fieldtick.detector.framing.Checksums
import app.fieldtick.detector.testkit.SimulatedStreamPeer
import app.fieldtick.detector.testkit.StreamPeerLink
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.delay
import kotlin.math.exp
import kotlin.random.Random

/**
 * Simulated ScintiCore DPU (RP2040) at the far end of a [app.fieldtick.detector.testkit.LoopbackStreamTransport],
 * speaking the real `$CMD` binary protocol (see [ScintiCoreProtocol]).
 *
 * Faithful to `firmware/dpu/serial_comm.c` where it matters:
 * - RX synchronises on `'$'` and reads the next 15 bytes **without validating the checksum**;
 * - every command is answered with a matching header (unknown commands with `$ERR`);
 * - `$RDT` is offset-encoded around 0x7FFFFFFF; `$RBV` returns the DAC setpoint or the "measured"
 *   value with the firmware's ~1.6 % integer-divider error;
 * - `$SRH`'s response B4 carries stale garbage (the firmware writes `rx_buffer[4]` instead of
 *   `tx_buffer[4]`), so the fake leaves it as padding.
 *
 * Deviations (deliberate, documented): responses carry *correct* additive checksums unless a fault
 * knob says otherwise — real firmware v0.1 checksums are garbage, and [buggyChecksums] /
 * [buggyRhbChecksums] / [corruptNextChecksum] / [corruptNextRhbChecksum] reproduce that for
 * driver-tolerance tests.
 * `$SBR` is answered with a complete frame (the real firmware omits its checksum/terminator bytes).
 */
class FakeScintiCoreDpu(
    private val cps: Double = 40.0,
    private val random: Random = Random(2),
) : SimulatedStreamPeer {

    // ---- simulated device state (EEPROM equivalents) ----------------------------------------------------------------

    /** 0 Undefined, 1 Custom, 2 AFBR+LYSO, 3 AFBR+CsI, 4 MicroFC+CsI. */
    var detectorType = 2
    var energyOffset = 0
    /** `energy_mult` as the DPU holds it: a float32 (`$SEM` stores `u32 / 1000.f`). */
    var energyMult = 1.0f

    /** `$REM` view of [energyMult]: `(uint32_t)(mult * 1000.f)` — truncating, like `serial_comm.c`. */
    var energyMultMilli: Long
        get() = (energyMult * 1000f).toLong()
        set(v) { energyMult = v.toFloat() / 1000f }
    var divider = 10
    var buzzerEnabled = false
    var vibratorEnabled = false
    var clickEnable = true
    var temperatureC = 22.4
    var biasSetpointUv = 30_500_000L
    var interruptLevel = 1234
    var lastBaudIndex = 2

    /** 4096-channel histogram with a Cs-137-shaped peak at channel 661 (661.7 keV, lower-edge convention). */
    val histogram = LongArray(ScintiCoreProtocol.CHANNELS).also { h ->
        for (i in 100 until 1500) if (i != 661) h[i] = random.nextInt(0, 40).toLong()
        h[661] = 50_000
    }

    // ---- observability & fault injection --------------------------------------------------------------------------------

    /** Every command header received, in order. */
    val commands = mutableListOf<String>()

    /** Firmware-v0.1-style broken TX checksums on every 16-byte response (drivers must tolerate). */
    var buggyChecksums = false

    /** The next 16-byte response carries a wrong checksum (one-shot). */
    var corruptNextChecksum = false

    /** The next `$RHB` response carries a wrong checksum (one-shot). */
    var corruptNextRhbChecksum = false

    /** Firmware-v0.1-style broken TX checksums on every `$RHB` response. */
    var buggyRhbChecksums = false

    /** The next response is delivered truncated to half its bytes (one-shot). */
    var truncateNextResponse = false

    /** The next command is answered with `$ERR` (one-shot). */
    var errNext = false

    /** Every listed command header is answered with `$ERR` (handshake-degradation tests). */
    val errCommands = mutableSetOf<String>()

    /** The next `$RHB` reply is held back (a slow device) until [releaseHeld] delivers it late (one-shot). */
    var holdNextRhb = false
    private var heldRhb: ByteArray? = null

    /** Every `$RHB` reply is delayed by this long. */
    var rhbDelayMs = 0L

    /** Delivers the held `$RHB` reply now, as a late answer to a request that already timed out. */
    fun releaseHeld() {
        heldRhb?.let { send(it) }
        heldRhb = null
    }

    /** Answer nothing at all (handshake-timeout tests). */
    var silent = false

    /**
     * `$RDS` answers NaN. The firmware only does that when the dose coefficient in the SiPM carrier EEPROM
     * is blank/corrupt (dose = keV/s x coefficient, `detector.c:184`); the driver must skip the dose, not stall.
     */
    var nanDose = false

    /** The cps of the most recent `$RCS` answer; `$RDS` reports the dose of the same 1-second window. */
    var lastCpsReported: Int? = null
        private set

    private lateinit var link: StreamPeerLink
    private var buf = ByteArray(0)

    override fun attach(link: StreamPeerLink) {
        this.link = link
    }

    override suspend fun onWrite(data: ByteArray) {
        buf += data
        while (true) {
            val at = buf.indexOf(ScintiCoreProtocol.SYNC)
            if (at < 0) {
                // keep a trailing '$' as a possible frame start
                buf = if (buf.isNotEmpty() && buf.last() == ScintiCoreProtocol.SYNC) buf.copyOfRange(buf.size - 1, buf.size) else ByteArray(0)
                return
            }
            if (at > 0) buf = buf.copyOfRange(at, buf.size)
            if (buf.size < ScintiCoreProtocol.FRAME_SIZE) return
            if (buf[ScintiCoreProtocol.FRAME_SIZE - 1] != ScintiCoreProtocol.TERMINATOR) {
                buf = buf.copyOfRange(1, buf.size) // false sync: drop one byte, like the driver's framer
                continue
            }
            val frame = buf.copyOfRange(0, ScintiCoreProtocol.FRAME_SIZE)
            buf = buf.copyOfRange(ScintiCoreProtocol.FRAME_SIZE, buf.size)
            handle(frame)
        }
    }

    private suspend fun handle(frame: ByteArray) {
        val cmd = String(frame, 1, 3, Charsets.US_ASCII)
        commands += cmd
        if (silent) return
        if (errNext) {
            errNext = false
            send(err16())
            return
        }
        if (cmd in errCommands) {
            send(err16())
            return
        }
        val p = frame.copyOfRange(4, 14)
        when (cmd) {
            ScintiCoreProtocol.CMD_RUS -> send(resp16(cmd))
            ScintiCoreProtocol.CMD_RCS -> {
                val sample = poisson(cps)
                lastCpsReported = sample
                send(resp16(cmd, u16(sample.toLong())))
            }
            ScintiCoreProtocol.CMD_RDT -> send(resp16(cmd, u32((ScintiCoreProtocol.TEMP_RAW_OFFSET + (temperatureC * 1000).toLong()) and 0xFFFFFFFFL)))
            ScintiCoreProtocol.CMD_RBV -> {
                // The firmware's ADC path multiplies by 13 instead of 13.2093 (~1.6 % low).
                val uv = if (p[0] == 0.toByte()) biasSetpointUv else (biasSetpointUv * 984 / 1000)
                send(resp16(cmd, u32(uv)))
            }
            ScintiCoreProtocol.CMD_RIL -> send(resp16(cmd, u16(interruptLevel.toLong())))
            ScintiCoreProtocol.CMD_RDE -> send(resp16(cmd, u32((cps * 530).toLong())))
            ScintiCoreProtocol.CMD_RDG -> send(resp16(cmd, f32((lastCpsReported ?: poisson(cps)) / ScintiCoreCommon.CPS_PER_MICRO_SV_H * 0.001)))
            ScintiCoreProtocol.CMD_RDS -> send(resp16(cmd, f32(if (nanDose) Double.NaN else (lastCpsReported ?: poisson(cps)) / ScintiCoreCommon.CPS_PER_MICRO_SV_H)))
            ScintiCoreProtocol.CMD_RST -> send(resp16(cmd, byteArrayOf(detectorType.toByte())))
            ScintiCoreProtocol.CMD_RHG -> {
                val ch = ((p[0].toInt() and 0xFF) or ((p[1].toInt() and 0xFF) shl 8)).coerceIn(0, 4095)
                send(resp16(cmd, u32(histogram[ch])))
            }
            ScintiCoreProtocol.CMD_RHB -> {
                val block = frame[4].toInt() and 0xFF
                if (holdNextRhb) {
                    holdNextRhb = false
                    heldRhb = rhb(block)
                } else {
                    if (rhbDelayMs > 0) delay(rhbDelayMs)
                    send(rhb(block))
                }
            }
            ScintiCoreProtocol.CMD_SCH -> {
                histogram.fill(0)
                send(resp16(cmd))
            }
            ScintiCoreProtocol.CMD_SRH -> {
                histogram.fill(0)
                send(resp16(cmd)) // B4 stays 'X': the firmware's stale-buffer bug, faithfully
            }
            ScintiCoreProtocol.CMD_REO -> send(resp16(cmd, u16(energyOffset.toLong())))
            ScintiCoreProtocol.CMD_SEO -> {
                energyOffset = ((p[0].toInt() and 0xFF) or ((p[1].toInt() and 0xFF) shl 8))
                send(resp16(cmd, byteArrayOf(1)))
            }
            ScintiCoreProtocol.CMD_REM -> send(resp16(cmd, u32(energyMultMilli)))
            ScintiCoreProtocol.CMD_SEM -> {
                energyMultMilli = u32(p, 0) // float32 arithmetic: some values read back one LSB low (e.g. 251 -> 250)
                send(resp16(cmd, byteArrayOf(1)))
            }
            ScintiCoreProtocol.CMD_RID -> send(resp16(cmd, u16(divider.toLong())))
            ScintiCoreProtocol.CMD_SID -> {
                divider = ((p[0].toInt() and 0xFF) or ((p[1].toInt() and 0xFF) shl 8))
                send(resp16(cmd, byteArrayOf(1)))
            }
            ScintiCoreProtocol.CMD_RPS -> send(resp16(cmd, byteArrayOf((if (vibratorEnabled) 1 else 0).toByte(), (if (buzzerEnabled) 1 else 0).toByte())))
            ScintiCoreProtocol.CMD_SPS -> {
                if (frame[9].toInt() == 1) vibratorEnabled = frame[4].toInt() != 0
                if (frame[10].toInt() == 1) buzzerEnabled = frame[5].toInt() != 0
                send(resp16(cmd, byteArrayOf(1)))
            }
            ScintiCoreProtocol.CMD_RCE -> send(resp16(cmd, byteArrayOf((if (clickEnable) 1 else 0).toByte())))
            ScintiCoreProtocol.CMD_SCE -> {
                clickEnable = frame[4].toInt() != 0
                send(resp16(cmd, byteArrayOf(1)))
            }
            ScintiCoreProtocol.CMD_SED -> {
                // dest/frame[4], addr u16 LE, value frame[7]; write + readback verify
                send(resp16(cmd, byteArrayOf(1)))
            }
            ScintiCoreProtocol.CMD_SBR -> {
                val idx = frame[4].toInt() and 0xFF
                if (idx <= 4) {
                    lastBaudIndex = idx
                    send(resp16(cmd, byteArrayOf(1, idx.toByte())))
                } else {
                    send(resp16(cmd, byteArrayOf(0)))
                }
            }
            else -> send(err16())
        }
    }

    // ---- frame builders -----------------------------------------------------------------------------------------------

    private fun send(frame: ByteArray) {
        var out = frame
        if (truncateNextResponse) {
            truncateNextResponse = false
            out = out.copyOf(out.size / 2)
        }
        link.send(out)
    }

    private fun resp16(cmd: String, payload: ByteArray = ByteArray(0)): ByteArray {
        val f = ByteArray(ScintiCoreProtocol.FRAME_SIZE) { ScintiCoreProtocol.PAD }
        f[0] = ScintiCoreProtocol.SYNC
        cmd.forEachIndexed { i, c -> f[1 + i] = c.code.toByte() }
        payload.forEachIndexed { i, b -> f[4 + i] = b }
        var chk = Checksums.sum8(f, 0, 14)
        if (buggyChecksums) chk += 0x5D // stale-bytes stand-in for the firmware's uninitialized accumulator
        if (corruptNextChecksum) {
            corruptNextChecksum = false
            chk += 0x1B
        }
        f[14] = chk.toByte()
        f[15] = ScintiCoreProtocol.TERMINATOR
        return f
    }

    private fun rhb(block: Int): ByteArray {
        val f = ByteArray(ScintiCoreProtocol.RHB_FRAME_SIZE)
        "\$RHB".forEachIndexed { i, c -> f[i] = c.code.toByte() }
        for (i in 0 until ScintiCoreProtocol.BLOCK_CHANNELS) {
            val v = histogram[block * ScintiCoreProtocol.BLOCK_CHANNELS + i]
            f[4 + i * 4] = v.toByte()
            f[5 + i * 4] = (v ushr 8).toByte()
            f[6 + i * 4] = (v ushr 16).toByte()
            f[7 + i * 4] = (v ushr 24).toByte()
        }
        var chk = Checksums.sum8(f, 0, 516)
        if (buggyRhbChecksums) chk += 0x5D // stale-bytes stand-in for the uninitialized accumulator
        if (corruptNextRhbChecksum) {
            corruptNextRhbChecksum = false
            chk += 0x1B
        }
        f[516] = chk.toByte()
        f[517] = ScintiCoreProtocol.TERMINATOR
        return f
    }

    private fun err16(): ByteArray = resp16(ScintiCoreProtocol.CMD_ERR, byteArrayOf(0xFF.toByte()))

    // ---- little-endian helpers -------------------------------------------------------------------------------------------

    private fun u16(v: Long) = byteArrayOf(v.toByte(), (v ushr 8).toByte())
    private fun u32(v: Long) = byteArrayOf(v.toByte(), (v ushr 8).toByte(), (v ushr 16).toByte(), (v ushr 24).toByte())
    private fun u32(b: ByteArray, at: Int): Long =
        (b[at].toLong() and 0xFF) or ((b[at + 1].toLong() and 0xFF) shl 8) or
            ((b[at + 2].toLong() and 0xFF) shl 16) or ((b[at + 3].toLong() and 0xFF) shl 24)

    private fun f32(v: Double) = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(v.toFloat()).array()

    private fun poisson(lambda: Double): Int {
        if (lambda <= 0.0) return 0
        val l = exp(-lambda)
        var k = 0
        var p = 1.0
        do {
            k++; p *= random.nextDouble()
        } while (p > l && k < 10_000)
        return k - 1
    }
}
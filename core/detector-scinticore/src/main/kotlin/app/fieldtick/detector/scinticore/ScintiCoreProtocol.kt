package app.fieldtick.detector.scinticore

import app.fieldtick.detector.framing.Checksums

/**
 * ScintiCore DPU serial wire protocol — pure encode/parse, no I/O.
 *
 * Source of truth: upstream `docs/protocols/dpu_serial_protocol.md` and `firmware/dpu/serial_comm.c`
 * (OK1GAL/ScintiCore_V1). The DPU (RP2040) speaks this binary protocol on its 3.3 V TTL UART0
 * (FPC2, or the RS-485 interface board), 115200 baud 8N1, **little-endian** everywhere. Its USB-C
 * port is a *separate* ASCII debug/calibration CLI and does not speak this protocol.
 *
 * Frames:
 * - standard, 16 bytes: `'$' | "CMD" (3 ASCII upper-case) | payload[10] (unused = 'X') | chk | '\n'`
 * - bulk histogram (`$RHB` only), 518 bytes: `"$RHB" | 128 × u32 LE | chk | '\n'`
 *
 * Checksum: 8-bit additive sum of the bytes before the checksum byte (bytes 0..13 for standard
 * frames, 0..515 for `$RHB`). **Caveat (firmware, verified in `serial_comm.c`):** `tx_checksum()`
 * leaves its accumulator uninitialised (every frame) *and*, for standard frames, is called with the
 * full frame size, so it also sums the checksum and terminator slots (stale bytes of the previous
 * reply). Checksum bytes on the wire are therefore unreliable, and the RX side never validates checksums.
 * Hosts must validate the 4-byte `$CMD` header and the `'\n'` terminator and treat a checksum
 * mismatch as a warning, not as corruption (see [ScintiCoreFrameFramer] and the connection's
 * `checksumMismatches` counter). Rejecting every `$RHB` block with a bad checksum would make serial
 * spectrum reads time out on real firmware even when the payload and framing are intact.
 *
 * Request frames carry the spec's additive checksum (the DPU ignores it; the WIM firmware's own
 * request checksums are computed the same flawed way, so no peer can rely on it).
 */
object ScintiCoreProtocol {
    const val SYNC: Byte = '$'.code.toByte()
    const val TERMINATOR: Byte = '\n'.code.toByte()
    const val PAD: Byte = 'X'.code.toByte()

    /** Standard frame size: sync + 3 header + 10 payload + checksum + terminator. */
    const val FRAME_SIZE = 16

    /** `$RHB` bulk frame size: 4 header + 512 data + checksum + terminator. */
    const val RHB_FRAME_SIZE = 518

    /** Spectrum geometry. */
    const val CHANNELS = 4096
    const val BLOCK_CHANNELS = 128
    const val BLOCKS = CHANNELS / BLOCK_CHANNELS // 32

    /** Default UART baud rate on boot (preset index 2 of `$SBR`). */
    const val DEFAULT_BAUD = 115_200

    // ---- commands (3-byte ASCII headers) ----------------------------------------------------------------

    const val CMD_RUS = "RUS" // read unit status (ping/echo)
    const val CMD_RCS = "RCS" // counts per second (u16 counts in the last 1 s window)
    const val CMD_RDT = "RDT" // detector temperature (offset-encoded u32 millidegrees)
    const val CMD_RBV = "RBV" // SiPM bias voltage (u32 µV; B4: 0 = setpoint, ≠0 = live ADC)
    const val CMD_RIL = "RIL" // comparator interrupt threshold level (u16 raw 12-bit ADC)
    const val CMD_RDE = "RDE" // net deposited energy rate (u32 keV/s)
    const val CMD_RDG = "RDG" // absorbed dose rate (f32 nGy/s)
    const val CMD_RDS = "RDS" // equivalent dose rate (f32 µSv/h)
    const val CMD_RST = "RST" // detector head type (u8, SiPM carrier EEPROM)
    const val CMD_RHG = "RHG" // single histogram channel (request u16 channel, response u32 counts)
    const val CMD_RHB = "RHB" // 128-channel histogram block (request u8 block, 518-byte response)
    const val CMD_SCH = "SCH" // clear histogram (recommended)
    const val CMD_SRH = "SRH" // clear histogram (legacy alias; response B4 is stale firmware garbage)
    const val CMD_REO = "REO" // read energy calibration offset (u16 keV)
    const val CMD_SEO = "SEO" // set energy calibration offset (u16 keV; response u8 ack)
    const val CMD_REM = "REM" // read energy calibration multiplier (u32, keV/channel × 1000)
    const val CMD_SEM = "SEM" // set energy calibration multiplier (u32 × 1000; response u8 ack)
    const val CMD_RID = "RID" // read pulse indicator divider (u16)
    const val CMD_SID = "SID" // set pulse indicator divider (u16; response u8 ack)
    const val CMD_RPS = "RPS" // read DPU peripherals (B4 vibrator, B5 buzzer)
    const val CMD_SPS = "SPS" // set DPU peripherals (B4/B5 values, B9/B10 apply masks; response u8 ack)
    const val CMD_RCE = "RCE" // read hardware click output enable (B4 0/1)
    const val CMD_SCE = "SCE" // set hardware click output enable (B4 0/≠0; response u8 ack)
    const val CMD_SED = "SED" // raw single-byte EEPROM write (B4 dest, B5..6 addr LE, B7 value; response u8 verify)
    const val CMD_SBR = "SBR" // switch UART baud rate (B4 preset index 0..4)
    const val CMD_ERR = "ERR" // unsupported command (B4 = 0xFF)

    /** `$RDT` encoding: raw = 0x7FFFFFFF + (int)(T °C × 1000) (C cast: truncates toward zero). */
    const val TEMP_RAW_OFFSET = 2147483647L

    val ALL_COMMANDS = setOf(
        CMD_RUS, CMD_RCS, CMD_RDT, CMD_RBV, CMD_RIL, CMD_RDE, CMD_RDG, CMD_RDS, CMD_RST,
        CMD_RHG, CMD_RHB, CMD_SCH, CMD_SRH, CMD_REO, CMD_SEO, CMD_REM, CMD_SEM,
        CMD_RID, CMD_SID, CMD_RPS, CMD_SPS, CMD_RCE, CMD_SCE, CMD_SED, CMD_SBR, CMD_ERR,
    )

    /** Commands whose response is a 518-byte bulk frame. */
    fun isBulkCommand(cmd: String): Boolean = cmd == CMD_RHB

    fun isValidCommand(cmd: String): Boolean = cmd.length == 3 && cmd.all { it in 'A'..'Z' }

    /** 8-bit additive checksum over [from, [to[ (spec formula; see the checksum caveat above). */
    fun checksum(bytes: ByteArray, from: Int = 0, to: Int = bytes.size): Int = Checksums.sum8(bytes, from, to)

    /**
     * One host→DPU request: exactly 16 bytes, payload right-padded with `'X'`.
     * The DPU's RX ISR reads exactly 15 bytes after `'$'` (blocking), so a request must never be
     * split across UART writes with a gap — [app.fieldtick.detector.DetectorTransport.write] is
     * atomic per logical packet, which is what we rely on.
     */
    fun encodeRequest(cmd: String, payload: ByteArray = ByteArray(0)): ByteArray {
        require(isValidCommand(cmd)) { "command must be 3 upper-case ASCII letters: $cmd" }
        require(payload.size <= FRAME_SIZE - 6) { "payload of ${payload.size} B exceeds the 10-byte field" }
        val f = ByteArray(FRAME_SIZE) { PAD }
        f[0] = SYNC
        cmd.forEachIndexed { i, c -> f[1 + i] = c.code.toByte() }
        payload.forEachIndexed { i, b -> f[4 + i] = b }
        f[FRAME_SIZE - 2] = checksum(f, 0, FRAME_SIZE - 2).toByte()
        f[FRAME_SIZE - 1] = TERMINATOR
        return f
    }

    /** The 3-letter header of a well-formed frame, or null (sync/header/terminator/size wrong). */
    fun headerOf(frame: ByteArray): String? {
        if (frame.size != FRAME_SIZE && frame.size != RHB_FRAME_SIZE) return null
        if (frame[0] != SYNC) return null
        if (frame[frame.size - 1] != TERMINATOR) return null
        val cmd = String(frame, 1, 3, Charsets.US_ASCII)
        return if (isValidCommand(cmd)) cmd else null
    }

    /** True when the frame's additive checksum matches the spec formula (see the caveat above). */
    fun checksumValid(frame: ByteArray): Boolean {
        val cmd = headerOf(frame) ?: return false
        // The frame size decides the layout: only genuine 518-byte `$RHB` responses carry the bulk
        // checksum; a 16-byte frame with an "RHB" header is a request, checked the standard way.
        return if (frame.size == RHB_FRAME_SIZE) {
            cmd == CMD_RHB && checksum(frame, 0, RHB_FRAME_SIZE - 2) == (frame[RHB_FRAME_SIZE - 2].toInt() and 0xFF)
        } else {
            checksum(frame, 0, FRAME_SIZE - 2) == (frame[FRAME_SIZE - 2].toInt() and 0xFF)
        }
    }

    // ---- typed responses ---------------------------------------------------------------------------------

    /** A parsed DPU response. [command] echoes the frame header; [Err] is the device's `$ERR`. */
    sealed interface Response {
        val command: String
    }

    /** `$RUS` / `$SCH` echo (payload ignored). `$SRH` also parses as this: its B4 is stale garbage. */
    data class Echo(override val command: String) : Response

    data class CountsPerSecond(val counts: Int, override val command: String = CMD_RCS) : Response

    /** `$RDT`: raw = 0x7FFFFFFF + (int)(T × 1000) (truncated toward zero); [celsius] decodes it. */
    data class Temperature(val raw: Long, override val command: String = CMD_RDT) : Response {
        val celsius: Double get() = (raw - TEMP_RAW_OFFSET) / 1000.0
    }

    /**
     * `$RBV`: bias voltage in µV. The response does not say which source it is — the caller knows
     * whether it requested the DAC setpoint (B4 = 0) or the live ADC measurement (B4 ≠ 0).
     */
    data class BiasMicrovolts(val microvolts: Long, override val command: String = CMD_RBV) : Response {
        val volts: Double get() = microvolts / 1_000_000.0
    }

    /** `$RIL`: raw 12-bit ADC (0..4095, 806 µV/LSB) of the comparator threshold. */
    data class InterruptLevel(val rawAdc: Int, override val command: String = CMD_RIL) : Response

    /** `$RDE`: net deposited energy rate, keV/s (u32). */
    data class EnergyRate(val kevPerSecond: Long, override val command: String = CMD_RDE) : Response

    /** `$RDG`: absorbed dose rate, nGy/s (f32). */
    data class AbsorbedDoseRate(val nGyPerSecond: Double, override val command: String = CMD_RDG) : Response

    /** `$RDS`: equivalent dose rate, µSv/h (f32). */
    data class EquivalentDoseRate(val microSvPerHour: Double, override val command: String = CMD_RDS) : Response

    /** `$RST`: detector head type id from the SiPM carrier EEPROM. */
    data class DetectorHead(val typeId: Int, override val command: String = CMD_RST) : Response {
        val name: String get() = headName(typeId)
    }

    /** `$RHG`: counts of one channel (the caller remembers which one it asked for). */
    data class HistogramChannel(val counts: Long, override val command: String = CMD_RHG) : Response

    /** `$RHB`: 128 consecutive channel counts (the caller remembers the block). */
    data class HistogramBlock(val counts: LongArray, override val command: String = CMD_RHB) : Response {
        init { require(counts.size == BLOCK_CHANNELS) }
    }

    /** `$RPS`: DPU onboard peripherals. */
    data class PeripheralState(val vibratorEnabled: Boolean, val buzzerEnabled: Boolean, override val command: String = CMD_RPS) : Response

    /** `$RCE`: hardware click output (4 kHz burst on PULSE_LED) enable. */
    data class ClickOutput(val enabled: Boolean, override val command: String = CMD_RCE) : Response

    /** `$REO`: linear energy calibration intercept, keV (u16). */
    data class EnergyOffset(val kev: Int, override val command: String = CMD_REO) : Response

    /** `$REM`: linear energy calibration slope; [milliPerChannel] = keV/channel × 1000 (u32). */
    data class EnergyMultiplier(val milliPerChannel: Long, override val command: String = CMD_REM) : Response {
        val kevPerChannel: Double get() = milliPerChannel / 1000.0
    }

    /** `$RID`: pulse indicator divider (N counts per click/flash). */
    data class IndicatorDivider(val divider: Int, override val command: String = CMD_RID) : Response

    /** `$SEO` / `$SEM` / `$SID` / `$SPS` / `$SCE` / `$SED` write acknowledgement (B4: 1 = ok). */
    data class Ack(val ok: Boolean, override val command: String) : Response

    /** `$SBR` acknowledgement (B4 = ok, B5 = baud index). NOTE: firmware v0.1 may omit the checksum
     * and terminator bytes of this response (known issue), so it can be lost on the wire. */
    data class BaudAck(val ok: Boolean, val baudIndex: Int, override val command: String = CMD_SBR) : Response

    /** `$ERR`: the firmware does not know the command (B4 = 0xFF). */
    data object Err : Response {
        override val command: String get() = CMD_ERR
    }

    /**
     * A well-framed reply whose payload this driver refuses (e.g. a NaN or absurd dose value). The
     * firmware has no such signal of its own — it always answers with the matching header — so this is
     * the driver's typed result; waiting requests fail fast on it instead of sitting out their timeout.
     */
    data class InvalidPayload(override val command: String) : Response

    /** A well-formed frame with an unknown header; kept for diagnostics. */
    data class Unknown(val payload: ByteArray, override val command: String) : Response {
        override fun equals(other: Any?): Boolean = other is Unknown && other.command == command && payload.contentEquals(other.payload)
        override fun hashCode(): Int = 31 * command.hashCode() + payload.contentHashCode()
    }

    /** Detector head type names, from the SiPM carrier EEPROM `detector_type` (SiPMDetector.c). */
    fun headName(typeId: Int): String = when (typeId) {
        0 -> "Undefined"
        1 -> "Custom"
        2 -> "AFBR + LYSO"
        3 -> "AFBR + CsI"
        4 -> "MicroFC + CsI"
        else -> "Unknown ($typeId)"
    }

    // ---- parsing -----------------------------------------------------------------------------------------

    private fun u16(b: ByteArray, at: Int): Int = (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)
    private fun u32(b: ByteArray, at: Int): Long =
        (b[at].toLong() and 0xFF) or ((b[at + 1].toLong() and 0xFF) shl 8) or
            ((b[at + 2].toLong() and 0xFF) shl 16) or ((b[at + 3].toLong() and 0xFF) shl 24)

    private fun f32(b: ByteArray, at: Int): Double =
        java.nio.ByteBuffer.wrap(b, at, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).float.toDouble()

    /**
     * Parses one validated frame (header + terminator already checked by [headerOf]) into a typed
     * response, or null when the payload is inconsistent (wrong size for the command, NaN/negative
     * dose, out-of-range temperature, …). Checksums are *not* checked here — see the caveat above;
     * callers use [checksumValid] for diagnostics, while framing and payload validation determine
     * whether a frame is accepted.
     */
    fun parseResponse(frame: ByteArray): Response? {
        val cmd = headerOf(frame) ?: return null
        val payloadAt = 4
        return when (cmd) {
            CMD_RUS, CMD_SCH, CMD_SRH -> Echo(cmd)
            CMD_ERR -> Err
            CMD_RCS -> if (frame.size == FRAME_SIZE) CountsPerSecond(u16(frame, 4)) else null
            CMD_RDT -> {
                if (frame.size != FRAME_SIZE) return null
                val t = Temperature(u32(frame, 4))
                // TMP102 measures up to 125 °C; anything beyond that window is corruption.
                t.celsius.takeIf { it.isFinite() && it in -60.0..125.0 }?.let { t }
            }
            CMD_RBV -> {
                if (frame.size != FRAME_SIZE) return null
                val uv = u32(frame, 4)
                // Sanity: the boost converter tops out at 45.34 V; anything above 60 V is corruption.
                if (uv > 60_000_000L) null else BiasMicrovolts(uv)
            }
            CMD_RIL -> {
                if (frame.size != FRAME_SIZE) return null
                val raw = u16(frame, 4)
                if (raw > 4095) null else InterruptLevel(raw)
            }
            CMD_RDE -> if (frame.size == FRAME_SIZE) EnergyRate(u32(frame, 4)) else null
            CMD_RDG -> doseResponse(frame, ::AbsorbedDoseRate)
            CMD_RDS -> doseResponse(frame, ::EquivalentDoseRate)
            CMD_RST -> if (frame.size == FRAME_SIZE) DetectorHead(frame[4].toInt() and 0xFF) else null
            CMD_RHG -> if (frame.size == FRAME_SIZE) HistogramChannel(u32(frame, 4)) else null
            CMD_RHB -> {
                if (frame.size != RHB_FRAME_SIZE) return null
                val counts = LongArray(BLOCK_CHANNELS) { u32(frame, payloadAt + it * 4) }
                HistogramBlock(counts)
            }
            CMD_RPS -> if (frame.size == FRAME_SIZE) PeripheralState(frame[4].toInt() != 0, frame[5].toInt() != 0) else null
            CMD_RCE -> if (frame.size == FRAME_SIZE) ClickOutput(frame[4].toInt() != 0) else null
            CMD_REO -> if (frame.size == FRAME_SIZE) EnergyOffset(u16(frame, 4)) else null
            CMD_REM -> if (frame.size == FRAME_SIZE) EnergyMultiplier(u32(frame, 4)) else null
            CMD_RID -> if (frame.size == FRAME_SIZE) IndicatorDivider(u16(frame, 4)) else null
            CMD_SEO, CMD_SEM, CMD_SID, CMD_SPS, CMD_SCE, CMD_SED ->
                if (frame.size == FRAME_SIZE) Ack(frame[4].toInt() == 1, cmd) else null
            CMD_SBR -> if (frame.size == FRAME_SIZE) BaudAck(frame[4].toInt() == 1, frame[5].toInt() and 0xFF) else null
            else -> Unknown(frame.copyOfRange(payloadAt, frame.size - 2), cmd)
        }
    }

    private inline fun doseResponse(frame: ByteArray, make: (Double) -> Response): Response? {
        if (frame.size != FRAME_SIZE) return null
        val v = f32(frame, 4)
        // Dose is energy-rate x an EEPROM coefficient (detector.c): NaN/inf can only come from a blank or
        // corrupt coefficient (the upstream "NaN at 0 cps" erratum concerns an unused average, not $RDS).
        // Either way a non-finite or absurd value must not be propagated.
        if (!v.isFinite() || v < 0.0 || v > 1.0e6) return null
        return make(v)
    }

    // ---- $SEM / $REM float quantisation ------------------------------------------------------------------

    /**
     * What `$REM` returns after `$SEM` was sent [sentMilli]: the DPU stores `sentMilli / 1000.f` as a
     * float and answers `(uint32_t)(mult * 1000.f)`, which truncates — 184 of the first 20 000 values
     * (e.g. 251 -> 250) come back one LSB low (firmware `serial_comm.c` SEM/REM, `detector.c`
     * `set_energy_multiplier`). Float32 arithmetic here matches the RP2040's.
     */
    fun multiplierReadback(sentMilli: Long): Long = ((sentMilli.toFloat() / 1000f) * 1000f).toLong()

    /** The `$SEM` value that makes the DPU read back exactly [targetMilli] (the target itself unless the DPU would truncate it). */
    fun multiplierMilliToSend(targetMilli: Long): Long =
        (targetMilli..targetMilli + 2).firstOrNull { multiplierReadback(it) == targetMilli } ?: targetMilli

    /** keV/channel -> the milli value to put in `$SEM`, rounded (not truncated) and truncation-compensated. */
    fun multiplierMilliForKeVPerChannel(kevPerChannel: Double): Long =
        multiplierMilliToSend(Math.round(kevPerChannel * 1000))

    // ---- request payload builders ------------------------------------------------------------------------

    fun payloadU16(v: Int): ByteArray = byteArrayOf(v.toByte(), (v ushr 8).toByte())
    fun payloadU32(v: Long): ByteArray = byteArrayOf(v.toByte(), (v ushr 8).toByte(), (v ushr 16).toByte(), (v ushr 24).toByte())
}
package app.fieldtick.detector.shproto

import app.fieldtick.detector.framing.Checksums
import app.fieldtick.detector.framing.FramerOutput
import app.fieldtick.detector.framing.StreamFramer
import java.io.ByteArrayOutputStream

/**
 * Binary wire protocol (`shproto`) for KB Radar Atom Spectra, Atom-Nano and GS-MAX spectrometers.
 *
 * Derived from the MIT-licensed `VibeEngineering-LLC/atomspectra-esp32` reference (`PROTOCOL.en.md`,
 * `components/shproto/`, `main/spectrum.c`, `main/atomspectra.h`). No GPL code from Impulse or
 * BecqMoni was copied.
 *
 * Frame layout on the wire:
 * `0xFF 0xFE <escaped: cmd | payload | crc16_lo | crc16_hi> 0xA5`
 *
 * - START: `0xFE` (TX emits `0xFF 0xFE` preamble; RX synchronises on `0xFE`).
 * - ESC: `0xFD` — bytes `0xFE`, `0xFD` and `0xA5` inside the body/CRC are sent as `0xFD`, `~byte`.
 * - END: `0xA5`.
 * - CRC16: Modbus reflected poly `0xA001`, init `0xFFFF`, computed over `cmd + payload` and stored
 *   little-endian (`crc & 0xFF`, `crc ushr 8`). Over `cmd + payload + crc_lo + crc_hi`, CRC16 is 0.
 *
 * **Safety:** bootloader/reboot mode (`0xF3`) is explicitly refused by [encodePacket].
 */
object ShprotoProtocol {
    const val PREFIX: Int = 0xFF
    const val START: Int = 0xFE
    const val ESC: Int = 0xFD
    const val FINISH: Int = 0xA5

    // Packet command/mode codes.
    const val CMD_HISTOGRAM: Int = 0x01
    const val CMD_PULSE: Int = 0x02
    const val CMD_TEXT: Int = 0x03
    const val CMD_STAT: Int = 0x04
    const val CMD_BOOTLOADER: Int = 0xF3

    // Documented safe text commands (sent inside CMD_TEXT, NUL-terminated).
    const val TEXT_START = "-sta"
    const val TEXT_STOP = "-sto"
    const val TEXT_RESET = "-rst"
    const val TEXT_INFO = "-inf"

    /** Builds `-nos <level>` command string (not sent automatically; caller-controlled only). */
    fun textSetNoise(level: Int): String {
        require(level in 0..65_535) { "noise level out of range: $level" }
        return "-nos $level"
    }

    // USB serial parameters observed on Atom Spectra (FTDI FT232R — ambiguous, never auto-claimed).
    const val USB_VID_FTDI = 0x0403
    const val USB_PID_FT232R = 0x6001
    const val DEFAULT_BAUD = 600_000

    const val DEFAULT_MAX_FRAME_BYTES = 65_536
    const val MAX_CHANNELS = 8_192

    /** Decoded shproto frame after unescaping and CRC16 verification. */
    class Frame(val cmd: Int, val payload: ByteArray) {
        override fun toString(): String = "ShprotoFrame(cmd=0x%02X, ${payload.size} B)".format(cmd)
    }

    /** One histogram chunk (`cmd 0x01`): starting bin [offset] and consecutive u32 counts. */
    class HistogramChunk(val offset: Int, val bins: LongArray)

    /** Status telemetry (`cmd 0x04`). */
    data class StatPacket(
        val totalTimeS: Long,
        val cpuLoadPct: Int,
        val cps: Long,
        val lostImpulses: Long? = null,
        val pulseWidth: Long? = null,
    )

    /** Parsed metadata from a `-inf` text response (`cmd 0x03`). */
    data class DeviceInfo(
        val firmwareVersion: String? = null,
        val rise: Int? = null,
        val fall: Int? = null,
        val noise: Int? = null,
        val samplingFreqHz: Double? = null,
        val maxIntegral: Long? = null,
        val hyst: Int? = null,
        val mode: Int? = null,
        val step: Int? = null,
        val acquisitionTimeS: Long? = null,
        val hvPot: Int? = null,
        val baselinePot: Int? = null,
        val temperaturesC: List<Double?> = listOf(null, null, null),
        val fields: Map<String, String> = emptyMap(),
        val rawText: String = "",
    ) {
        /** First available valid temperature sensor reading in °C, if any. */
        val primaryTemperatureC: Double? get() = temperaturesC.firstOrNull { it != null }
    }

    /** CRC16-Modbus (reflected poly `0xA001`, init `0xFFFF`). Reuses [Checksums.crc16Modbus]. */
    fun crc16(bytes: ByteArray, from: Int = 0, to: Int = bytes.size): Int =
        Checksums.crc16Modbus(bytes, from, to)

    /**
     * Encodes one shproto packet on the wire.
     * Refuses [CMD_BOOTLOADER] (`0xF3`) so FieldTick can never trigger third-party bootloader mode.
     */
    fun encodePacket(cmd: Int, payload: ByteArray = ByteArray(0)): ByteArray {
        val c = cmd and 0xFF
        require(c != CMD_BOOTLOADER) { "shproto bootloader/reboot command 0xF3 is forbidden" }
        val body = ByteArray(1 + payload.size)
        body[0] = c.toByte()
        payload.copyInto(body, destinationOffset = 1)
        val crc = crc16(body)
        val out = ByteArrayOutputStream(body.size + 6)
        out.write(PREFIX)
        out.write(START)
        for (b in body) writeEscaped(out, b.toInt() and 0xFF)
        writeEscaped(out, crc and 0xFF)
        writeEscaped(out, (crc ushr 8) and 0xFF)
        out.write(FINISH)
        return out.toByteArray()
    }

    /** Encodes a NUL-terminated text command inside a `CMD_TEXT` (`0x03`) frame. */
    fun encodeTextCommand(command: String): ByteArray {
        require(command.isNotBlank()) { "blank shproto text command" }
        require('\u0000' !in command) { "NUL byte not allowed in command" }
        val ascii = command.toByteArray(Charsets.US_ASCII)
        val payload = ascii.copyOf(ascii.size + 1) // trailing NUL byte
        return encodePacket(CMD_TEXT, payload)
    }

    /** Decodes a verified [FramerOutput.Frame] (`cmd + payload`, CRC already stripped). */
    fun decodeFrame(bytes: ByteArray): Frame? {
        if (bytes.isEmpty()) return null
        val cmd = bytes[0].toInt() and 0xFF
        val payload = if (bytes.size > 1) bytes.copyOfRange(1, bytes.size) else ByteArray(0)
        return Frame(cmd, payload)
    }

    /** Parses a `CMD_HISTOGRAM` (`0x01`) payload: u16 LE offset + N × u32 LE bin counts. */
    fun parseHistogramChunk(payload: ByteArray): HistogramChunk? {
        if (payload.size < 6 || (payload.size - 2) % 4 != 0) return null
        val offset = u16Le(payload, 0)
        val count = (payload.size - 2) / 4
        if (offset < 0 || offset + count > MAX_CHANNELS) return null
        val bins = LongArray(count) { i -> u32Le(payload, 2 + i * 4) }
        return HistogramChunk(offset, bins)
    }

    /** Parses a `CMD_STAT` (`0x04`) payload: u32 time, u16 cpu_load, u32 cps, optional u32 lost, u32 pulseWidth. */
    fun parseStat(payload: ByteArray): StatPacket? {
        if (payload.size < 10) return null
        val totalTimeS = u32Le(payload, 0)
        val cpuLoadPct = u16Le(payload, 4)
        val cps = u32Le(payload, 6)
        val lost = if (payload.size >= 14) u32Le(payload, 10) else null
        val pulseWidth = if (payload.size >= 18) u32Le(payload, 14) else null
        return StatPacket(
            totalTimeS = totalTimeS,
            cpuLoadPct = cpuLoadPct,
            cps = cps,
            lostImpulses = lost,
            pulseWidth = pulseWidth,
        )
    }

    /** Decodes a `CMD_TEXT` (`0x03`) payload, stripping trailing NUL bytes. */
    fun decodeTextPayload(payload: ByteArray): String {
        var end = payload.size
        while (end > 0 && payload[end - 1].toInt() == 0) end--
        return String(payload, 0, end, Charsets.US_ASCII)
    }

    /**
     * Parses a `-inf` key-value text response into [DeviceInfo].
     * Example:
     * `VERSION 13 RISE 8 FALL 12 NOISE 15 F 3000000.00 MAX 30000 HYST 1 MODE 0 STEP 1 t 9219`
     * `POT 102 POT2 26 T1 OFF T2 OFF T3 33.5 OUT 0..0/1 ...`
     */
    fun parseInfoText(text: String): DeviceInfo {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return DeviceInfo()
        val tokens = cleaned.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val fields = LinkedHashMap<String, String>()
        var i = 0
        while (i + 1 < tokens.size) {
            val key = tokens[i]
            val value = tokens[i + 1]
            // Preserve bracketed list values like `Tco [0 0 ... 0]` or `PileUp []`.
            if (value.startsWith("[") && !value.endsWith("]")) {
                val sb = StringBuilder(value)
                i += 2
                while (i < tokens.size) {
                    sb.append(' ').append(tokens[i])
                    if (tokens[i].endsWith("]")) { i++; break }
                    i++
                }
                fields[key] = sb.toString()
            } else {
                fields[key] = value
                i += 2
            }
        }
        fun parseTemp(key: String): Double? {
            val raw = fields[key] ?: return null
            if (raw.equals("OFF", ignoreCase = true)) return null
            return raw.toDoubleOrNull()?.takeIf { it.isFinite() && it in -60.0..120.0 }
        }
        return DeviceInfo(
            firmwareVersion = fields["VERSION"],
            rise = fields["RISE"]?.toIntOrNull(),
            fall = fields["FALL"]?.toIntOrNull(),
            noise = fields["NOISE"]?.toIntOrNull(),
            samplingFreqHz = fields["F"]?.toDoubleOrNull(),
            maxIntegral = fields["MAX"]?.toLongOrNull(),
            hyst = fields["HYST"]?.toIntOrNull(),
            mode = fields["MODE"]?.toIntOrNull(),
            step = fields["STEP"]?.toIntOrNull(),
            acquisitionTimeS = fields["t"]?.toLongOrNull(),
            hvPot = fields["POT"]?.toIntOrNull(),
            baselinePot = fields["POT2"]?.toIntOrNull(),
            temperaturesC = listOf(parseTemp("T1"), parseTemp("T2"), parseTemp("T3")),
            fields = fields,
            rawText = cleaned,
        )
    }

    fun newFramer(maxFrameBytes: Int = DEFAULT_MAX_FRAME_BYTES): ShprotoFramer = ShprotoFramer(maxFrameBytes)

    private fun writeEscaped(out: ByteArrayOutputStream, byte: Int) {
        if (byte == START || byte == FINISH || byte == ESC) {
            out.write(ESC)
            out.write(byte.inv() and 0xFF)
        } else {
            out.write(byte)
        }
    }

    private fun u16Le(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)

    private fun u32Le(b: ByteArray, off: Int): Long =
        (b[off].toLong() and 0xFF) or
            ((b[off + 1].toLong() and 0xFF) shl 8) or
            ((b[off + 2].toLong() and 0xFF) shl 16) or
            ((b[off + 3].toLong() and 0xFF) shl 24)
}

/**
 * Byte-stream framer for `shproto` (`0xFE` START, `0xFD` ESC with bitwise-NOT, `0xA5` END, CRC16
 * Modbus poly `0xA001` init `0xFFFF`). Never throws on arbitrary or corrupted byte streams.
 */
class ShprotoFramer(private val maxFrameBytes: Int = ShprotoProtocol.DEFAULT_MAX_FRAME_BYTES) : StreamFramer {
    private val buf = ByteArrayOutputStream()
    private val noise = ByteArrayOutputStream()
    private var started = false
    private var esc = false

    @Volatile var crcErrorCount: Int = 0
        private set
    @Volatile var droppedFrameCount: Int = 0
        private set

    override fun reset() {
        buf.reset()
        noise.reset()
        started = false
        esc = false
    }

    override fun feed(bytes: ByteArray): List<FramerOutput> {
        val out = ArrayList<FramerOutput>()
        for (rawByte in bytes) {
            val b = rawByte.toInt() and 0xFF
            if (b == ShprotoProtocol.START) {
                if (noise.size() > 0) {
                    val dropped = noise.toByteArray()
                    noise.reset()
                    // Ignore a lone 0xFF preamble byte immediately before 0xFE.
                    if (!(dropped.size == 1 && (dropped[0].toInt() and 0xFF) == ShprotoProtocol.PREFIX)) {
                        out += FramerOutput.Discarded(dropped, "bytes before START")
                    }
                }
                if (started && buf.size() > 0) {
                    droppedFrameCount++
                    out += FramerOutput.Discarded(buf.toByteArray(), "truncated shproto frame before START")
                }
                buf.reset()
                esc = false
                started = true
                continue
            }

            if (!started) {
                if (noise.size() < maxFrameBytes) {
                    noise.write(b)
                }
                continue
            }

            if (b == ShprotoProtocol.ESC) {
                esc = true
                continue
            }

            if (b == ShprotoProtocol.FINISH) {
                val raw = buf.toByteArray()
                buf.reset()
                val hadUnfinishedEsc = esc
                esc = false
                started = false
                if (hadUnfinishedEsc || raw.size < 3) {
                    droppedFrameCount++
                    val reason = if (hadUnfinishedEsc) "dangling ESC before END" else "shproto frame too short (${raw.size} B)"
                    out += FramerOutput.Discarded(raw, reason)
                } else if (ShprotoProtocol.crc16(raw) != 0) {
                    crcErrorCount++
                    droppedFrameCount++
                    out += FramerOutput.Discarded(raw, "shproto CRC16 mismatch")
                } else {
                    out += FramerOutput.Frame(raw.copyOf(raw.size - 2))
                }
                continue
            }

            val value = if (esc) {
                esc = false
                b.inv() and 0xFF
            } else {
                b
            }

            if (buf.size() >= maxFrameBytes) {
                droppedFrameCount++
                out += FramerOutput.Discarded(buf.toByteArray(), "shproto frame overflow (> $maxFrameBytes B)")
                buf.reset()
                esc = false
                started = false
            } else {
                buf.write(value)
            }
        }
        // Flush accumulated noise outside a frame (keep a trailing 0xFF in case START arrives next).
        if (!started && noise.size() > 1) {
            val all = noise.toByteArray()
            noise.reset()
            if ((all.last().toInt() and 0xFF) == ShprotoProtocol.PREFIX) {
                out += FramerOutput.Discarded(all.copyOf(all.size - 1), "bytes outside frame")
                noise.write(ShprotoProtocol.PREFIX)
            } else {
                out += FramerOutput.Discarded(all, "bytes outside frame")
            }
        }
        return out
    }
}

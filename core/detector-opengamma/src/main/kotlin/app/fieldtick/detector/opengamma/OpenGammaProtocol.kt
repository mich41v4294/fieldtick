package app.fieldtick.detector.opengamma

import app.fieldtick.detector.framing.DelimiterFramer

/**
 * Wire protocol for the Open Gamma Detector (RP2040 / Pico 2 USB CDC or UART).
 *
 * Implemented strictly from the documented case-sensitive serial command table and output format
 * specification in OpenGammaProject/Open-Gamma-Detector (`software/README.md`). No GPL code was
 * copied.
 */
object OpenGammaProtocol {
    const val DEFAULT_BAUD = 115_200
    const val DEFAULT_CHANNELS = 4_096
    const val MIN_HISTOGRAM_CHANNELS = 64
    const val MAX_CHANNELS = 16_384
    const val MAX_LINE_BYTES = 65_536

    // Raspberry Pi Pico / Pico 2 TinyUSB CDC-ACM identifiers (generic RP2040/RP2350 CDC).
    // Never auto-claimed because these VID:PIDs are shared across unrelated Pico firmware projects.
    const val USB_VID_RASPBERRY_PI = 0x2E8A
    const val USB_PID_PICO_CDC = 0x000A
    const val USB_PID_ARDUINO_PICO_CDC = 0xF00A

    // Documented case-sensitive serial commands (newline-terminated).
    const val CMD_READ_SPECTRUM = "read spectrum"
    const val CMD_READ_SETTINGS = "read settings"
    const val CMD_READ_INFO = "read info"
    const val CMD_SET_MODE_GEIGER = "set mode geiger"
    const val CMD_SET_MODE_ENERGY = "set mode energy"
    const val CMD_SET_OUT_EVENTS = "set out events"
    const val CMD_SET_OUT_SPECTRUM = "set out spectrum"
    const val CMD_SET_OUT_OFF = "set out off"
    const val CMD_RESET_SPECTRUM = "reset spectrum"

    enum class Mode(val wireValue: String) {
        GEIGER("geiger"),
        ENERGY("energy"),
    }

    enum class OutputMode(val wireValue: String) {
        EVENTS("events"),
        SPECTRUM("spectrum"),
        OFF("off"),
    }

    /** Encodes one case-sensitive serial command with a newline terminator. */
    fun encodeCommand(command: String): ByteArray {
        require(command.isNotBlank()) { "blank command" }
        require('\n' !in command && '\r' !in command) { "command must be a single line" }
        return "$command\n".toByteArray(Charsets.US_ASCII)
    }

    /**
     * Creates a line framer sized for full 4096-channel semicolon-separated spectrum lines
     * (even large multi-digit counts fit well under [MAX_LINE_BYTES]).
     */
    fun newFramer(maxLength: Int = MAX_LINE_BYTES): DelimiterFramer =
        DelimiterFramer(delimiter = '\n'.code.toByte(), maxLength = maxLength, stripCr = true)

    /** Parsed metadata extracted from `read info` response lines. */
    data class DeviceInfo(
        val firmwareVersion: String? = null,
        val hardwareRevision: String? = null,
        val serial: String? = null,
        val mode: Mode? = null,
        val outputMode: OutputMode? = null,
        val channels: Int? = null,
        val uptimeS: Long? = null,
        val fields: Map<String, String> = emptyMap(),
    )

    /** Result of classifying one inbound line from the detector. */
    sealed interface ParsedLine {
        /** A full semicolon-separated spectrum histogram line. */
        data class Spectrum(val counts: LongArray) : ParsedLine

        /** One or more semicolon-separated ADC pulse bin indices. */
        data class Events(val bins: IntArray) : ParsedLine

        /** Informational / settings / prompt text line (non-numeric). */
        data class Text(val text: String) : ParsedLine

        /** Line looked like numeric data (contains ';') but failed validation. */
        data class Malformed(val reason: String, val raw: String) : ParsedLine
    }

    /**
     * Parses a semicolon-separated histogram line such as `12;0;0;5;...;`.
     * Trailing blank tokens (from a trailing semicolon) are ignored.
     * Returns null when the line is malformed or has fewer than [minChannels] bins.
     */
    fun parseHistogramLine(line: String, minChannels: Int = MIN_HISTOGRAM_CHANNELS): LongArray? {
        val trimmed = line.trim()
        if (trimmed.isEmpty() || ';' !in trimmed) return null
        val rawTokens = trimmed.split(';')
        val count = effectiveTokenCount(rawTokens)
        if (count < minChannels || count > MAX_CHANNELS) return null
        val out = LongArray(count)
        for (i in 0 until count) {
            val tok = rawTokens[i].trim()
            if (tok.isEmpty()) return null
            val v = tok.toLongOrNull() ?: return null
            if (v < 0L) return null
            out[i] = v
        }
        return out
    }

    /**
     * Parses a semicolon-separated event burst line such as `389;874;359;626;`.
     * Trailing blank tokens (from a trailing semicolon) are ignored.
     * Returns null if any token is empty (interior), non-integer, negative, or exceeds [maxBin].
     */
    fun parseEventLine(line: String, maxBin: Int = MAX_CHANNELS - 1): IntArray? {
        val trimmed = line.trim()
        if (trimmed.isEmpty() || ';' !in trimmed) return null
        val rawTokens = trimmed.split(';')
        val count = effectiveTokenCount(rawTokens)
        if (count == 0) return null
        val out = IntArray(count)
        for (i in 0 until count) {
            val tok = rawTokens[i].trim()
            if (tok.isEmpty()) return null
            val v = tok.toIntOrNull() ?: return null
            if (v < 0 || v > maxBin) return null
            out[i] = v
        }
        return out
    }

    /**
     * Classifies a single received line given the expected [outputMode].
     * When [outputMode] is [OutputMode.SPECTRUM], long semicolon-separated integer lines are
     * returned as [ParsedLine.Spectrum]; shorter ones are treated as [ParsedLine.Malformed] (or
     * [ParsedLine.Events] only when explicitly in [OutputMode.EVENTS]).
     */
    fun classifyLine(
        line: String,
        outputMode: OutputMode = OutputMode.SPECTRUM,
        minHistogramChannels: Int = MIN_HISTOGRAM_CHANNELS,
    ): ParsedLine {
        val trimmed = line.trim()
        if (trimmed.isEmpty()) return ParsedLine.Text("")
        if (';' !in trimmed) return ParsedLine.Text(trimmed)
        // Lines that contain '=' or ':' are settings/info lines even if they happen to contain ';'.
        if (':' in trimmed || '=' in trimmed) return ParsedLine.Text(trimmed)
        return when (outputMode) {
            OutputMode.EVENTS -> {
                val events = parseEventLine(trimmed)
                if (events != null) ParsedLine.Events(events)
                else ParsedLine.Malformed("malformed event line", trimmed.take(80))
            }
            OutputMode.SPECTRUM, OutputMode.OFF -> {
                val hist = parseHistogramLine(trimmed, minHistogramChannels)
                if (hist != null) ParsedLine.Spectrum(hist)
                else ParsedLine.Malformed("malformed spectrum line", trimmed.take(80))
            }
        }
    }

    /**
     * Flexibly parses `read info` response lines into [DeviceInfo].
     * Supports `Key: Value` and `Key=Value` lines without assuming a fixed line order.
     */
    fun parseInfo(lines: List<String>): DeviceInfo {
        val fields = LinkedHashMap<String, String>()
        var firmware: String? = null
        var hardware: String? = null
        var serial: String? = null
        var mode: Mode? = null
        var outputMode: OutputMode? = null
        var channels: Int? = null
        var uptimeS: Long? = null

        for (raw in lines) {
            val line = raw.trim().removePrefix(">").trim()
            if (line.isEmpty()) continue
            val kv = splitKeyValue(line) ?: continue
            val (key, value) = kv
            fields[key] = value
            val lower = key.lowercase()
            when {
                firmware == null && (lower.contains("firmware") || lower == "fw" || lower == "version") ->
                    firmware = value
                hardware == null && (lower.contains("hardware") || lower == "hw" || lower.contains("board")) ->
                    hardware = value
                serial == null && (lower.contains("serial") || lower == "id" || lower == "uid") ->
                    serial = value
                mode == null && lower.contains("mode") && !lower.contains("out") ->
                    mode = Mode.entries.firstOrNull { value.equals(it.wireValue, ignoreCase = true) }
                outputMode == null && (lower == "out" || lower.contains("output")) ->
                    outputMode = OutputMode.entries.firstOrNull { value.equals(it.wireValue, ignoreCase = true) }
                channels == null && (lower.contains("channel") || lower.contains("bins") || lower == "adc_bins") ->
                    channels = value.substringBefore(' ').toIntOrNull()?.takeIf { it in MIN_HISTOGRAM_CHANNELS..MAX_CHANNELS }
                uptimeS == null && lower.contains("uptime") ->
                    uptimeS = value.substringBefore(' ').toLongOrNull()?.takeIf { it >= 0L }
            }
        }
        return DeviceInfo(
            firmwareVersion = firmware,
            hardwareRevision = hardware,
            serial = serial,
            mode = mode,
            outputMode = outputMode,
            channels = channels,
            uptimeS = uptimeS,
            fields = fields,
        )
    }

    /** Flexibly parses `read settings` response lines into a string map. */
    fun parseSettings(lines: List<String>): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (raw in lines) {
            val line = raw.trim().removePrefix(">").trim()
            if (line.isEmpty()) continue
            val kv = splitKeyValue(line)
            if (kv != null) {
                out[kv.first] = kv.second
            } else {
                out["line_${out.size}"] = line
            }
        }
        return out
    }

    private fun effectiveTokenCount(rawTokens: List<String>): Int {
        var count = rawTokens.size
        while (count > 0 && rawTokens[count - 1].isBlank()) count--
        return count
    }

    private fun splitKeyValue(line: String): Pair<String, String>? {
        val colon = line.indexOf(':')
        val eq = line.indexOf('=')
        val sep = when {
            colon > 0 && eq > 0 -> minOf(colon, eq)
            colon > 0 -> colon
            eq > 0 -> eq
            else -> return null
        }
        val key = line.substring(0, sep).trim()
        val value = line.substring(sep + 1).trim()
        if (key.isEmpty() || value.isEmpty()) return null
        return key to value
    }
}

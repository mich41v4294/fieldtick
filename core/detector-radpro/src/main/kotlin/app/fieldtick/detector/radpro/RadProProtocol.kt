package app.fieldtick.detector.radpro

import app.fieldtick.detector.framing.DelimiterFramer

/**
 * Pure protocol helpers for Rad Pro firmware (https://github.com/Gissio/radpro, MIT, `docs/comm.md`).
 *
 * Link: 115200 8N1, ASCII, CRLF (`\r\n`).
 * Requests: `GET <var>\r\n` (FieldTick uses only read-only `GET` commands; never `START bootloader`
 * or `RESET datalog`).
 * Responses: `OK [value]\r\n` or `ERROR\r\n`.
 */
object RadProProtocol {
    const val BAUD = 115_200
    const val OPEN_DELAY_MS = 100L
    const val NOMINAL_INTERVAL_MS = 1_000L
    const val CRLF = "\r\n"

    /** Fallback Cs-137 sensitivity (CPM per µSv/h) when `GET tubeSensitivity` returns ERROR. */
    const val DEFAULT_SENSITIVITY_CPM_PER_USVH = 153.8

    const val CMD_DEVICE_ID = "GET deviceId"
    const val CMD_TUBE_RATE = "GET tubeRate"
    const val CMD_TUBE_SENSITIVITY = "GET tubeSensitivity"
    const val CMD_TUBE_PULSE_COUNT = "GET tubePulseCount"
    const val CMD_BATTERY_VOLTAGE = "GET deviceBatteryVoltage"
    const val CMD_TUBE_TYPE = "GET tubeType"

    fun encodeCommand(command: String): ByteArray = (command + CRLF).toByteArray(Charsets.US_ASCII)

    fun newFramer(maxLength: Int = 1024): DelimiterFramer =
        DelimiterFramer(delimiter = '\n'.code.toByte(), maxLength = maxLength, stripCr = true)

    /** Parsed `OK <hardware-id>;<software-id>;<device-id>` response from `GET deviceId`. */
    data class DeviceId(
        val hardwareId: String,
        val softwareId: String,
        val deviceId: String,
    )

    sealed interface Response {
        data class Ok(val value: String) : Response
        data object Error : Response
        data class Invalid(val raw: String) : Response
    }

    /** Parses one CRLF-stripped ASCII response line. */
    fun parseResponse(rawLine: String): Response {
        val line = rawLine.trim()
        if (line == "ERROR") return Response.Error
        if (line == "OK") return Response.Ok("")
        if (line.startsWith("OK ")) return Response.Ok(line.substring(3).trim())
        return Response.Invalid(line)
    }

    /**
     * Parses the value part of `OK <hardware-id>;<software-id>;<device-id>`.
     * Returns null when the response does not look like a Rad Pro `deviceId`.
     */
    fun parseDeviceId(value: String): DeviceId? {
        val parts = value.split(';').map { it.trim() }
        if (parts.size < 3) return null
        val hw = parts[0]
        val sw = parts[1]
        val id = parts[2]
        if (hw.isEmpty() || sw.isEmpty() || id.isEmpty()) return null
        if (!sw.contains("Rad Pro", ignoreCase = true)) return null
        return DeviceId(hardwareId = hw, softwareId = sw, deviceId = id)
    }

    /** Parses a full response line from the safe probe `GET deviceId\r\n`. */
    fun parseDeviceIdResponse(rawLine: String): DeviceId? {
        val ok = parseResponse(rawLine) as? Response.Ok ?: return null
        return parseDeviceId(ok.value)
    }

    /** Parses a non-negative finite floating-point response (e.g. `tubeRate`, `tubeSensitivity`, `deviceBatteryVoltage`). */
    fun parseNonNegativeDouble(value: String): Double? =
        value.trim().toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 }

    /** Parses an unsigned 32-bit integer response (e.g. `tubePulseCount`, wraps at 2^32). */
    fun parseU32(value: String): Long? =
        value.trim().toLongOrNull()?.takeIf { it in 0L..0xFFFF_FFFFL }

    /** Computes wrapped u32 pulse count delta `(current - previous) mod 2^32`. */
    fun pulseDelta(previous: Long, current: Long): Long =
        (current - previous) and 0xFFFF_FFFFL

    /** Dose rate in µSv/h from `tubeRate` (CPM) and `tubeSensitivity` (CPM per µSv/h). */
    fun doseRateMicroSvH(tubeRateCpm: Double, sensitivityCpmPerMicroSvH: Double): Double? {
        if (!tubeRateCpm.isFinite() || tubeRateCpm < 0.0) return null
        if (!sensitivityCpmPerMicroSvH.isFinite() || sensitivityCpmPerMicroSvH <= 0.0) return null
        return tubeRateCpm / sensitivityCpmPerMicroSvH
    }

    /** Result of parsing a Rad Pro `datalog` payload (semicolon-separated, `;;` new session, `;ERROR` interrupted). */
    data class DatalogParseResult(
        val columns: List<String>,
        val sessions: List<List<List<String>>>,
        val interrupted: Boolean,
    )

    /**
     * Parses semicolon-separated `datalog` lines from `comm.md`.
     * The first line (or `value` after `OK `) holds column names; `;;` starts a new session;
     * a trailing `;ERROR` marks an interrupted transfer without throwing.
     */
    fun parseDatalog(rawPayload: String): DatalogParseResult {
        val text = rawPayload.removePrefix("OK ").trim()
        if (text.isEmpty() || text == "ERROR") {
            return DatalogParseResult(emptyList(), emptyList(), interrupted = text == "ERROR")
        }
        var interrupted = false
        val body = if (text.endsWith(";ERROR")) {
            interrupted = true
            text.removeSuffix(";ERROR")
        } else {
            text
        }
        val sessionChunks = body.split(";;")
        var columns: List<String> = emptyList()
        val sessions = mutableListOf<List<List<String>>>()
        for ((index, chunk) in sessionChunks.withIndex()) {
            val cleaned = chunk.trim(';').trim()
            if (cleaned.isEmpty()) continue
            val records = cleaned.split(';')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            if (records.isEmpty()) continue
            val startIdx = if (index == 0 && columns.isEmpty()) {
                columns = records.first().split(',').map { it.trim() }.filter { it.isNotEmpty() }
                1
            } else {
                0
            }
            val rows = records.drop(startIdx).map { row -> row.split(',').map { it.trim() } }
            if (rows.isNotEmpty()) sessions += rows
        }
        return DatalogParseResult(columns = columns, sessions = sessions, interrupted = interrupted)
    }
}

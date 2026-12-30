package app.fieldtick.detector.gqgmc

import app.fieldtick.codec.Hex

/**
 * Pure protocol helpers for GQ GMC Geiger counters running stock firmware
 * (GQ-RFC1201 v1.40 for GMC-280/300/320; GQ-RFC1801 v1.00 for GMC-500/500+/600/600+/800).
 *
 * Implements only facts from the public GQ Electronics LLC memos ("Distribution of this memo is
 * unlimited"). No GPL code copied.
 */
object GqGmcProtocol {
    val BAUD_PROBE_ORDER: List<Int> = listOf(115_200, 57_600)
    const val NOMINAL_INTERVAL_MS = 1_000L
    const val SERIAL_BYTES = 7
    const val MAX_PLAUSIBLE_CPS = 1_000_000L

    val CMD_GETVER: ByteArray = "<GETVER>>".toByteArray(Charsets.US_ASCII)
    val CMD_GETCPM: ByteArray = "<GETCPM>>".toByteArray(Charsets.US_ASCII)
    val CMD_HEARTBEAT_ON: ByteArray = "<HEARTBEAT1>>".toByteArray(Charsets.US_ASCII)
    val CMD_HEARTBEAT_OFF: ByteArray = "<HEARTBEAT0>>".toByteArray(Charsets.US_ASCII)
    val CMD_GETVOLT: ByteArray = "<GETVOLT>>".toByteArray(Charsets.US_ASCII)
    val CMD_GETSERIAL: ByteArray = "<GETSERIAL>>".toByteArray(Charsets.US_ASCII)

    /** Protocol variant inferred from the `<GETVER>>` response. */
    enum class Variant(val countBytes: Int, val voltageBytes: Int) {
        /** RFC1201 (GMC-280/300/320): 2-byte masked BE count, 1-byte voltage (tenths of a volt). */
        RFC1201(countBytes = 2, voltageBytes = 1),
        /** RFC1801 (GMC-500/500+/600/600+/800): 4-byte BE u32 count, 5-byte ASCII voltage (e.g. `3.97v`). */
        RFC1801(countBytes = 4, voltageBytes = 5),
    }

    /** Parsed `<GETVER>>` identity string (e.g. `GMC-600+Re 1.14`). */
    data class VersionInfo(
        val raw: String,
        val model: String,
        val revision: String,
        val variant: Variant,
        val cpsPerMicroSvH: Double,
        val tubeLabel: String,
    )

    /**
     * Parses the ASCII response to `<GETVER>>`. Returns null when the bytes do not look like a
     * valid GQ GMC version string.
     */
    fun parseVersion(bytes: ByteArray): VersionInfo? {
        val text = bytes.toString(Charsets.US_ASCII).trim('\u0000', '\r', '\n', ' ', '\t')
        if (text.isEmpty() || text.length > 64) return null
        if (text.any { it.code !in 0x20..0x7E }) return null
        if (!text.contains("GMC", ignoreCase = true)) return null
        val match = VERSION_REGEX.find(text)
        val model = match?.groupValues?.get(1)?.uppercase() ?: text.substringBefore(' ').trim()
        val revision = match?.groupValues?.get(2)?.trim()?.ifEmpty { null } ?: text
        val variant = variantForModel(model)
        val (cpsPerUsv, tube) = defaultCalibrationForModel(model)
        return VersionInfo(
            raw = text,
            model = model,
            revision = revision,
            variant = variant,
            cpsPerMicroSvH = cpsPerUsv,
            tubeLabel = tube,
        )
    }

    fun variantForModel(model: String): Variant {
        val upper = model.uppercase()
        return when {
            upper.contains("500") || upper.contains("600") || upper.contains("800") -> Variant.RFC1801
            upper.contains("280") || upper.contains("300") || upper.contains("320") -> Variant.RFC1201
            else -> Variant.RFC1801
        }
    }

    /** Typical Cs-137 calibration defaults (device does not report calibration over serial). */
    fun defaultCalibrationForModel(model: String): Pair<Double, String> {
        val upper = model.uppercase()
        return when {
            upper.contains("600") -> (334.0 / 60.0) to "LND 7317 pancake GM tube"
            else -> (153.8 / 60.0) to "M4011 GM tube"
        }
    }

    /**
     * Decodes a big-endian `<HEARTBEAT1>>` or `<GETCPM>>` count frame.
     * - 4 bytes (RFC1801): unsigned 32-bit BE integer (`00 00 00 1C` = 28).
     * - 2 bytes (RFC1201): 14-bit BE integer with reserved top 2 bits masked (`& 0x3FFF`).
     */
    fun decodeCount(bytes: ByteArray, offset: Int = 0, width: Int = bytes.size - offset): Long? {
        if (offset < 0 || offset + width > bytes.size) return null
        return when (width) {
            4 -> ((bytes[offset].toLong() and 0xFF) shl 24) or
                ((bytes[offset + 1].toLong() and 0xFF) shl 16) or
                ((bytes[offset + 2].toLong() and 0xFF) shl 8) or
                (bytes[offset + 3].toLong() and 0xFF)
            2 -> (((bytes[offset].toInt() and 0x3F) shl 8) or (bytes[offset + 1].toInt() and 0xFF)).toLong()
            else -> null
        }
    }

    /** Encodes a count as big-endian bytes of [width] (2 or 4). */
    fun encodeCount(value: Long, width: Int): ByteArray = when (width) {
        4 -> byteArrayOf(
            ((value ushr 24) and 0xFF).toByte(),
            ((value ushr 16) and 0xFF).toByte(),
            ((value ushr 8) and 0xFF).toByte(),
            (value and 0xFF).toByte(),
        )
        2 -> byteArrayOf(
            ((value ushr 8) and 0x3F).toByte(),
            (value and 0xFF).toByte(),
        )
        else -> throw IllegalArgumentException("Unsupported count width: $width")
    }

    /**
     * Parses `<GETVOLT>>`:
     * - RFC1801 5-byte ASCII such as `"3.97v"` or `"4.10V"`.
     * - RFC1201 1-byte raw unsigned value divided by 10.0 (e.g. `0x28` = 4.0 V).
     */
    fun parseVoltage(bytes: ByteArray): Double? {
        if (bytes.isEmpty()) return null
        if (bytes.size == 1) {
            val v = (bytes[0].toInt() and 0xFF) / 10.0
            return v.takeIf { it.isFinite() && it in 0.1..20.0 }
        }
        val ascii = bytes.toString(Charsets.US_ASCII)
            .trim('\u0000', '\r', '\n', ' ', '\t')
            .trimEnd('v', 'V')
        return ascii.toDoubleOrNull()?.takeIf { it.isFinite() && it in 0.1..20.0 }
    }

    /** Formats the 7-byte raw `<GETSERIAL>>` response as uppercase hex. */
    fun formatSerial(bytes: ByteArray): String? {
        if (bytes.size != SERIAL_BYTES) return null
        return Hex.encode(bytes, upper = true)
    }

    private val VERSION_REGEX = Regex("^(GMC-[0-9A-Za-z+]+?)(?:Re\\s*|\\s+)?([0-9]+\\.[0-9]+.*)?$", RegexOption.IGNORE_CASE)
}

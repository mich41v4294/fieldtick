package app.fieldtick.protocol

/*
 * Verbose, read-only device information ("Detector details"). Reply layouts are taken from
 * cdump/radiacode (MIT) where it implements the command; everything else is returned as a raw blob.
 * None of these reads is part of the handshake or the polling loop.
 */

/** An undocumented reply, shown as hex plus any printable ASCII it contains. */
class RawBlob(val bytes: ByteArray) {
    val size: Int get() = bytes.size
    val hex: String get() = bytes.toHex()

    /** Printable ASCII runs of at least [minLength] characters (labels, dates, file names). */
    fun printableRuns(minLength: Int = 4): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        fun flush() { if (sb.length >= minLength) out += sb.toString(); sb.clear() }
        for (b in bytes) {
            val c = b.toInt() and 0xFF
            if (c in 0x20..0x7E) sb.append(c.toChar()) else flush()
        }
        flush()
        return out
    }

    override fun equals(other: Any?): Boolean = other is RawBlob && bytes.contentEquals(other.bytes)
    override fun hashCode(): Int = bytes.contentHashCode()
    override fun toString(): String = "RawBlob(${bytes.size} bytes)"
}

/** `GET_SERIAL` (0x000B): `[u32 len][len/4 × u32]`, shown as `XXXXXXXX-XXXXXXXX` (cdump `hw_serial_number`). */
data class HardwareSerial(val groups: List<Long>) {
    val display: String get() = groups.joinToString("-") { "%08X".format(it) }

    companion object {
        fun parse(payload: ByteArray): HardwareSerial {
            val r = ByteReader(payload)
            val len = r.u32()
            if (len % 4 != 0L || len > 64) throw ProtocolException("hardware serial: implausible length $len")
            val groups = List((len / 4).toInt()) { r.u32() }
            if (r.remaining != 0) throw ProtocolException("hardware serial: ${r.remaining} trailing byte(s)")
            return HardwareSerial(groups)
        }
    }
}

/** `GET_STATUS` (0x0005): a single u32 of status flags (meaning undocumented). */
data class DeviceStatus(val flags: Long) {
    val hex: String get() = "0x%08X".format(flags)

    companion object {
        fun parse(payload: ByteArray): DeviceStatus {
            val r = ByteReader(payload)
            val flags = r.u32()
            if (r.remaining != 0) throw ProtocolException("status: ${r.remaining} trailing byte(s)")
            return DeviceStatus(flags)
        }
    }
}

/** `FW_SIGNATURE` (0x0101): `[u32 signature][u8 len][file name][u8 len][id string]` (cdump `fw_signature`). */
data class FirmwareSignature(val signature: Long, val fileName: String, val idString: String) {
    val signatureHex: String get() = "%08X".format(signature)

    companion object {
        fun parse(payload: ByteArray): FirmwareSignature {
            val r = ByteReader(payload)
            val sig = r.u32()
            val file = r.bytes(r.u8()).asciiLenient()
            val id = r.bytes(r.u8()).asciiLenient()
            return FirmwareSignature(sig, file, id)
        }
    }
}

/** Boot loader and application versions with their build dates, from `GET_VERSION`. */
val FirmwareVersion.bootDisplay: String get() = "$bootMajor.$bootMinor"

internal fun ByteArray.asciiLenient(): String =
    String(CharArray(size) { val c = this[it].toInt() and 0xFF; if (c in 0x20..0x7E) c.toChar() else ' ' }).trim()

// -------------------------------------------------------------------------------------------
// Client reads (extension functions; RadiacodeClient itself stays the transport-level class)
// -------------------------------------------------------------------------------------------

suspend fun RadiacodeClient.readFirmwareVersion(): FirmwareVersion = FirmwareVersion.parse(execute(Cmd.GET_VERSION))

suspend fun RadiacodeClient.readHardwareSerial(): HardwareSerial = HardwareSerial.parse(execute(Cmd.GET_SERIAL))

suspend fun RadiacodeClient.readStatus(): DeviceStatus = DeviceStatus.parse(execute(Cmd.GET_STATUS))

suspend fun RadiacodeClient.readFirmwareSignature(): FirmwareSignature = FirmwareSignature.parse(execute(Cmd.FW_SIGNATURE))

/** `VS.SFR_FILE`: the device's own register directory (several KB; a bulk read). */
suspend fun RadiacodeClient.readSfrDirectory(): SfrDirectory = SfrFileParser.parse(readVirtualString(VS.SFR_FILE, bulk = true))

/** `VS.TEXT_MESSAGE`: an ASCII message the device holds for the app (usually empty). */
suspend fun RadiacodeClient.readTextMessage(): String = readVirtualString(VS.TEXT_MESSAGE).toString(Charsets.US_ASCII).trimEnd('\u0000').trim()

/** `VS.CONFIGURATION` as text (CP1251). */
suspend fun RadiacodeClient.readConfigurationText(): String = String(readVirtualString(VS.CONFIGURATION, bulk = true), DeviceConfig.CP1251).trimEnd('\u0000')

/**
 * Reads many registers with `RD_VIRT_SFR_BATCH`, [VsfrBatch.MAX_PER_REQUEST] at a time. Returns the
 * raw u32 per id (null = rejected by the device). Action registers are refused, not read.
 */
suspend fun RadiacodeClient.readVsfrBatch(ids: List<Int>): List<Long?> {
    val forbidden = ids.filter { it in VsfrCatalog.actionAddresses }
    require(forbidden.isEmpty()) { "refusing to batch-read action registers: ${forbidden.joinToString { hex32(it) }}" }
    val out = ArrayList<Long?>(ids.size)
    for (chunk in ids.chunked(VsfrBatch.MAX_PER_REQUEST)) {
        out += VsfrBatch.parse(execute(Cmd.RD_VIRT_SFR_BATCH, VsfrBatch.buildArgs(chunk)), chunk.size)
    }
    return out
}

/** Reads every readable register of [directory] (action registers are skipped) and decodes it. */
suspend fun RadiacodeClient.readRegisters(directory: List<SfrInfo>): List<RegisterReading> {
    val readable = directory.filter { !it.action && it.address !in VsfrCatalog.actionAddresses }
    val raws = readVsfrBatch(readable.map { it.address })
    return readable.zip(raws) { info, raw -> RegisterReading(info, raw) }
}

/** SiPM bias, MCU temperature and MCU reference voltage (ha-radiacode's health batch). */
data class HealthRegisters(val sipmBiasMv: Int?, val mcuTemperatureC: Double?, val mcuVrefMv: Int?, val detectorTemperatureC: Double?)

suspend fun RadiacodeClient.readHealthRegisters(): HealthRegisters {
    val ids = listOf(Vsfr.VBIAS_mV, Vsfr.SYS_MCU_TEMP, Vsfr.SYS_MCU_VREF, Vsfr.TEMP_degC)
    val v = readVsfrBatch(ids)
    return HealthRegisters(
        sipmBiasMv = v[0]?.let { (it and 0xFFFF).toInt() },
        mcuTemperatureC = v[1]?.let { it.toInt() / 100.0 },
        mcuVrefMv = v[2]?.toInt(),
        detectorTemperatureC = v[3]?.let { Float.fromBits(it.toInt()).toDouble() }?.takeIf { it.isFinite() },
    )
}

/**
 * Experimental reads of commands whose argument and reply formats are not documented by any
 * reference client (cdump only names them; ha-radiacode deliberately never sends FW_IMAGE_GET_INFO).
 * They are sent without arguments and returned as raw blobs. Only call these on explicit user
 * request, never automatically. RD_FLASH and MEM_SNAPSHOT are intentionally not exposed.
 */
object ExperimentalReads {
    suspend fun hardwareConfig(c: RadiacodeClient): RawBlob = RawBlob(c.execute(Cmd.RD_HW_CONFIG))
    suspend fun firmwareImageInfo(c: RadiacodeClient): RawBlob = RawBlob(c.execute(Cmd.FW_IMAGE_GET_INFO))
    suspend fun firmwareDescriptor(c: RadiacodeClient): RawBlob = RawBlob(c.readVirtualString(VS.FW_DESCRIPTOR, bulk = true))
}

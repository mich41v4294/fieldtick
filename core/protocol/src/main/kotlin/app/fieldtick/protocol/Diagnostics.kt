package app.fieldtick.protocol

import app.fieldtick.codec.toHex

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
    val readable = directory.filter { !it.action && it.readable && it.address !in VsfrCatalog.actionAddresses }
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
 * Experimental reads the official app is not known to send (no public trace), returned raw. Only on
 * explicit user request, never automatically. MEM_SNAPSHOT and other RD_FLASH areas are not exposed.
 */
object ExperimentalReads {
    suspend fun firmwareDescriptor(c: RadiacodeClient): RawBlob = RawBlob(c.readVirtualString(VS.FW_DESCRIPTOR, bulk = true))
}

// -------------------------------------------------------------------------------------------
// Reads the official app also sends when it connects (per an HCI trace published by
// r00tat/ffn-hydrantenmap). Formats beyond cdump's are reimplemented from the byte layouts
// documented by WeebDataHoarder/PhytonUtils (MIT); see NOTICE.
// -------------------------------------------------------------------------------------------

/** `RD_HW_CONFIG` (0x0807): ~15 bytes, layout undocumented → raw. */
suspend fun RadiacodeClient.readHardwareConfigRaw(): RawBlob = RawBlob(execute(Cmd.RD_HW_CONFIG))

/**
 * `FW_IMAGE_GET_INFO` (0x0012): 16 bytes, possibly offset/size/signature of *an* image; whether
 * the running or a staged image is meant is unverified, so it is only shown raw.
 */
suspend fun RadiacodeClient.readFirmwareImageInfoRaw(): RawBlob = RawBlob(execute(Cmd.FW_IMAGE_GET_INFO))

/**
 * `RD_VIRT_SFR SYS_FW_VER_BT`: the Bluetooth module firmware version, raw u32. The official app reads
 * it, but the address is uncertain (cdump/radiacode.js write `0xFFFF010`, write-ups `0xFFFF0010`) and
 * no raw capture settles it, so nothing calls this automatically. Verify on hardware first.
 */
suspend fun RadiacodeClient.readBluetoothFirmwareRaw(): Long = readVsfr(Vsfr.SYS_FW_VER_BT)

/** `RD_FLASH` area 1 ("public API" area). */
suspend fun RadiacodeClient.readFlashPublicArea(): FlashPublicArea =
    FlashPublicArea.parse(execute(Cmd.RD_FLASH, ByteWriter(4).i32(FlashPublicArea.AREA).toByteArray()))

/** Borland C `rand()` (LCG ×0x015A4E35 + 1, output bits 16..30), used to mask RD_FLASH replies. */
object BorlandRand {
    fun next(seed: Int): Int = seed * 0x015A4E35 + 1
    fun output(seed: Int): Int = (seed ushr 16) and 0x7FFF

    /** XORs `data[from until to]` with the low byte of one fresh output per byte; returns the new seed. */
    fun xorInPlace(data: ByteArray, seed: Int, from: Int = 0, to: Int = data.size): Int {
        var s = seed
        for (i in from until to) {
            s = next(s)
            data[i] = (data[i].toInt() xor output(s)).toByte()
        }
        return s
    }
}

/** Bootloader programming states (FlashStatus), as named by PhytonUtils. */
object FlashStatus {
    private val NAMES = listOf(
        "OK", "InvAddr", "WrProt", "NotBlank", "Verify", "Erase", "Prog", "InitEr", "SignEr",
        "InvalidCRC", "InvalidKeyNumb", "InvalidSign", "InvalidAreaName", "InvalidTarget", "RdpErr",
    )
    fun name(code: Long): String = NAMES.getOrNull(code.toInt())?.takeIf { code in 0..14 } ?: "status $code"
}

/**
 * Decoded `RD_FLASH` area 1. Reply: `[u32 status][u32 seed][u32 size ^ rand]` then `size` bytes
 * XOR-masked with the same rand stream. Decrypted: `[u32 public signature 0x19601217][u32 length]`
 * and a little-endian struct (sizes in bytes): boot signature 4, product serial 32, target file
 * name 32, product name 64, calibration BP0 4, BP290 4, USB VID 2, PID 2, manufacturer 32,
 * target id 4, target start timeout 4.
 */
data class FlashPublicArea(
    val publicSignature: Long,
    val structLength: Long,
    val bootSignature: Long,
    /** Unique per unit: never shown on share images. */
    val productSerial: String,
    val targetFileName: String,
    val productName: String,
    val calibrationBp0: Long,
    val calibrationBp290: Long,
    val usbVendorId: Int,
    val usbProductId: Int,
    val manufacturer: String,
    val targetId: Long,
    val targetStartTimeout: Long,
    val decryptedSize: Int,
) {
    val signatureValid: Boolean get() = publicSignature == PUBLIC_SIGNATURE

    companion object {
        const val AREA = 1
        const val PUBLIC_SIGNATURE = 0x19601217L
        const val STRUCT_SIZE = 184

        fun parse(payload: ByteArray): FlashPublicArea {
            val r = ByteReader(payload)
            val status = r.u32()
            if (status != 0L) throw DeviceRejectedException("RD_FLASH: ${FlashStatus.name(status)}")
            var seed = r.i32()
            val sizeBytes = r.bytes(4)
            seed = BorlandRand.xorInPlace(sizeBytes, seed)
            val size = ByteReader(sizeBytes).u32()
            if (size > r.remaining || size < 8) throw ProtocolException("RD_FLASH: implausible size $size (${r.remaining} bytes left)")
            val data = r.bytes(size.toInt())
            BorlandRand.xorInPlace(data, seed)
            val d = ByteReader(data)
            val sig = d.u32()
            val len = d.u32()
            if (d.remaining < STRUCT_SIZE) throw TruncatedException("RD_FLASH: struct needs $STRUCT_SIZE bytes, ${d.remaining} left")
            fun str(n: Int) = d.bytes(n).let { b -> b.copyOf(b.indexOf(0).let { if (it < 0) n else it }) }.asciiLenient()
            return FlashPublicArea(
                publicSignature = sig, structLength = len,
                bootSignature = d.u32(), productSerial = str(32), targetFileName = str(32), productName = str(64),
                calibrationBp0 = d.u32(), calibrationBp290 = d.u32(), usbVendorId = d.u16(), usbProductId = d.u16(),
                manufacturer = str(32), targetId = d.u32(), targetStartTimeout = d.u32(), decryptedSize = data.size,
            )
        }

        /** Builds a masked reply (simulator, tests). [padTo] mimics the ~448-byte area of real devices. */
        fun encode(a: FlashPublicArea, seed: Int, padTo: Int = 448): ByteArray {
            fun s(v: String, n: Int) = v.toByteArray(Charsets.US_ASCII).copyOf(n)
            val body = ByteWriter().u32(a.bootSignature).bytes(s(a.productSerial, 32)).bytes(s(a.targetFileName, 32))
                .bytes(s(a.productName, 64)).u32(a.calibrationBp0).u32(a.calibrationBp290).u16(a.usbVendorId).u16(a.usbProductId)
                .bytes(s(a.manufacturer, 32)).u32(a.targetId).u32(a.targetStartTimeout).toByteArray()
            val plain = ByteWriter().u32(a.publicSignature).u32(a.structLength).bytes(body).toByteArray().let { it.copyOf(maxOf(it.size, padTo)) }
            val size = ByteWriter().i32(plain.size).toByteArray()
            val sd = BorlandRand.xorInPlace(size, seed)
            BorlandRand.xorInPlace(plain, sd)
            return ByteWriter().i32(0).i32(seed).bytes(size).bytes(plain).toByteArray()
        }
    }
}

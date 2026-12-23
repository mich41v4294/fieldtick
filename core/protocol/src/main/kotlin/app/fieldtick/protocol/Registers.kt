package app.fieldtick.protocol

/**
 * Virtual special-function registers (VSFRs): the directory the device publishes in `VS.SFR_FILE`,
 * a built-in catalogue for when it can't be read, batch reads (`RD_VIRT_SFR_BATCH`) and decoding.
 *
 * Everything here is read-only. Sources: register names/addresses from cdump/radiacode (MIT),
 * batch semantics and the diagnostics register scaling from ha-radiacode (MIT).
 *
 * **Sub-32-bit registers.** Every value travels as a u32. cdump's format table reads byte/short
 * registers from the *high* bytes (`3xB`, `2xH`), but ha-radiacode's hardware-verified values
 * (VBIAS 26 963 mV read as `I`, ACC as `h2x`) sit in the *low* bytes. We decode from the low bytes
 * and always keep the raw u32 next to the decoded value.
 */
enum class SfrType { UINT, INT, FLOAT, BOOL, UNKNOWN }

/** Where a register description came from. */
enum class SfrSource { DEVICE, CATALOG }

data class SfrInfo(
    /** 32-bit register id (e.g. 0xFFFF000D is stored as a negative Int). */
    val address: Int,
    val name: String,
    val sizeBytes: Int,
    val type: SfrType,
    val signed: Boolean,
    val source: SfrSource,
    /** Display unit after [scale], if known. */
    val unit: String? = null,
    /** value × scale = display value (e.g. 0.01 for centi-°C). */
    val scale: Double = 1.0,
    /** Writing (or even touching) it triggers an action: never batch-read. */
    val action: Boolean = false,
    /** False when the address itself is uncertain: listed, never read automatically. */
    val readable: Boolean = true,
    val note: String? = null,
) {
    val addressHex: String get() = hex32(address)
}

/** Formats a register id as `0x0500` / `0xFFFF000D`. */
fun hex32(address: Int): String {
    val v = address.toLong() and 0xFFFF_FFFFL
    return if (v <= 0xFFFF) "0x%04X".format(v) else "0x%08X".format(v)
}

/** Parsed `VS.SFR_FILE`. */
data class SfrDirectory(
    val entries: List<SfrInfo>,
    /** Non-empty lines that could not be parsed (kept verbatim for the details screen). */
    val unparsedLines: List<String>,
    val rawText: String,
) {
    fun byAddress(address: Int): SfrInfo? = entries.firstOrNull { it.address == address }
}

/**
 * Lenient `VS.SFR_FILE` parser. The real layout is undocumented: ha-radiacode describes it as an
 * ASCII listing of address, size, type and signedness per register (its only fixture is the
 * synthetic `0x0500 1 int unsigned DEVICE_CTRL`). We accept any order of those tokens per line,
 * separated by whitespace, commas, semicolons, `=` or `|`; unknown lines are kept, never thrown on.
 */
object SfrFileParser {
    private val HEX = Regex("^0[xX][0-9a-fA-F]{1,8}$")
    private val IDENT = Regex("^[A-Za-z_][A-Za-z0-9_.]*$")
    private val TYPES = mapOf(
        "int" to SfrType.INT, "integer" to SfrType.INT, "i32" to SfrType.INT, "i16" to SfrType.INT, "i8" to SfrType.INT,
        "uint" to SfrType.UINT, "u32" to SfrType.UINT, "u16" to SfrType.UINT, "u8" to SfrType.UINT, "dword" to SfrType.UINT,
        "word" to SfrType.UINT, "byte" to SfrType.UINT,
        "float" to SfrType.FLOAT, "f32" to SfrType.FLOAT, "real" to SfrType.FLOAT,
        "bool" to SfrType.BOOL, "boolean" to SfrType.BOOL,
    )
    private val SIGN = mapOf("signed" to true, "unsigned" to false)

    fun parse(bytes: ByteArray): SfrDirectory {
        // Permissive ASCII decoding: a truncated transfer may end mid-character.
        val text = buildString(bytes.size) {
            for (b in bytes) {
                val c = b.toInt() and 0xFF
                append(if (c in 0x20..0x7E || c == 0x0A || c == 0x0D || c == 0x09) c.toChar() else if (c == 0) ' ' else '\uFFFD')
            }
        }.trim()
        return parse(text)
    }

    fun parse(text: String): SfrDirectory {
        val entries = ArrayList<SfrInfo>()
        val unparsed = ArrayList<String>()
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith(";") || line.startsWith("#") || line.startsWith("//")) continue
            val e = parseLine(line)
            if (e != null) entries += e else unparsed += line
        }
        return SfrDirectory(entries, unparsed, text)
    }

    internal fun parseLine(line: String): SfrInfo? {
        val tokens = line.split(' ', '\t', ',', ';', '=', '|', ':').map { it.trim().trim('"', '\'') }.filter { it.isNotEmpty() }
        var address: Long? = null
        var size: Int? = null
        var type: SfrType? = null
        var signed: Boolean? = null
        var impliedSigned: Boolean? = null
        var name: String? = null
        for (t in tokens) {
            val lower = t.lowercase()
            when {
                address == null && HEX.matches(t) -> address = t.substring(2).toLong(16)
                size == null && address != null && t.toIntOrNull() in setOf(1, 2, 4, 8) -> size = t.toInt()
                type == null && lower in TYPES -> {
                    type = TYPES.getValue(lower)
                    if (lower.startsWith("u") || lower in setOf("dword", "word", "byte")) impliedSigned = false
                    if (lower.startsWith("i")) impliedSigned = true
                }
                signed == null && lower in SIGN -> signed = SIGN.getValue(lower)
                name == null && IDENT.matches(t) && lower !in TYPES && lower !in SIGN -> name = t
            }
        }
        val addr = address ?: return null
        val known = VsfrCatalog.byAddress(addr.toInt())
        val ty = type ?: known?.type ?: SfrType.UNKNOWN
        return SfrInfo(
            address = addr.toInt(),
            name = name ?: known?.name ?: hex32(addr.toInt()),
            sizeBytes = size ?: known?.sizeBytes ?: 4,
            type = ty,
            signed = signed ?: impliedSigned ?: (ty == SfrType.INT || ty == SfrType.FLOAT),
            source = SfrSource.DEVICE,
            unit = known?.unit,
            scale = known?.scale ?: 1.0,
            action = known?.action ?: false,
            note = known?.note,
        )
    }
}

/**
 * Built-in register catalogue (names/addresses from cdump/radiacode `types.py`), used when the
 * device's SFR file can't be read and to enrich it with units and safety flags.
 */
object VsfrCatalog {
    private fun u(addr: Int, name: String, size: Int = 4, unit: String? = null, scale: Double = 1.0, note: String? = null) =
        SfrInfo(addr, name, size, SfrType.UINT, false, SfrSource.CATALOG, unit, scale, note = note)
    private fun i(addr: Int, name: String, size: Int = 4, unit: String? = null, scale: Double = 1.0, note: String? = null) =
        SfrInfo(addr, name, size, SfrType.INT, true, SfrSource.CATALOG, unit, scale, note = note)
    private fun b(addr: Int, name: String) = SfrInfo(addr, name, 1, SfrType.BOOL, false, SfrSource.CATALOG)
    private fun f(addr: Int, name: String, unit: String? = null) = SfrInfo(addr, name, 4, SfrType.FLOAT, true, SfrSource.CATALOG, unit)
    private fun action(s: SfrInfo) = s.copy(action = true, note = "action register: never read in bulk")

    val entries: List<SfrInfo> = listOf(
        u(0x0500, "DEVICE_CTRL", 1), u(0x0502, "DEVICE_LANG", 1), action(b(0x0503, "DEVICE_ON")),
        u(0x0504, "DEVICE_TIME"),
        u(0x0510, "DISP_CTRL", 1), u(0x0511, "DISP_BRT", 1), u(0x0512, "DISP_CONTR", 1),
        u(0x0513, "DISP_OFF_TIME", note = "0=5 s, 1=10 s, 2=15 s, 3=30 s"), b(0x0514, "DISP_ON"),
        u(0x0515, "DISP_DIR", 1, note = "0=auto, 1=right, 2=left"), b(0x0516, "DISP_BACKLT_ON"),
        u(0x0520, "SOUND_CTRL", 2, note = "event bit mask"), u(0x0521, "SOUND_VOL", 1), b(0x0522, "SOUND_ON"),
        u(0x0523, "SOUND_BUTTON"),
        u(0x0530, "VIBRO_CTRL", 1, note = "event bit mask"), b(0x0531, "VIBRO_ON"),
        u(0x0540, "LEDS_CTRL"), u(0x0541, "LED0_BRT"), u(0x0542, "LED1_BRT"), u(0x0543, "LED2_BRT"), u(0x0544, "LED3_BRT"),
        u(0x0545, "LEDS_ON"),
        u(0x05E0, "ALARM_MODE", 1), action(u(0x05E1, "PLAY_SIGNAL", 1)),
        u(0x0600, "MS_CTRL"), u(0x0601, "MS_MODE"), u(0x0602, "MS_SUB_MODE"), action(b(0x0603, "MS_RUN")),
        u(0x0700, "BLE_TX_PWR", 1, note = "raw power index; mapping to dBm undocumented"),
        u(0x8000, "DR_LEV1_uR_h", unit = "µR/h"), u(0x8001, "DR_LEV2_uR_h", unit = "µR/h"),
        u(0x8002, "DS_LEV1_100uR", unit = "×100 µR"), u(0x8003, "DS_LEV2_100uR", unit = "×100 µR"),
        b(0x8004, "DS_UNITS"), u(0x8005, "CPS_FILTER", 1), u(0x8006, "RAW_FILTER"), action(b(0x8007, "DOSE_RESET")),
        u(0x8008, "CR_LEV1_cp10s", unit = "counts/10 s"), u(0x8009, "CR_LEV2_cp10s", unit = "counts/10 s"),
        b(0x800C, "USE_nSv_h"),
        f(0x8010, "CHN_TO_keV_A0", "keV"), f(0x8011, "CHN_TO_keV_A1", "keV/ch"), f(0x8012, "CHN_TO_keV_A2", "keV/ch²"),
        b(0x8013, "CR_UNITS"), u(0x8014, "DS_LEV1_uR", unit = "µR"), u(0x8015, "DS_LEV2_uR", unit = "µR"),
        u(0x8020, "CPS", unit = "cps"), u(0x8021, "DR_uR_h", unit = "µR/h"), u(0x8022, "DS_uR", unit = "µR"),
        f(0x8024, "TEMP_degC", "°C"),
        i(0x8025, "ACC_X", 2, note = "BLE reads are rejected on FW 4.14 (ha-radiacode)"),
        i(0x8026, "ACC_Y", 2, note = "BLE reads are rejected on FW 4.14 (ha-radiacode)"),
        i(0x8027, "ACC_Z", 2, note = "BLE reads are rejected on FW 4.14 (ha-radiacode)"),
        u(0x8028, "OPT", 2),
        f(0x8033, "RAW_TEMP_degC", "°C"), f(0x8034, "TEMP_UP_degC", "°C"), f(0x8035, "TEMP_DN_degC", "°C"),
        u(0xC000, "VBIAS_mV", 2, unit = "mV", note = "SiPM bias"), i(0xC001, "COMP_LEV", 2), action(b(0xC002, "CALIB_MODE")),
        u(0xC004, "DPOT_RDAC", 1), u(0xC005, "DPOT_RDAC_EEPROM", 1), u(0xC006, "DPOT_TOLER", 1),
        u(0xFFFF0000L.toInt(), "SYS_MCU_ID0"), u(0xFFFF0001L.toInt(), "SYS_MCU_ID1"), u(0xFFFF0002L.toInt(), "SYS_MCU_ID2"),
        u(0xFFFF0005L.toInt(), "SYS_DEVICE_ID"), u(0xFFFF0006L.toInt(), "SYS_SIGNATURE"),
        u(0xFFFF0007L.toInt(), "SYS_RX_SIZE", 2), u(0xFFFF0008L.toInt(), "SYS_TX_SIZE", 2),
        u(0xFFFF0009L.toInt(), "SYS_BOOT_VERSION"), u(0xFFFF000AL.toInt(), "SYS_TARGET_VERSION"),
        u(0xFFFF000BL.toInt(), "SYS_STATUS"),
        i(0xFFFF000CL.toInt(), "SYS_MCU_VREF", unit = "mV"),
        i(0xFFFF000DL.toInt(), "SYS_MCU_TEMP", unit = "°C", scale = 0.01, note = "centi-°C on the wire"),
        u(0xFFFF0010L.toInt(), "SYS_FW_VER_BT", note = "address uncertain (cdump writes 0xFFFF010): not read").copy(readable = false),
    )

    private val index = entries.associateBy { it.address }

    fun byAddress(address: Int): SfrInfo? = index[address]

    /** Registers that must never be included in a bulk read. */
    val actionAddresses: Set<Int> = entries.filter { it.action }.mapTo(HashSet()) { it.address }

    /** Device directory entries enriched with catalogue units/flags; catalogue alone if [device] is null/empty. */
    fun merged(device: SfrDirectory?): List<SfrInfo> {
        val dev = device?.entries.orEmpty()
        if (dev.isEmpty()) return entries
        return dev.map { d ->
            val c = index[d.address] ?: return@map d
            d.copy(unit = d.unit ?: c.unit, scale = if (d.scale != 1.0) d.scale else c.scale, action = d.action || c.action, readable = d.readable && c.readable, note = d.note ?: c.note)
        }
    }
}

/** A decoded register value. [raw] is the u32 as received; null = the device marked it invalid. */
data class RegisterReading(
    val info: SfrInfo,
    val raw: Long?,
) {
    val valid: Boolean get() = raw != null
    val rawHex: String? get() = raw?.let { "0x%08X".format(it) }
    /** Numeric value after type decoding and scaling (null if invalid or unknown type). */
    val value: Double? get() = raw?.let { VsfrDecoder.numeric(it, info) }
    val display: String get() = raw?.let { VsfrDecoder.display(it, info) } ?: "—"
}

object VsfrDecoder {
    /** Value from the low bytes of the u32, typed per [info], before scaling. */
    fun unscaled(raw: Long, info: SfrInfo): Double? {
        val r = raw and 0xFFFF_FFFFL
        return when (info.type) {
            SfrType.FLOAT -> Float.fromBits(r.toInt()).toDouble()
            SfrType.BOOL -> if (r != 0L) 1.0 else 0.0
            SfrType.INT, SfrType.UINT -> if (info.signed) when (info.sizeBytes) {
                1 -> r.toInt().toByte().toDouble()
                2 -> r.toInt().toShort().toDouble()
                else -> r.toInt().toDouble()
            } else when (info.sizeBytes) {
                1 -> (r and 0xFF).toDouble()
                2 -> (r and 0xFFFF).toDouble()
                else -> r.toDouble()
            }
            SfrType.UNKNOWN -> null
        }
    }

    fun numeric(raw: Long, info: SfrInfo): Double? = unscaled(raw, info)?.let { it * info.scale }

    fun display(raw: Long, info: SfrInfo): String {
        val v = numeric(raw, info) ?: return "0x%08X".format(raw and 0xFFFF_FFFFL)
        val text = when {
            info.type == SfrType.BOOL -> if (v != 0.0) "true" else "false"
            info.type == SfrType.FLOAT || info.scale != 1.0 -> "%.4g".format(java.util.Locale.ROOT, v)
            else -> v.toLong().toString()
        }
        return if (info.unit != null && info.type != SfrType.BOOL) "$text ${info.unit}" else text
    }
}

/**
 * `RD_VIRT_SFR_BATCH`: request `[u32 n][n × u32 id]`, reply `[u32 valid_flags]` followed by one u32
 * per register whose bit is set (invalid registers are omitted; ha-radiacode semantics). At most
 * [MAX_PER_REQUEST] registers per request since the validity mask is 32 bits wide.
 */
object VsfrBatch {
    const val MAX_PER_REQUEST = 32

    fun buildArgs(ids: List<Int>): ByteArray {
        require(ids.isNotEmpty() && ids.size <= MAX_PER_REQUEST) { "1..$MAX_PER_REQUEST registers per batch" }
        val w = ByteWriter(4 + 4 * ids.size).i32(ids.size)
        ids.forEach { w.i32(it) }
        return w.toByteArray()
    }

    /** Raw u32 per requested id, null where the device marked it invalid. */
    fun parse(payload: ByteArray, count: Int): List<Long?> {
        if (payload.size < 4) throw ProtocolException("VSFR batch reply too short: ${payload.size}")
        val r = ByteReader(payload)
        val flags = r.u32()
        val valid = (0 until count).count { flags and (1L shl it) != 0L }
        if (r.remaining < 4 * valid) throw ProtocolException("VSFR batch reply too short: ${payload.size} bytes for $valid valid registers")
        return List(count) { i -> if (flags and (1L shl i) != 0L) r.u32() else null }
    }
}

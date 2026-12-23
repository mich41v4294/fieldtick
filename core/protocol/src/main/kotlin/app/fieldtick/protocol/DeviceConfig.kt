package app.fieldtick.protocol

import java.nio.charset.Charset

/**
 * Parsed `VS.CONFIGURATION` text (CP1251, INI-like, nested `[..]`, `[[..]]`, `[[[..]]]` sections).
 *
 * The `[DataStructure]` section declares every DATA_BUF record layout. Firmware 4.15 changed
 * several layouts (wider real-time flags, new group 4/5 records, alarm events with payload),
 * so the decoder is driven by these declarations instead of hard-coded struct formats.
 */
class DeviceConfig private constructor(
    val deviceParams: Map<String, String>,
    val groups: Map<Int, GroupSchema>,
    val rawText: String,
) {
    val specFormatVersion: Int get() = deviceParams["SpecFormatVersion"]?.trim()?.toIntOrNull() ?: 0

    /** Detector-defined default alarm levels, if declared (rem/h based on 4.15). */
    fun param(name: String): String? = deviceParams[name]

    companion object {
        val CP1251: Charset = Charset.forName("windows-1251")

        fun fromBytes(bytes: ByteArray): DeviceConfig = parse(String(bytes, CP1251).trimEnd('\u0000'))

        fun parse(text: String): DeviceConfig {
            val params = LinkedHashMap<String, String>()
            val groups = LinkedHashMap<Int, GroupSchema>()
            var top: String? = null
            var groupName: String? = null
            var groupProps = LinkedHashMap<String, String>()
            var channels = mutableListOf<MutableMap<String, String>>()
            var channel: MutableMap<String, String>? = null

            fun flushGroup() {
                val name = groupName ?: return
                val id = groupProps["Id"]?.let(::parseIntLenient)
                if (id != null) {
                    groups[id] = GroupSchema.build(id, name, channels.map { it.toMap() })
                }
                groupName = null
                groupProps = LinkedHashMap()
                channels = mutableListOf()
                channel = null
            }

            for (raw in text.lineSequence()) {
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith(";") || line.startsWith("#")) continue
                if (line.startsWith("[")) {
                    val depth = line.takeWhile { it == '[' }.length
                    val name = line.trim('[', ']').trim()
                    when (depth) {
                        1 -> { flushGroup(); top = name }
                        2 -> if (top == "DataStructure") {
                            flushGroup(); groupName = name
                        }
                        3 -> if (top == "DataStructure" && groupName != null) {
                            channel = mutableMapOf("__name" to name).also { channels += it }
                        }
                    }
                    continue
                }
                val eq = line.indexOf('=')
                if (eq <= 0) continue
                val key = line.substring(0, eq).trim()
                val value = line.substring(eq + 1).trim()
                when {
                    top == "DeviceParams" -> params[key] = value
                    top == "DataStructure" && channel != null -> channel!![key] = value
                    top == "DataStructure" && groupName != null -> groupProps[key] = value
                }
            }
            flushGroup()
            return DeviceConfig(params, groups, text)
        }

        internal fun parseIntLenient(s: String): Int? {
            val t = s.trim()
            return if (t.startsWith("0x", true)) t.substring(2).toIntOrNull(16) else t.toIntOrNull()
        }

        /** Bundled 4.15 declarations (identical for all 1xx models), used when the device config can't be read. */
        fun bundled415(): DeviceConfig = bundled("default-config-4.15.txt")

        /** Bundled RC-103 4.14 declarations (record layouts only). */
        fun bundled414(): DeviceConfig = bundled("default-config-4.14.txt")

        private fun bundled(name: String): DeviceConfig {
            val stream = DeviceConfig::class.java.getResourceAsStream(name) ?: error("bundled config $name missing")
            return parse(stream.use { it.readBytes().toString(Charsets.UTF_8) })
        }
    }
}

/** Wire representation of a declared channel. Only types observed in vendor configs are accepted. */
enum class WireType(val code: Int, val size: Int) {
    F32(1, 4), U8(2, 1), U16(4, 2), I16(5, 2), U32(8, 4);

    fun read(r: ByteReader): Double = when (this) {
        F32 -> r.f32().toDouble()
        U8 -> r.u8().toDouble()
        U16 -> r.u16().toDouble()
        I16 -> r.i16().toDouble()
        U32 -> r.u32().toDouble()
    }

    companion object {
        fun of(code: Int): WireType? = entries.firstOrNull { it.code == code }
    }
}

data class ChannelSchema(
    val name: String,
    val id: Int,
    val type: WireType,
    val unit: String?,
    /** value = raw * scale + offset when the declaration has `Expr=1`. */
    val scale: Double,
    val offset: Double,
) {
    fun read(r: ByteReader): Double {
        val raw = type.read(r)
        return if (scale == 1.0 && offset == 0.0) raw else raw * scale + offset
    }
}

/**
 * A declared record group. [supported] is false when any channel uses an unknown wire type or
 * expression; such records cannot be skipped safely, so decoding must stop when one appears.
 */
data class GroupSchema(
    val id: Int,
    val name: String,
    val channels: List<ChannelSchema>,
    val supported: Boolean,
    val problem: String? = null,
) {
    val isEvent: Boolean get() = name == "GRP_Event"

    companion object {
        fun build(id: Int, name: String, raw: List<Map<String, String>>): GroupSchema {
            val out = mutableListOf<ChannelSchema>()
            for (ch in raw) {
                val chName = ch["__name"] ?: "?"
                val chId = ch["Id"]?.let(DeviceConfig::parseIntLenient)
                val dtype = ch["DType"]?.let(DeviceConfig::parseIntLenient)
                val type = dtype?.let(WireType::of)
                if (chId == null || type == null) {
                    return GroupSchema(id, name, out, false, "channel $chName: unsupported DType=${ch["DType"]}")
                }
                val expr = ch["Expr"]?.let(DeviceConfig::parseIntLenient) ?: 0
                var scale = 1.0
                var offset = 0.0
                when (expr) {
                    0 -> Unit
                    1 -> {
                        scale = ch["P1"]?.toDoubleOrNull()
                            ?: return GroupSchema(id, name, out, false, "channel $chName: Expr=1 without P1")
                        offset = ch["P2"]?.toDoubleOrNull() ?: 0.0
                    }
                    else -> return GroupSchema(id, name, out, false, "channel $chName: unsupported Expr=$expr")
                }
                val unit = ch["Unit"]?.trim('"')?.substringBefore('|')?.trim()?.ifEmpty { null }
                out += ChannelSchema(chName, chId, type, unit, scale, offset)
            }
            return GroupSchema(id, name, out, true)
        }
    }
}

/** Channel ids used in DataStructure declarations. */
object ChannelId {
    const val FLAGS = 0
    const val COUNT = 2
    const val COUNT_RATE = 3
    const val DOSE_RATE = 4
    const val DOSE_RATE_ERR = 5
    const val DURATION = 6
    const val DOSE = 7
    const val TEMPERATURE = 8
    const val CHARGE_LEVEL = 9
    const val EVENT = 14
    const val EVENT_CHN_MASK = 15
    const val COUNT_RATE_ERR = 16
    const val REAL_TIME_FLAGS = 17
    const val DOSE_COUNTER = 22
}

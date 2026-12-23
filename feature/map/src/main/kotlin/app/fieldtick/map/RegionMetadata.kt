package app.fieldtick.map

import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * What we store alongside each MapLibre offline region (its opaque `metadata` bytes). Versioned
 * line-based key=value format; unknown keys are ignored, so older app versions can read newer
 * records and vice versa.
 */
data class RegionMetadata(
    val name: String,
    val styleId: String,
    val bounds: GeoBounds,
    val minZoom: Int,
    val maxZoom: Int,
    val createdWallMs: Long,
    /** The user wants this region downloading (survives app restarts; cleared on pause). */
    val wantActive: Boolean = true,
    /** Paused automatically because a provider limit was hit. */
    val limitReached: Boolean = false,
    val estimatedBytes: Long = 0,
    /** Runtime byte guard captured at creation (≤ 0 = none). */
    val byteGuard: Long = 0,
) {
    fun encode(): ByteArray {
        val sb = StringBuilder(MAGIC).append('\n')
        fun kv(k: String, v: Any) = sb.append(k).append('=').append(URLEncoder.encode(v.toString(), "UTF-8")).append('\n')
        kv("name", name)
        kv("style", styleId)
        kv("s", bounds.south); kv("w", bounds.west); kv("n", bounds.north); kv("e", bounds.east)
        kv("minz", minZoom); kv("maxz", maxZoom)
        kv("created", createdWallMs)
        kv("active", wantActive)
        kv("limit", limitReached)
        kv("est", estimatedBytes)
        kv("guard", byteGuard)
        return sb.toString().toByteArray(StandardCharsets.UTF_8)
    }

    companion object {
        private const val MAGIC = "fieldtick-region/1"

        /** Decodes, or returns null for foreign / corrupt metadata (such regions are still listed). */
        fun decode(bytes: ByteArray?): RegionMetadata? {
            if (bytes == null || bytes.isEmpty()) return null
            val text = try { String(bytes, StandardCharsets.UTF_8) } catch (_: Exception) { return null }
            val lines = text.split('\n')
            if (lines.firstOrNull() != MAGIC) return null
            val m = HashMap<String, String>()
            for (l in lines.drop(1)) {
                val i = l.indexOf('=')
                if (i <= 0) continue
                m[l.substring(0, i)] = try { URLDecoder.decode(l.substring(i + 1), "UTF-8") } catch (_: Exception) { continue }
            }
            return try {
                RegionMetadata(
                    name = m["name"] ?: "",
                    styleId = m.getValue("style"),
                    bounds = GeoBounds(m.getValue("s").toDouble(), m.getValue("w").toDouble(), m.getValue("n").toDouble(), m.getValue("e").toDouble()),
                    minZoom = m.getValue("minz").toInt(),
                    maxZoom = m.getValue("maxz").toInt(),
                    createdWallMs = m["created"]?.toLongOrNull() ?: 0L,
                    wantActive = m["active"]?.toBooleanStrictOrNull() ?: false,
                    limitReached = m["limit"]?.toBooleanStrictOrNull() ?: false,
                    estimatedBytes = m["est"]?.toLongOrNull() ?: 0L,
                    byteGuard = m["guard"]?.toLongOrNull() ?: 0L,
                )
            } catch (_: Exception) {
                null
            }
        }
    }
}

package app.fieldtick.capture

import app.fieldtick.detector.FrameDirection
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Result of writing: size on disk and the names that went in. */
data class CaptureZipResult(val sizeBytes: Long, val entries: List<String>)

object CaptureZipWriter {
    fun write(prepared: PreparedCapture, out: OutputStream): CaptureZipResult {
        val stamp = prepared.data.createdAtWallMs
        val counting = CountingStream(out)
        ZipOutputStream(counting).use { zip ->
            // Fixed order and time: the same capture always yields the same bytes.
            prepared.files.forEach { f ->
                require(isSafeName(f.name)) { "unsafe entry name ${f.name}" }
                zip.putNextEntry(ZipEntry(f.name).apply { time = stamp })
                zip.write(f.bytes)
                zip.closeEntry()
            }
        }
        return CaptureZipResult(counting.count, prepared.files.map { it.name })
    }

    fun write(prepared: PreparedCapture, output: File): CaptureZipResult {
        output.parentFile?.mkdirs()
        return output.outputStream().buffered().use { write(prepared, it) }
    }

    fun toBytes(prepared: PreparedCapture): ByteArray {
        val bos = java.io.ByteArrayOutputStream()
        write(prepared, bos)
        return bos.toByteArray()
    }

    private class CountingStream(private val delegate: OutputStream) : OutputStream() {
        var count = 0L
        override fun write(b: Int) { delegate.write(b); count++ }
        override fun write(b: ByteArray, off: Int, len: Int) { delegate.write(b, off, len); count += len }
        override fun flush() = delegate.flush()
        override fun close() = delegate.close()
    }

    internal fun isSafeName(name: String) =
        name.isNotBlank() && !name.startsWith('/') && !name.contains('\\') && name.none { it == '\u0000' || it.isISOControl() } &&
            name.split('/').none { it.isEmpty() || it == "." || it == ".." }
}

/** A parsed capture archive of either generation. */
class CaptureArchive(
    /** 1 = the old guide report (`fieldtick.detector-guide-report`), 2 = capture format v2. */
    val version: Int,
    val manifest: JsonObject,
    /** Raw text of every entry (names are exactly as in the ZIP). */
    val files: Map<String, ByteArray>,
    /** Typed content: full for v2; for v1 only what maps (transport, notes, readings/events/logs as extras). */
    val data: CaptureData,
    /** Entries skipped by the reader (too big, unsafe name) so a tool can tell the user. */
    val skipped: List<String> = emptyList(),
) {
    fun text(name: String): String? = files[name]?.toString(Charsets.UTF_8)
}

class CaptureFormatException(message: String) : Exception(message)

object CaptureZipReader {
    const val MAX_ENTRY_BYTES = 16 * 1024 * 1024
    const val MAX_TOTAL_BYTES = 48 * 1024 * 1024
    const val MAX_ENTRIES = 2_000

    fun read(file: File): CaptureArchive = file.inputStream().buffered().use { read(it) }

    fun read(input: InputStream): CaptureArchive {
        val files = LinkedHashMap<String, ByteArray>()
        val skipped = ArrayList<String>()
        var total = 0L
        ZipInputStream(input).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                if (e.isDirectory) continue
                if (files.size + skipped.size >= MAX_ENTRIES) throw CaptureFormatException("too many entries")
                if (!CaptureZipWriter.isSafeName(e.name)) { skipped += e.name; continue }
                val bytes = readBounded(zip, MAX_ENTRY_BYTES)
                if (bytes == null) { skipped += e.name; continue }
                total += bytes.size
                if (total > MAX_TOTAL_BYTES) throw CaptureFormatException("archive too large")
                files[e.name] = bytes
            }
        }
        val manifestText = files["manifest.json"]?.toString(Charsets.UTF_8) ?: throw CaptureFormatException("manifest.json missing")
        val manifest = runCatching { Json.parseToJsonElement(manifestText).jsonObject }.getOrNull()
            ?: throw CaptureFormatException("manifest.json is not valid JSON")
        val schema = (manifest["schema"] as? kotlinx.serialization.json.JsonPrimitive)?.content
        val version = (manifest["version"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull() ?: 0
        return when {
            schema == CAPTURE_SCHEMA && version == CAPTURE_VERSION -> CaptureArchive(2, manifest, files, readV2(manifest, files), skipped)
            schema == GUIDE_REPORT_SCHEMA && version == 1 -> CaptureArchive(1, manifest, files, readV1(manifest, files), skipped)
            schema == CAPTURE_SCHEMA -> throw CaptureFormatException("capture format version $version is newer than this reader (supports $CAPTURE_VERSION)")
            else -> throw CaptureFormatException("not a FieldTick capture (schema=$schema)")
        }
    }

    private fun readBounded(zip: InputStream, limit: Int): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var n = 0
        while (true) {
            val r = zip.read(buf)
            if (r < 0) break
            n += r
            if (n > limit) return null
            out.write(buf, 0, r)
        }
        return out.toByteArray()
    }

    private fun readV2(manifest: JsonObject, files: Map<String, ByteArray>): CaptureData {
        fun obj(name: String): JsonObject? = files[name]?.toString(Charsets.UTF_8)?.let { runCatching { Json.parseToJsonElement(it).jsonObject }.getOrNull() }
        fun lines(name: String) = files[name]?.toString(Charsets.UTF_8)?.let { CaptureJson.parseLines(it) }.orEmpty()
        fun m(key: String) = (manifest[key] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it !is kotlinx.serialization.json.JsonNull }?.content
        val extras = files.filterKeys { it.startsWith("extra/") }.map { (name, bytes) ->
            CaptureExtra(name.removePrefix("extra/"), extraGroup(name), bytes.toString(Charsets.UTF_8))
        }
        return CaptureData(
            transport = CaptureTransport.fromId(m("transport")) ?: CaptureTransport.BLE,
            createdAtWallMs = m("createdAtWallMs")?.toLongOrNull() ?: 0,
            appVersion = m("appVersion").orEmpty(),
            durationMs = m("durationMs")?.toLongOrNull() ?: 0,
            outcome = runCatching { CaptureOutcome.valueOf(m("outcome").orEmpty().uppercase()) }.getOrDefault(CaptureOutcome.COMPLETE),
            advertisements = obj("advertisement.json")?.let(CaptureJson::parseAdvertisements).orEmpty(),
            gatt = obj("gatt.json")?.let(CaptureJson::parseGatt),
            usb = obj("usb.json")?.let(CaptureJson::parseUsb),
            lan = obj("lan.json")?.let(CaptureJson::parseLan),
            deviceInfo = obj("device-info.json")?.let(CaptureJson::parseDeviceInfo).orEmpty(),
            frames = lines("frames.jsonl").map(CaptureJson::parseFrame),
            markers = lines("markers.jsonl").map(CaptureJson::parseMarker),
            notes = files["notes.md"]?.toString(Charsets.UTF_8)?.removePrefix("# Notes")?.trim().orEmpty(),
            extras = extras,
            truncated = (manifest["truncated"] as? kotlinx.serialization.json.JsonArray).orEmpty().mapNotNull { it.jsonPrimitive.content }.toSet(),
            errors = (manifest["errors"] as? kotlinx.serialization.json.JsonArray).orEmpty().mapNotNull { it.jsonPrimitive.content },
            knownDriverId = m("knownDriver"),
            userModelHint = m("modelHint"),
        )
    }

    private fun extraGroup(name: String): ShareGroup = when {
        name.contains("reading") -> ShareGroup.READINGS
        name.contains("log") -> ShareGroup.LOGS
        name.contains("setting") -> ShareGroup.APP_SETTINGS
        else -> ShareGroup.NOTES
    }

    /** v1 (guide report): no raw frames; keep the manifest facts and the text entries as extras. */
    private fun readV1(manifest: JsonObject, files: Map<String, ByteArray>): CaptureData {
        fun m(key: String) = (manifest[key] as? kotlinx.serialization.json.JsonPrimitive)?.content
        val transport = when (m("transport")?.lowercase()) {
            "ble", "bluetooth le", "bluetooth_le" -> CaptureTransport.BLE
            "spp", "classic", "classic_bt" -> CaptureTransport.CLASSIC_BT
            "usb" -> CaptureTransport.USB
            "lan", "tcp", "http" -> CaptureTransport.LAN
            "audio" -> CaptureTransport.AUDIO
            else -> CaptureTransport.BLE
        }
        val groups = mapOf(
            "readings.jsonl" to ShareGroup.READINGS, "events.jsonl" to ShareGroup.READINGS, "observations.jsonl" to ShareGroup.READINGS,
            "logs.txt" to ShareGroup.LOGS, "diagnostics.txt" to ShareGroup.LOGS,
            "settings.json" to ShareGroup.APP_SETTINGS, "app-settings.json" to ShareGroup.APP_SETTINGS,
        )
        return CaptureData(
            transport = transport,
            createdAtWallMs = m("createdAtWallMs")?.toLongOrNull() ?: 0,
            notes = files["notes.txt"]?.toString(Charsets.UTF_8) ?: "",
            extras = groups.mapNotNull { (n, g) -> files[n]?.let { CaptureExtra(n, g, it.toString(Charsets.UTF_8)) } },
            knownDriverId = m("driver"),
        )
    }

    /** Convenience for tools: only the IN frames of a v2 capture, in order. */
    fun inboundFrames(archive: CaptureArchive): List<CaptureFrame> = archive.data.frames.filter { it.direction == FrameDirection.IN }
}

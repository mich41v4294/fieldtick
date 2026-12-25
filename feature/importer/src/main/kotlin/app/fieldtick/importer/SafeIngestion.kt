package app.fieldtick.importer

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import app.fieldtick.data.storage.FileStore
import app.fieldtick.export.XmlSecurity
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.charset.Charset
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipInputStream
import javax.xml.stream.XMLInputFactory
import javax.xml.stream.XMLStreamConstants

/** Per-type byte caps enforced during stream ingestion and handler parsing. */
object ImportSizeCaps {
    const val BACKUP_ZIP_BYTES: Long = 512L * 1024 * 1024
    const val BACKUP_UNCOMPRESSED_BYTES: Long = 2L * 1024 * 1024 * 1024
    const val JSON_CONFIG_BYTES: Long = 1L * 1024 * 1024
    const val JSON_TRACK_BYTES: Long = 16L * 1024 * 1024
    const val TSV_TRACK_BYTES: Long = 32L * 1024 * 1024
    const val XML_SPECTRUM_BYTES: Long = 16L * 1024 * 1024
    /** Large OSMAND exports can contain tens of thousands of waypoints. */
    const val GPX_BYTES: Long = 64L * 1024 * 1024
    const val IMAGE_BYTES: Long = 32L * 1024 * 1024
    const val UNKNOWN_BYTES: Long = 16L * 1024 * 1024
    const val MAX_ZIP_ENTRIES: Int = 10_000
    const val SNIFF_HEAD_BYTES: Int = 16 * 1024

    /** Hard ceiling allowed while copying an untyped stream before content sniffing completes. */
    const val HARD_INGEST_BYTES: Long = BACKUP_ZIP_BYTES

    /** Maximum byte size permitted for a file once its content kind is known. */
    fun capFor(kind: ImportKind, isJsonTrack: Boolean = false): Long = when (kind) {
        ImportKind.BACKUP_ZIP -> BACKUP_ZIP_BYTES
        ImportKind.DETECTOR_SETTINGS, ImportKind.APP_SETTINGS, ImportKind.DETECTOR_CONFIG -> JSON_CONFIG_BYTES
        ImportKind.TRACK -> if (isJsonTrack) JSON_TRACK_BYTES else TSV_TRACK_BYTES
        ImportKind.GPX -> GPX_BYTES
        ImportKind.SPECTRUM -> XML_SPECTRUM_BYTES
        ImportKind.IMAGE -> IMAGE_BYTES
        ImportKind.UNKNOWN -> UNKNOWN_BYTES
    }
}

/** Content-derived facts inspected from magic bytes and bounded prefixes (never filename/MIME). */
data class FileSniff(
    val isZip: Boolean = false,
    val zipHasManifest: Boolean = false,
    val zipHasDatabase: Boolean = false,
    val zipManifestJson: String? = null,
    val imageMime: String? = null,
    val looksLikeXml: Boolean = false,
    val xmlRootName: String? = null,
    val xmlNamespace: String? = null,
    val xmlThreatDetected: Boolean = false,
    val looksLikeJsonObject: Boolean = false,
    val jsonSchema: String? = null,
    val jsonHasMarkers: Boolean = false,
    val looksLikeTsvTrack: Boolean = false,
)

/** Safe content sniffer and zip validator. */
object ContentSniffer {

    /**
     * Inspects [file] by magic bytes and bounded header reads. Rejects unsafe zip entry paths and
     * flags XML DOCTYPE/ENTITY declarations before any DOM parser is invoked.
     */
    fun inspect(file: File): FileSniff {
        val head = readHead(file, ImportSizeCaps.SNIFF_HEAD_BYTES)
        if (head.isEmpty()) return FileSniff()

        // 1. ZIP magic (PK\x03\x04 or empty archive PK\x05\x06 or spanned PK\x07\x08)
        if (isZipMagic(head)) {
            return inspectZip(file)
        }

        // 2. Image magic bytes
        detectImageMime(head)?.let { mime ->
            return FileSniff(imageMime = mime)
        }

        // 3. Text sniffing (handles UTF-8/UTF-16 BOMs and zero-interleaved UTF-16)
        val text = decodeSample(head)
        val trimmed = text.removePrefix("\uFEFF").trimStart()

        // XML security check: scan full file if it starts like XML or declares a DTD/entity
        val looksLikeXml = trimmed.startsWith("<")
        if (looksLikeXml) {
            val fullThreat = checkXmlThreatBounded(file)
            if (fullThreat) {
                return FileSniff(looksLikeXml = true, xmlThreatDetected = true)
            }
            val (root, ns) = sniffXmlRoot(file)
            return FileSniff(looksLikeXml = true, xmlRootName = root, xmlNamespace = ns)
        }

        // TSV RadiaCode track header
        if (trimmed.startsWith("Track:")) {
            return FileSniff(looksLikeTsvTrack = true)
        }

        // JSON object (check schema/format/markers)
        if (trimmed.startsWith("{")) {
            var schema = sniffJsonStringField(trimmed, "schema") ?: sniffJsonStringField(trimmed, "format")
            var hasMarkers = trimmed.contains("\"markers\"")
            if (file.length() > ImportSizeCaps.JSON_CONFIG_BYTES && (schema == null || !hasMarkers)) {
                // A large track's markers can be far beyond the 16 KiB sniff header. Scan a bounded
                // prefix in chunks, retaining overlap so keys split across reads are still found.
                val scanned = scanJsonMetadata(file, charsetOf(head))
                if (schema == null) schema = scanned.schema
                hasMarkers = hasMarkers || scanned.hasMarkers
            }
            // For small JSON files (< 1 MiB), verify schema/markers cleanly via JSONObject if head didn't catch it
            if (!hasMarkers && file.length() <= ImportSizeCaps.JSON_CONFIG_BYTES) {
                runCatching {
                    val obj = JSONObject(file.readText(Charsets.UTF_8).removePrefix("\uFEFF"))
                    val exactSchema = obj.optString("schema").ifBlank { obj.optString("format") }.ifBlank { null }
                    return FileSniff(
                        looksLikeJsonObject = true,
                        jsonSchema = schema ?: exactSchema,
                        jsonHasMarkers = obj.has("markers"),
                    )
                }
            }
            return FileSniff(looksLikeJsonObject = true, jsonSchema = schema, jsonHasMarkers = hasMarkers)
        }

        return FileSniff()
    }

    private fun inspectZip(file: File): FileSniff {
        var hasManifest = false
        var hasDb = false
        var manifestJson: String? = null
        var entries = 0
        var totalUncompressed = 0L

        ZipInputStream(BufferedInputStream(FileInputStream(file))).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                entries++
                if (entries > ImportSizeCaps.MAX_ZIP_ENTRIES) {
                    throw ImportException(ImportErrorCode.ZIP_BOMB, "Archive contains too many entries (>$entries)")
                }
                val name = entry.name
                validateZipEntryName(name)
                if (!entry.isDirectory) {
                    if (name == "manifest.json") {
                        hasManifest = true
                        manifestJson = readEntryCapped(zis, 64 * 1024).toString(Charsets.UTF_8)
                    } else if (name == "database/fieldtick.db") {
                        hasDb = true
                    }
                    // Guard against zip bombs without extracting to disk
                    val size = entry.size
                    if (size > 0) {
                        totalUncompressed += size
                        if (totalUncompressed > ImportSizeCaps.BACKUP_UNCOMPRESSED_BYTES) {
                            throw ImportException(ImportErrorCode.ZIP_BOMB, "Archive uncompressed size exceeds limit")
                        }
                    }
                }
                zis.closeEntry()
            }
        }
        return FileSniff(
            isZip = true,
            zipHasManifest = hasManifest,
            zipHasDatabase = hasDb,
            zipManifestJson = manifestJson,
        )
    }

    /** Rejects zip-slip traversal paths (absolute paths, `..`, backslashes, NUL bytes). */
    fun validateZipEntryName(name: String) {
        if (name.isEmpty() || name.contains('\u0000') || name.startsWith("/") || name.startsWith("\\") ||
            name.contains(":") || name.split('/', '\\').any { it == ".." }
        ) {
            throw ImportException(ImportErrorCode.UNSAFE_ZIP_PATH, "Unsafe path in archive: $name")
        }
        val base = File("/sandbox").canonicalFile
        val resolved = File(base, name).canonicalFile
        if (resolved.path != base.path && !resolved.path.startsWith(base.path + File.separator)) {
            throw ImportException(ImportErrorCode.UNSAFE_ZIP_PATH, "Unsafe path in archive: $name")
        }
    }

    private fun readEntryCapped(input: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            if (out.size() + n > maxBytes) {
                throw ImportException(ImportErrorCode.ZIP_BOMB, "Archive metadata entry exceeds $maxBytes bytes")
            }
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun checkXmlThreatBounded(file: File): Boolean {
        if (file.length() > ImportSizeCaps.GPX_BYTES) return false
        return file.inputStream().buffered().use {
            XmlSecurity.containsDoctypeOrEntity(it, ImportSizeCaps.GPX_BYTES.toInt(), "XML")
        }
    }

    private fun isZipMagic(head: ByteArray): Boolean =
        head.size >= 4 &&
            head[0] == 0x50.toByte() &&
            head[1] == 0x4B.toByte() &&
            ((head[2] == 0x03.toByte() && head[3] == 0x04.toByte()) ||
                (head[2] == 0x05.toByte() && head[3] == 0x06.toByte()) ||
                (head[2] == 0x07.toByte() && head[3] == 0x08.toByte()))

    internal fun detectImageMime(head: ByteArray): String? {
        if (head.size >= 3 &&
            head[0] == 0xFF.toByte() && head[1] == 0xD8.toByte() && head[2] == 0xFF.toByte()
        ) return "image/jpeg"
        if (head.size >= 8 &&
            head[0] == 0x89.toByte() && head[1] == 0x50.toByte() &&
            head[2] == 0x4E.toByte() && head[3] == 0x47.toByte() &&
            head[4] == 0x0D.toByte() && head[5] == 0x0A.toByte() &&
            head[6] == 0x1A.toByte() && head[7] == 0x0A.toByte()
        ) return "image/png"
        if (head.size >= 12 &&
            head[0] == 'R'.code.toByte() && head[1] == 'I'.code.toByte() &&
            head[2] == 'F'.code.toByte() && head[3] == 'F'.code.toByte() &&
            head[8] == 'W'.code.toByte() && head[9] == 'E'.code.toByte() &&
            head[10] == 'B'.code.toByte() && head[11] == 'P'.code.toByte()
        ) return "image/webp"
        if (head.size >= 6 &&
            head[0] == 'G'.code.toByte() && head[1] == 'I'.code.toByte() &&
            head[2] == 'F'.code.toByte() && head[3] == '8'.code.toByte() &&
            (head[4] == '7'.code.toByte() || head[4] == '9'.code.toByte()) &&
            head[5] == 'a'.code.toByte()
        ) return "image/gif"
        if (head.size >= 12 &&
            head[4] == 'f'.code.toByte() && head[5] == 't'.code.toByte() &&
            head[6] == 'y'.code.toByte() && head[7] == 'p'.code.toByte()
        ) {
            val brand = String(head, 8, 4, Charsets.US_ASCII).lowercase(Locale.ROOT)
            if (brand in setOf("heic", "heix", "hevc", "hevx", "mif1", "msf1", "avif", "avis")) {
                return if (brand.startsWith("avi")) "image/avif" else "image/heic"
            }
        }
        return null
    }

    private fun readHead(file: File, maxBytes: Int): ByteArray {
        val len = minOf(file.length(), maxBytes.toLong()).toInt()
        if (len <= 0) return ByteArray(0)
        val buf = ByteArray(len)
        FileInputStream(file).use { input ->
            var off = 0
            while (off < len) {
                val n = input.read(buf, off, len - off)
                if (n <= 0) break
                off += n
            }
            return if (off == len) buf else buf.copyOf(off)
        }
    }

    private data class JsonMetadata(val schema: String?, val hasMarkers: Boolean)

    /** Scans at most one JSON-track cap, without retaining the file or a DOM tree. */
    private fun scanJsonMetadata(file: File, charset: Charset): JsonMetadata {
        var schema: String? = null
        var hasMarkers = false
        val maxChars = ImportSizeCaps.JSON_TRACK_BYTES.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val overlap = StringBuilder()
        val buffer = CharArray(8 * 1024)
        var scanned = 0
        try {
            file.inputStream().buffered().reader(charset).use { reader ->
                while (scanned < maxChars) {
                    val n = reader.read(buffer, 0, minOf(buffer.size, maxChars - scanned))
                    if (n < 0) break
                    scanned += n
                    val text = overlap.toString() + String(buffer, 0, n)
                    if (schema == null) {
                        schema = sniffJsonStringField(text, "schema") ?: sniffJsonStringField(text, "format")
                    }
                    if (!hasMarkers && JSON_MARKER_KEY.containsMatchIn(text)) hasMarkers = true
                    overlap.setLength(0)
                    overlap.append(text.takeLast(256))
                }
            }
        } catch (_: Exception) {
            // The header facts are still useful if a provider file disappears or cannot be decoded.
        }
        return JsonMetadata(schema, hasMarkers)
    }

    private fun charsetOf(bytes: ByteArray): Charset {
        fun b(i: Int) = if (i < bytes.size) bytes[i].toInt() and 0xFF else -1
        return when {
            b(0) == 0xFE && b(1) == 0xFF -> Charsets.UTF_16BE
            b(0) == 0xFF && b(1) == 0xFE -> Charsets.UTF_16LE
            b(0) == 0x00 && b(1) > 0x00 -> Charsets.UTF_16BE
            b(0) > 0x00 && b(1) == 0x00 -> Charsets.UTF_16LE
            else -> Charsets.UTF_8
        }
    }

    private fun decodeSample(bytes: ByteArray): String = String(bytes, charsetOf(bytes))

    /**
     * Finds the first element with StAX instead of assuming that the XML prolog fits in the 16 KiB
     * sniff header. Comments and processing instructions may be arbitrarily long; StAX still consumes
     * only a bounded stream and never builds a DOM or a document-sized string.
     */
    private fun sniffXmlRoot(file: File): Pair<String?, String?> = try {
        file.inputStream().buffered().use { input ->
            val secured = XmlSecurity.cappedInputStream(input, ImportSizeCaps.HARD_INGEST_BYTES.toInt(), "XML")
            // Strip comments before StAX: Xerces buffers a complete comment in scanComment, so a large
            // prolog comment would otherwise need comment-sized heap here too — and a failed sniff would
            // misclassify a perfectly valid GPX/spectrum file as unsupported.
            val stripped = XmlSecurity.commentStrippingInputStream(secured)
            val factory = XMLInputFactory.newFactory()
            runCatching { factory.setProperty(XMLInputFactory.IS_NAMESPACE_AWARE, true) }
            runCatching { factory.setProperty(XMLInputFactory.SUPPORT_DTD, false) }
            runCatching { factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false) }
            val reader = factory.createXMLStreamReader(stripped)
            try {
                while (reader.hasNext()) {
                    if (reader.next() == XMLStreamConstants.START_ELEMENT) {
                        return reader.localName to reader.namespaceURI
                    }
                }
                null to null
            } finally {
                runCatching { reader.close() }
            }
        }
    } catch (_: Exception) {
        null to null
    }

    private val JSON_MARKER_KEY = Regex("\"markers\"\\s*:")

    private fun sniffJsonStringField(text: String, field: String): String? {
        val pattern = Regex(""""${Regex.escape(field)}"\s*:\s*"([^"\\]{1,120})"""")
        return pattern.find(text)?.groupValues?.getOrNull(1)
    }
}

/**
 * Safely copies incoming `content://` streams into the app's cache directory, enforcing size caps
 * and computing SHA-256 while streaming.
 */
class SafeIngestion(
    private val cacheRoot: File,
) {
    /** Copies [uri] via [resolver] to a fresh staged cache file with a hard byte cap. */
    fun copyFromUri(
        resolver: ContentResolver,
        uri: Uri,
        declaredMime: String? = null,
        maxBytes: Long = ImportSizeCaps.HARD_INGEST_BYTES,
    ): StagedImportFile {
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        if (scheme != ContentResolver.SCHEME_CONTENT && scheme != ContentResolver.SCHEME_ANDROID_RESOURCE && scheme != ContentResolver.SCHEME_FILE) {
            throw ImportException(ImportErrorCode.READ_FAILED, "Unsupported URI scheme: ${scheme ?: "none"}")
        }
        val displayName = queryDisplayName(resolver, uri) ?: uri.lastPathSegment ?: "import"
        val resolvedMime = declaredMime ?: runCatching { resolver.getType(uri) }.getOrNull()
        val input = try {
            resolver.openInputStream(uri)
        } catch (e: SecurityException) {
            throw ImportException(ImportErrorCode.READ_FAILED, "Permission denied reading shared file", e)
        } catch (e: Exception) {
            throw ImportException(ImportErrorCode.READ_FAILED, "Cannot open shared file: ${e.message}", e)
        } ?: throw ImportException(ImportErrorCode.READ_FAILED, "Provider returned an empty stream")

        return input.use { copyFromStream(it, displayName, resolvedMime, uri.toString(), maxBytes) }
    }

    /** Copies [input] to a fresh staged cache file with a hard byte cap and SHA-256 digest. */
    fun copyFromStream(
        input: InputStream,
        displayName: String,
        declaredMime: String? = null,
        sourceUri: String = "",
        maxBytes: Long = ImportSizeCaps.HARD_INGEST_BYTES,
    ): StagedImportFile {
        val id = UUID.randomUUID().toString()
        val dir = File(cacheRoot, id)
        if (!dir.mkdirs() && !dir.isDirectory) {
            throw ImportException(ImportErrorCode.READ_FAILED, "Cannot create staging directory")
        }
        val safeName = FileStore.sanitizeFileName(displayName)
        val outFile = File(dir, safeName)
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        try {
            FileOutputStream(outFile).use { out ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > maxBytes) {
                        throw ImportException(
                            ImportErrorCode.TOO_LARGE,
                            "File exceeds maximum allowed size ($maxBytes bytes)",
                        )
                    }
                    digest.update(buf, 0, n)
                    out.write(buf, 0, n)
                }
            }
        } catch (e: OutOfMemoryError) {
            dir.deleteRecursively()
            throw ImportException(ImportErrorCode.READ_FAILED, "Not enough memory while reading file", e)
        } catch (e: Exception) {
            dir.deleteRecursively()
            if (e is ImportException) throw e
            throw ImportException(ImportErrorCode.READ_FAILED, "Failed reading file: ${e.message}", e)
        }
        val sha256 = digest.digest().joinToString("") { "%02x".format(it) }
        return StagedImportFile(
            id = id,
            file = outFile,
            displayName = displayName,
            declaredMime = declaredMime,
            sizeBytes = total,
            sha256 = sha256,
            sourceUri = sourceUri,
        )
    }

    /** Deletes a previously staged file and its parent directory. */
    fun cleanup(staged: StagedImportFile) {
        val parent = staged.file.parentFile ?: return
        if (parent.canonicalPath.startsWith(cacheRoot.canonicalPath + File.separator)) {
            parent.deleteRecursively()
        } else {
            staged.file.delete()
        }
    }

    /** Removes all staged import files (call on hub close or app housekeeping). */
    fun cleanupOld(maxAgeMs: Long = 24 * 60 * 60_000L, nowMs: Long = System.currentTimeMillis()) {
        val children = cacheRoot.listFiles() ?: return
        for (c in children) {
            if (nowMs - c.lastModified() > maxAgeMs) c.deleteRecursively()
        }
    }

    private fun queryDisplayName(resolver: ContentResolver, uri: Uri): String? = runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0)?.takeIf { it.isNotBlank() } else null
        }
    }.getOrNull()
}

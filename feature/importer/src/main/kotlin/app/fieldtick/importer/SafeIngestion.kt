package app.fieldtick.importer

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import app.fieldtick.data.storage.FileStore
import app.fieldtick.export.BgeigieLogReader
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
import java.util.zip.ZipException
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory

/** Per-type byte caps enforced during stream ingestion and handler parsing. */
object ImportSizeCaps {
    /** Files taken from one share or open-with; the rest are left out and the hub says so ([ImportHubUiState.skippedOverLimit]). */
    const val MAX_FILES_PER_SHARE: Int = 100
    const val BACKUP_ZIP_BYTES: Long = 512L * 1024 * 1024
    const val BACKUP_UNCOMPRESSED_BYTES: Long = 2L * 1024 * 1024 * 1024
    const val JSON_CONFIG_BYTES: Long = 1L * 1024 * 1024
    const val JSON_TRACK_BYTES: Long = 16L * 1024 * 1024
    const val TSV_TRACK_BYTES: Long = 32L * 1024 * 1024
    const val XML_SPECTRUM_BYTES: Long = 16L * 1024 * 1024
    /** A RadiaCode spectrogram (`.rcspg`); kept in sync with [app.fieldtick.export.RcspgFormat.MAX_BYTES]. */
    const val RCSPG_BYTES: Long = 64L * 1024 * 1024
    /**
     * Large OSMAND exports can contain millions of waypoints/track points. Cap: 200 MiB
     * (200 * 1024 * 1024 = 209,715,200 bytes), the project's binary byte-unit convention.
     * Kept in sync with [app.fieldtick.export.GpxReader.DEFAULT_MAX_BYTES].
     */
    const val GPX_BYTES: Long = 200L * 1024 * 1024
    const val IMAGE_BYTES: Long = 32L * 1024 * 1024
    /** A shared trip file (`*.fieldtick`). Kept in sync with [app.fieldtick.export.TripFormat.MAX_FILE_BYTES]. */
    const val TRIP_BYTES: Long = 256L * 1024 * 1024
    /** Total decompressed bytes of one trip file. Kept in sync with [app.fieldtick.export.TripFormat.MAX_UNCOMPRESSED_BYTES]. */
    const val TRIP_UNCOMPRESSED_BYTES: Long = 1L * 1024 * 1024 * 1024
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
        ImportKind.TRIP -> TRIP_BYTES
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
    /** Safecast bGeigie log: `#` banner lines, then a `$BNRDD`/`$BMRDD`/`$BGRDD`/`$BNXRDD` record. */
    val looksLikeBgeigieLog: Boolean = false,
    /** RadiaCode spectrogram (`.rcspg`): first line `Spectrogram: …`. */
    val looksLikeRcspg: Boolean = false,
)

/** Safe content sniffer and zip validator. */
object ContentSniffer {

    /**
     * Inspects [file] by magic bytes and bounded header reads. Rejects unsafe zip entry paths and
     * flags XML DOCTYPE/ENTITY declarations before any DOM parser is invoked.
     */
    fun inspect(file: File, strings: ImportStrings? = null): FileSniff {
        val head = readHead(file, ImportSizeCaps.SNIFF_HEAD_BYTES)
        if (head.isEmpty()) return FileSniff()

        // 1. ZIP magic (PK\x03\x04 or empty archive PK\x05\x06 or spanned PK\x07\x08)
        if (isZipMagic(head)) {
            return inspectZip(file, strings)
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

        if (trimmed.startsWith("Spectrogram:")) {
            return FileSniff(looksLikeRcspg = true)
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

        // Safecast bGeigie log: skip blank/# banner lines, the first data line must be a record.
        val firstData = trimmed.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.startsWith("#") }
        if (firstData != null && BgeigieLogReader.isRecordLine(firstData)) {
            return FileSniff(looksLikeBgeigieLog = true)
        }

        return FileSniff()
    }

    /**
     * Identifies a zip without inflating anything but `manifest.json` (capped at 64 KiB of bytes
     * actually read). Entry names come from the central directory; declared sizes are never trusted
     * and never summed. A damaged central directory falls back to a bounded streaming scan that
     * counts the bytes it really inflates and aborts past the binary-unit caps.
     */
    private fun inspectZip(file: File, strings: ImportStrings?): FileSniff {
        val found = try {
            ZipFile(file).use { zf ->
                var entries = 0
                var manifestJson: String? = null
                var hasManifest = false
                var hasDb = false
                val it = zf.entries()
                while (it.hasMoreElements()) {
                    val entry = it.nextElement()
                    entries++
                    checkEntryCount(entries, strings)
                    validateZipEntryName(entry.name, strings)
                    if (entry.isDirectory) continue
                    if (entry.name == "manifest.json") {
                        hasManifest = true
                        manifestJson = zf.getInputStream(entry).use { readEntryCapped(it, MANIFEST_SNIFF_BYTES, strings) }
                            .toString(Charsets.UTF_8)
                    } else if (entry.name == "database/fieldtick.db") {
                        hasDb = true
                    }
                }
                ZipFacts(hasManifest, hasDb, manifestJson)
            }
        } catch (e: ZipException) {
            try {
                inspectZipStreaming(file, strings, ImportSizeCaps.BACKUP_UNCOMPRESSED_BYTES)
            } catch (e2: IllegalArgumentException) {
                throw damagedZip(strings, e2)
            } catch (e2: java.io.EOFException) {
                throw damagedZip(strings, e2)
            } catch (e2: ZipException) {
                throw damagedZip(strings, e2)
            }
        } catch (e: IllegalArgumentException) {
            // Entry names that are not valid UTF-8 ("MALFORMED"), reported by the JDK as IllegalArgumentException.
            throw damagedZip(strings, e)
        } catch (e: java.io.EOFException) {
            throw damagedZip(strings, e)
        }
        return FileSniff(
            isZip = true,
            zipHasManifest = found.hasManifest,
            zipHasDatabase = found.hasDb,
            zipManifestJson = found.manifestJson,
        )
    }

    private fun damagedZip(strings: ImportStrings?, cause: Throwable) =
        ImportException(ImportErrorCode.CORRUPT_FILE, strings.textOr(R.string.imp_msg_import_failed, "Import failed"), cause)

    internal class ZipFacts(val hasManifest: Boolean, val hasDb: Boolean, val manifestJson: String?)

    private fun checkEntryCount(entries: Int, strings: ImportStrings?) {
        if (entries > ImportSizeCaps.MAX_ZIP_ENTRIES) {
            throw ImportException(ImportErrorCode.ZIP_BOMB, strings.textOr(R.string.imp_msg_zip_too_many, "Archive contains too many entries (>$entries)", entries))
        }
    }

    /** Fallback for archives whose central directory cannot be read; counts real inflated bytes. */
    internal fun inspectZipStreaming(file: File, strings: ImportStrings?, inflateCapBytes: Long): ZipFacts {
        var hasManifest = false
        var hasDb = false
        var manifestJson: String? = null
        var entries = 0
        var totalInflated = 0L
        val buf = ByteArray(8192)
        ZipInputStream(BufferedInputStream(FileInputStream(file))).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                entries++
                checkEntryCount(entries, strings)
                validateZipEntryName(entry.name, strings)
                if (entry.isDirectory) continue
                val isManifest = entry.name == "manifest.json"
                if (isManifest) hasManifest = true else if (entry.name == "database/fieldtick.db") hasDb = true
                val manifestOut = if (isManifest) ByteArrayOutputStream() else null
                var entryBytes = 0L
                while (true) {
                    val n = zis.read(buf)
                    if (n < 0) break
                    entryBytes += n
                    totalInflated += n
                    if (totalInflated > inflateCapBytes) {
                        throw ImportException(ImportErrorCode.ZIP_BOMB, strings.textOr(R.string.imp_msg_zip_uncompressed, "Archive uncompressed size exceeds limit"))
                    }
                    if (manifestOut != null) {
                        if (entryBytes > MANIFEST_SNIFF_BYTES) {
                            throw ImportException(ImportErrorCode.ZIP_BOMB, strings.textOr(R.string.imp_msg_zip_meta_too_large, "Archive metadata entry exceeds $MANIFEST_SNIFF_BYTES bytes", MANIFEST_SNIFF_BYTES))
                        }
                        manifestOut.write(buf, 0, n)
                    }
                }
                if (manifestOut != null) manifestJson = manifestOut.toByteArray().toString(Charsets.UTF_8)
                zis.closeEntry()
            }
        }
        return ZipFacts(hasManifest, hasDb, manifestJson)
    }

    private const val MANIFEST_SNIFF_BYTES = 64 * 1024

    /** Rejects zip-slip traversal paths (absolute paths, `..`, backslashes, NUL bytes). */
    fun validateZipEntryName(name: String, strings: ImportStrings? = null) {
        if (name.isEmpty() || name.contains('\u0000') || name.startsWith("/") || name.startsWith("\\") ||
            name.contains(":") || name.split('/', '\\').any { it == ".." }
        ) {
            throw ImportException(ImportErrorCode.UNSAFE_ZIP_PATH, strings.textOr(R.string.imp_msg_zip_unsafe_path, "Unsafe path in archive: $name", name))
        }
        val base = File("/sandbox").canonicalFile
        val resolved = File(base, name).canonicalFile
        if (resolved.path != base.path && !resolved.path.startsWith(base.path + File.separator)) {
            throw ImportException(ImportErrorCode.UNSAFE_ZIP_PATH, strings.textOr(R.string.imp_msg_zip_unsafe_path, "Unsafe path in archive: $name", name))
        }
    }

    private fun readEntryCapped(input: InputStream, maxBytes: Int, strings: ImportStrings?): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            if (out.size() + n > maxBytes) {
                throw ImportException(ImportErrorCode.ZIP_BOMB, strings.textOr(R.string.imp_msg_zip_meta_too_large, "Archive metadata entry exceeds $maxBytes bytes", maxBytes))
            }
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    /**
     * Scans at most one GPX-cap of declarations. Files above [ImportSizeCaps.GPX_BYTES] are skipped:
     * every XML-consuming kind (GPX 200 MiB, spectrum 16 MiB, tracks/configs smaller) is rejected by
     * its size cap in [ImportRegistry.resolve] before any handler consumes it, so such a file can
     * never be parsed and no document-sized scan is needed here.
     */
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
     * Finds the first element with XmlPull instead of assuming that the XML prolog fits in the 16 KiB
     * sniff header. Comments and processing instructions may be arbitrarily long; the parser still
     * consumes only a bounded stream and never builds a DOM or a document-sized string.
     */
    private fun sniffXmlRoot(file: File): Pair<String?, String?> = try {
        file.inputStream().buffered().use { input ->
            val secured = XmlSecurity.cappedInputStream(input, ImportSizeCaps.HARD_INGEST_BYTES.toInt(), "XML")
            // Strip comments before parsing so a large prolog comment never needs comment-sized heap
            // here — and a failed sniff would misclassify a perfectly valid GPX/spectrum file as
            // unsupported.
            val stripped = XmlSecurity.commentStrippingInputStream(secured)
            val parser = XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }.newPullParser()
            parser.setInput(stripped, null)
            var result: Pair<String?, String?> = null to null
            while (parser.eventType != XmlPullParser.END_DOCUMENT) {
                if (parser.next() == XmlPullParser.START_TAG) {
                    result = parser.name to parser.namespace
                    break
                }
            }
            result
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
    private val strings: ImportStrings,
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
            throw ImportException(ImportErrorCode.READ_FAILED, strings.get(R.string.imp_msg_ingest_bad_scheme, scheme ?: "none"))
        }
        val displayName = queryDisplayName(resolver, uri) ?: uri.lastPathSegment ?: "import"
        val resolvedMime = declaredMime ?: runCatching { resolver.getType(uri) }.getOrNull()
        val input = try {
            resolver.openInputStream(uri)
        } catch (e: SecurityException) {
            throw ImportException(ImportErrorCode.READ_FAILED, strings.get(R.string.imp_msg_ingest_permission), e)
        } catch (e: Exception) {
            throw ImportException(ImportErrorCode.READ_FAILED, strings.get(R.string.imp_msg_ingest_cannot_open, e.message.orEmpty()), e)
        } ?: throw ImportException(ImportErrorCode.READ_FAILED, strings.get(R.string.imp_msg_ingest_empty_stream))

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
            throw ImportException(ImportErrorCode.READ_FAILED, strings.get(R.string.imp_msg_ingest_no_staging))
        }
        val safeName = FileStore.sanitizeFileName(displayName)
        val outFile = File(dir, safeName)
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        var consecutiveZeroReads = 0
        try {
            FileOutputStream(outFile).use { out ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (n == 0) {
                        // A well-behaved stream never returns 0 for a full buffer. Some flaky
                        // ContentProvider streams do, which would otherwise spin here forever
                        // ("loading" until the user or the system kills the app).
                        if (++consecutiveZeroReads >= MAX_CONSECUTIVE_ZERO_READS) {
                            throw ImportException(
                                ImportErrorCode.READ_FAILED,
                                strings.get(R.string.imp_msg_ingest_stalled),
                            )
                        }
                        continue
                    }
                    consecutiveZeroReads = 0
                    total += n
                    if (total > maxBytes) {
                        throw ImportException(
                            ImportErrorCode.TOO_LARGE,
                            strings.get(R.string.imp_msg_ingest_too_large, maxBytes),
                        )
                    }
                    digest.update(buf, 0, n)
                    out.write(buf, 0, n)
                }
            }
        } catch (e: OutOfMemoryError) {
            dir.deleteRecursively()
            throw ImportException(ImportErrorCode.READ_FAILED, strings.get(R.string.imp_msg_ingest_oom), e)
        } catch (e: Exception) {
            dir.deleteRecursively()
            if (e is ImportException) throw e
            throw ImportException(ImportErrorCode.READ_FAILED, strings.get(R.string.imp_msg_ingest_read_failed, e.message.orEmpty()), e)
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

    private companion object {
        /** Consecutive zero-byte reads tolerated before a provider stream is treated as broken. */
        const val MAX_CONSECUTIVE_ZERO_READS = 16
    }
}

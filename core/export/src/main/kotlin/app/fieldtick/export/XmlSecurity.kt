package app.fieldtick.export

import org.w3c.dom.Document
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.InputStream
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Shared XML parsing guard against XXE and entity-expansion bombs.
 *
 * Android's built-in DOM parser silently ignores `disallow-doctype-decl`, so documents declaring a DTD
 * (`<!DOCTYPE`) or entities (`<!ENTITY`) are rejected *before* parsing (UTF-8, UTF-16BE/LE with or without BOM).
 */
object XmlSecurity {

    /**
     * Reads at most [maxBytes] from [input], rejects any DOCTYPE/ENTITY declaration, and parses with a
     * hardened namespace-aware [DocumentBuilderFactory].
     */
    fun parseSecure(input: InputStream, maxBytes: Int, label: String = "XML"): Document {
        val bytes = readCapped(input, maxBytes, label)
        if (containsDoctypeOrEntity(bytes)) {
            throw ExportFormatException("$label must not contain a DOCTYPE or ENTITY declaration")
        }
        return try {
            secureDocumentBuilderFactory().newDocumentBuilder().parse(bytes.inputStream())
        } catch (e: org.xml.sax.SAXException) {
            throw ExportFormatException("$label is not well-formed: ${e.message}", e)
        }
    }

    /**
     * Reads up to [maxBytes] bytes from [input]; throws [ExportFormatException] immediately if exceeded.
     */
    fun readCapped(input: InputStream, maxBytes: Int, label: String = "XML"): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) throw ExportFormatException("$label is too large")
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    /**
     * True if [bytes] contains a `<!DOCTYPE` or `<!ENTITY` declaration (case-insensitive).
     * ASCII, UTF-16BE and UTF-16LE declarations are recognized without creating a document-sized string.
     */
    fun containsDoctypeOrEntity(bytes: ByteArray): Boolean = containsDeclaration(bytes, 0, bytes.size)

    /**
     * Opens a bounded stream which rejects a document as soon as it exceeds [maxBytes] or contains a
     * DOCTYPE/ENTITY declaration. The parser can consume the stream directly instead of buffering it.
     */
    fun cappedInputStream(input: InputStream, maxBytes: Int, label: String = "XML"): InputStream =
        CappedXmlInputStream(input, maxBytes, label)

    /**
     * Streaming counterpart to [containsDoctypeOrEntity]. It reads at most [maxBytes] bytes and keeps
     * only a small overlap for declarations split across input chunks.
     */
    fun containsDoctypeOrEntity(input: InputStream, maxBytes: Int, label: String = "XML"): Boolean {
        val stream = CappedXmlInputStream(input, maxBytes, label)
        val buffer = ByteArray(64 * 1024)
        return try {
            while (stream.read(buffer) >= 0) {
                // The stream throws as soon as a declaration or the byte cap is found.
            }
            false
        } catch (e: ExportFormatException) {
            if (e.message?.contains("DOCTYPE") == true || e.message?.contains("ENTITY") == true) true
            else throw e
        }
    }

    /** A namespace-aware factory that refuses DTDs and external entities where the platform allows it. */
    fun secureDocumentBuilderFactory(): DocumentBuilderFactory {
        val f = DocumentBuilderFactory.newInstance()
        f.isNamespaceAware = true
        f.isExpandEntityReferences = false
        runCatching { f.isXIncludeAware = false }
        for ((feature, value) in listOf(
            "http://apache.org/xml/features/disallow-doctype-decl" to true,
            "http://xml.org/sax/features/external-general-entities" to false,
            "http://xml.org/sax/features/external-parameter-entities" to false,
            "http://apache.org/xml/features/nonvalidating/load-external-dtd" to false,
        )) {
            // Android's parser supports only a subset of features; unsupported ones throw.
            runCatching { f.setFeature(feature, value) }
        }
        runCatching { f.setAttribute("http://javax.xml.XMLConstants/property/accessExternalDTD", "") }
        runCatching { f.setAttribute("http://javax.xml.XMLConstants/property/accessExternalSchema", "") }
        return f
    }

    private fun containsDeclaration(bytes: ByteArray, offset: Int, length: Int): Boolean {
        for (start in offset until offset + length) {
            for (pattern in declarationPatterns) {
                if (start + pattern.size <= offset + length && matches(bytes, start, pattern)) return true
            }
        }
        return false
    }

    private fun matches(bytes: ByteArray, start: Int, pattern: ByteArray): Boolean {
        for (i in pattern.indices) {
            val actual = bytes[start + i].toInt() and 0xFF
            val expected = pattern[i].toInt() and 0xFF
            val asciiCaseDifference = actual in 'A'.code..'Z'.code && actual + 32 == expected
            if (actual != expected && !asciiCaseDifference) return false
        }
        return true
    }

    private val declarationPatterns: List<ByteArray> = buildList {
        for (name in listOf("doctype", "entity")) {
            val ascii = "<!$name".toByteArray(Charsets.US_ASCII)
            add(ascii)
            add(ByteArray(ascii.size * 2) { i -> if (i % 2 == 0) ascii[i / 2] else 0.toByte() })
            add(ByteArray(ascii.size * 2) { i -> if (i % 2 == 0) 0.toByte() else ascii[i / 2] })
        }
    }

    /** A bounded stream with a rolling declaration scanner; no document-sized allocation is made. */
    private class CappedXmlInputStream(
        input: InputStream,
        private val maxBytes: Int,
        private val label: String,
    ) : FilterInputStream(input) {
        private var total = 0L
        private val history = ByteArray(64)
        private var historySize = 0

        override fun read(): Int {
            val value = `in`.read()
            if (value >= 0) onBytes(byteArrayOf(value.toByte()), 0, 1)
            return value
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val count = `in`.read(buffer, offset, length)
            if (count > 0) onBytes(buffer, offset, count)
            return count
        }

        private fun onBytes(buffer: ByteArray, offset: Int, count: Int) {
            total += count
            if (total > maxBytes) throw ExportFormatException("$label is too large")

            val combined = ByteArray(historySize + count)
            if (historySize > 0) System.arraycopy(history, 0, combined, 0, historySize)
            System.arraycopy(buffer, offset, combined, historySize, count)
            if (containsDeclaration(combined, 0, combined.size)) {
                throw ExportFormatException("$label must not contain a DOCTYPE or ENTITY declaration")
            }

            val keep = minOf(history.size, combined.size)
            System.arraycopy(combined, combined.size - keep, history, 0, keep)
            historySize = keep
        }
    }
}

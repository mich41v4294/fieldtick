package app.fieldtick.export

import org.w3c.dom.Document
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.Locale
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
     * True if [bytes] contains a `<!DOCTYPE` or `<!ENTITY` declaration (case-insensitive). Detects UTF-16BE/LE
     * from a BOM or ASCII zero-byte interleaving; otherwise decodes as UTF-8.
     */
    fun containsDoctypeOrEntity(bytes: ByteArray): Boolean {
        fun b(i: Int) = if (i < bytes.size) bytes[i].toInt() and 0xFF else -1
        val charset = when {
            b(0) == 0xFE && b(1) == 0xFF -> Charsets.UTF_16BE
            b(0) == 0xFF && b(1) == 0xFE -> Charsets.UTF_16LE
            // No BOM: ASCII ('<' or whitespace) interleaved with zero bytes.
            b(0) == 0x00 && b(1) > 0x00 -> Charsets.UTF_16BE
            b(0) > 0x00 && b(1) == 0x00 -> Charsets.UTF_16LE
            else -> Charsets.UTF_8
        }
        val text = String(bytes, charset).lowercase(Locale.ROOT)
        return text.contains("<!doctype") || text.contains("<!entity")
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
}

package app.fieldtick.export

import org.w3c.dom.Document
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.io.PushbackInputStream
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
     * Removes XML comments without retaining their contents. StAX implementations may buffer an
     * entire comment while scanning it; a generated 38 MiB prolog comment can therefore exhaust a
     * small heap even when the document itself is streamed. Comments have no semantic value to the
     * GPX reader (or to a root-element sniff), while CDATA and processing instructions are passed
     * through unchanged.
     */
    fun commentStrippingInputStream(input: InputStream): InputStream =
        CommentStrippingInputStream(input)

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

    private enum class XmlState { NORMAL, COMMENT, CDATA, PROCESSING_INSTRUCTION }

    private data class Encoding(val unitSize: Int, val littleEndian: Boolean)

    /**
     * A small-state streaming filter for ASCII-compatible XML and UTF-16/UTF-32. Only a chunk and
     * a possible split marker are retained; in particular, a comment is never copied into a
     * document-sized buffer. The input is pushed back after encoding detection so no bytes are lost.
     */
    private class CommentStrippingInputStream(input: InputStream) : InputStream() {
        private val source = PushbackInputStream(input, 4)
        private val encoding = detectEncoding()
        private val unitSize = encoding.unitSize
        private val littleEndian = encoding.littleEndian
        private val less = ascii("<")
        private val commentOpen = ascii("<!--")
        private val commentClose = ascii("-->")
        private val cdataOpen = ascii("<![CDATA[")
        private val cdataClose = ascii("]]>")
        private val piOpen = ascii("<?")
        private val piClose = ascii("?>")
        private val maxMarkerSize = maxOf(commentOpen.size, cdataOpen.size, piOpen.size)

        private val pending = ByteArrayOutputStream()
        private val output = ByteArrayOutputStream()
        private val readBuffer = ByteArray(8 * 1024)
        private val oneByte = ByteArray(1)
        private var outputBytes = ByteArray(0)
        private var outputOffset = 0
        private var inputEof = false
        private var state = XmlState.NORMAL

        override fun read(): Int {
            val count = read(oneByte, 0, 1)
            return if (count < 0) -1 else oneByte[0].toInt() and 0xFF
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            while (outputOffset >= outputBytes.size) {
                outputBytes = ByteArray(0)
                outputOffset = 0
                output.reset()
                if (!inputEof) {
                    val count = source.read(readBuffer)
                    when {
                        count < 0 -> inputEof = true
                        count > 0 -> {
                            pending.write(readBuffer, 0, count)
                            process(false)
                        }
                    }
                }
                if (inputEof && pending.size() > 0) process(true)
                if (output.size() > 0) {
                    outputBytes = output.toByteArray()
                    output.reset()
                    outputOffset = 0
                } else if (inputEof) {
                    return -1
                }
            }
            val count = minOf(length, outputBytes.size - outputOffset)
            System.arraycopy(outputBytes, outputOffset, buffer, offset, count)
            outputOffset += count
            return count
        }

        override fun close() = source.close()

        private fun process(final: Boolean) {
            val data = pending.toByteArray()
            var position = 0
            while (position < data.size) {
                when (state) {
                    XmlState.NORMAL -> {
                        val start = indexOf(data, less, position)
                        if (start < 0) {
                            val complete = if (final) data.size else data.size - data.size % unitSize
                            if (complete > position) output.write(data, position, complete - position)
                            position = complete
                            break
                        }
                        if (start > position) {
                            output.write(data, position, start - position)
                            position = start
                        }
                        // Wait for a possible marker split across input chunks. At EOF the bytes are
                        // emitted normally, allowing StAX to report the original malformed XML.
                        if (!final && data.size - position < maxMarkerSize) break
                        when {
                            matches(data, position, commentOpen) -> {
                                state = XmlState.COMMENT
                                position += commentOpen.size
                            }
                            matches(data, position, cdataOpen) -> {
                                output.write(data, position, cdataOpen.size)
                                state = XmlState.CDATA
                                position += cdataOpen.size
                            }
                            matches(data, position, piOpen) -> {
                                output.write(data, position, piOpen.size)
                                state = XmlState.PROCESSING_INSTRUCTION
                                position += piOpen.size
                            }
                            else -> {
                                // A truncated code unit at EOF is passed through for StAX to reject.
                                val count = minOf(unitSize, data.size - position)
                                output.write(data, position, count)
                                position += count
                            }
                        }
                    }

                    XmlState.COMMENT -> {
                        val end = indexOf(data, commentClose, position)
                        if (end >= 0) {
                            state = XmlState.NORMAL
                            position = end + commentClose.size
                        } else {
                            position = if (final) data.size else tailPosition(data, position, commentClose.size)
                            break
                        }
                    }

                    XmlState.CDATA, XmlState.PROCESSING_INSTRUCTION -> {
                        val close = if (state == XmlState.CDATA) cdataClose else piClose
                        val end = indexOf(data, close, position)
                        if (end >= 0) {
                            val after = end + close.size
                            output.write(data, position, after - position)
                            position = after
                            state = XmlState.NORMAL
                        } else {
                            val complete = if (final) data.size else data.size - data.size % unitSize
                            val keep = if (final) 0 else minOf(close.size - unitSize, (complete - position).coerceAtLeast(0))
                            val emitEnd = complete - keep
                            if (emitEnd > position) output.write(data, position, emitEnd - position)
                            position = if (final) data.size else emitEnd
                            break
                        }
                    }
                }
            }
            pending.reset()
            if (position < data.size) pending.write(data, position, data.size - position)
        }

        private fun tailPosition(data: ByteArray, position: Int, closeSize: Int): Int {
            val complete = data.size - data.size % unitSize
            val keep = minOf(closeSize - unitSize, (complete - position).coerceAtLeast(0))
            return complete - keep
        }

        private fun indexOf(data: ByteArray, pattern: ByteArray, from: Int): Int {
            var offset = from
            val last = data.size - pattern.size
            while (offset <= last) {
                if (matches(data, offset, pattern)) return offset
                offset += unitSize
            }
            return -1
        }

        private fun matches(data: ByteArray, offset: Int, pattern: ByteArray): Boolean {
            if (offset < 0 || offset + pattern.size > data.size) return false
            for (index in pattern.indices) {
                if (data[offset + index] != pattern[index]) return false
            }
            return true
        }

        private fun ascii(text: String): ByteArray {
            val result = ByteArray(text.length * unitSize)
            for ((index, char) in text.withIndex()) {
                val offset = index * unitSize
                val value = char.code
                when (unitSize) {
                    1 -> result[offset] = value.toByte()
                    2 -> if (littleEndian) {
                        result[offset] = value.toByte()
                        result[offset + 1] = 0
                    } else {
                        result[offset] = 0
                        result[offset + 1] = value.toByte()
                    }
                    4 -> if (littleEndian) {
                        result[offset] = value.toByte()
                        result[offset + 1] = 0
                        result[offset + 2] = 0
                        result[offset + 3] = 0
                    } else {
                        result[offset] = 0
                        result[offset + 1] = 0
                        result[offset + 2] = 0
                        result[offset + 3] = value.toByte()
                    }
                }
            }
            return result
        }

        private fun detectEncoding(): Encoding {
            val head = ByteArray(4)
            var count = 0
            while (count < head.size) {
                val read = source.read(head, count, head.size - count)
                if (read < 0) break
                if (read > 0) count += read
            }
            if (count > 0) source.unread(head, 0, count)
            fun at(index: Int): Int = if (index < count) head[index].toInt() and 0xFF else -1
            fun isByte(index: Int, value: Int): Boolean = at(index) == value
            return when {
                // UTF-32 BOMs must be checked before their UTF-16 prefixes.
                count >= 4 && isByte(0, 0) && isByte(1, 0) && isByte(2, 0xFE) && isByte(3, 0xFF) -> Encoding(4, false)
                count >= 4 && isByte(0, 0xFF) && isByte(1, 0xFE) && isByte(2, 0) && isByte(3, 0) -> Encoding(4, true)
                count >= 4 && isByte(0, 0) && isByte(1, 0) && isByte(2, 0) && isByte(3, '<'.code) -> Encoding(4, false)
                count >= 4 && isByte(0, '<'.code) && isByte(1, 0) && isByte(2, 0) && isByte(3, 0) -> Encoding(4, true)
                count >= 2 && isByte(0, 0xFE) && isByte(1, 0xFF) -> Encoding(2, false)
                count >= 2 && isByte(0, 0xFF) && isByte(1, 0xFE) -> Encoding(2, true)
                count >= 2 && isByte(0, 0) && isByte(1, '<'.code) -> Encoding(2, false)
                count >= 2 && isByte(0, '<'.code) && isByte(1, 0) -> Encoding(2, true)
                else -> Encoding(1, false)
            }
        }
    }
}

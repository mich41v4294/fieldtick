package app.fieldtick.export

import org.w3c.dom.Document
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.IOException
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

    /** Consecutive zero-byte reads tolerated from a source stream before it is treated as broken. */
    private const val MAX_CONSECUTIVE_ZERO_READS = 16

    /** Read chunk for the streaming comment filter; large chunks keep per-byte scanning sequential. */
    private const val STRIP_READ_BUFFER = 64 * 1024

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
     * Removes XML comments without retaining their contents. XML pull parsers may buffer an
     * entire comment while scanning it; a generated 38 MiB prolog comment can therefore exhaust a
     * small heap even when the document itself is streamed. Comments have no semantic value to the
     * GPX reader (or to a root-element sniff), while CDATA and processing instructions are passed
     * through unchanged.
     */
    fun commentStrippingInputStream(input: InputStream): InputStream =
        CommentStrippingInputStream(input)

    /**
     * Name and namespace of the first element of [input], read with XmlPull (comments stripped first, never a
     * DOM or a document-sized string). Returns `null to null` when there is no element or the XML is malformed.
     * Wrap [input] in [cappedInputStream] first when it is untrusted.
     */
    fun firstElement(input: InputStream): Pair<String?, String?> = try {
        val parser = XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }.newPullParser()
        parser.setInput(commentStrippingInputStream(input), null)
        var result: Pair<String?, String?> = null to null
        while (parser.eventType != XmlPullParser.END_DOCUMENT) {
            if (parser.next() == XmlPullParser.START_TAG) {
                result = parser.name to parser.namespace
                break
            }
        }
        result
    } catch (_: Exception) {
        null to null
    }

    /**
     * Runs [input] (typically the capped + comment-stripping chain) on a helper thread that fills a
     * few fixed-size blocks ahead of the consumer, so the byte-level security/comment filtering
     * overlaps with the XML parser instead of preceding it on the same core. Memory stays bounded
     * to [READ_AHEAD_BLOCKS] blocks; any failure of the filter chain (cap exceeded, DOCTYPE found,
     * I/O error) is re-thrown unchanged to the reader. Closing the stream stops the helper thread.
     */
    fun readAheadInputStream(input: InputStream): InputStream = ReadAheadInputStream(input)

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

    /** Longest declaration pattern is 18 bytes (UTF-16 `<!doctype`); the seam keeps ample margin. */
    private const val HISTORY_BYTES = 64
    private const val SEAM_HEAD_BYTES = 32

    private const val LT: Byte = 0x3C
    private const val NUL: Byte = 0
    private const val BANG: Byte = 0x21

    /**
     * Declaration scan with a candidate-byte prefilter. Every recognized pattern begins with `<`
     * (ASCII `<!doctype`/`<!entity` and UTF-16LE `<\0!\0…`) or with NUL (UTF-16BE `\0<\0!…`), so a
     * byte that is neither can never start a declaration and is skipped with a single comparison
     * instead of six pattern attempts. At promising candidates the second byte gates the full
     * match: `<!` (ASCII), `<\0` (UTF-16LE) or `\0<` (UTF-16BE).
     */
    private fun containsDeclaration(bytes: ByteArray, offset: Int, length: Int): Boolean {
        val end = offset + length
        var i = offset
        while (i < end) {
            val b = bytes[i]
            if (b == LT) {
                if (i + 1 < end) {
                    val second = bytes[i + 1]
                    if (second == BANG || second == NUL) {
                        for (pattern in declarationPatterns) {
                            if (i + pattern.size <= end && matches(bytes, i, pattern, end)) return true
                        }
                    }
                }
            } else if (b == NUL && i + 1 < end && bytes[i + 1] == LT) {
                for (pattern in declarationPatterns) {
                    if (i + pattern.size <= end && matches(bytes, i, pattern, end)) return true
                }
            }
            i++
        }
        return false
    }

    /** Compares [pattern] at [start]; [limit] is the last valid byte, so stale buffer tail is never read. */
    private fun matches(bytes: ByteArray, start: Int, pattern: ByteArray, limit: Int): Boolean {
        if (start < 0 || start + pattern.size > limit) return false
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
        private val history = ByteArray(HISTORY_BYTES)
        private var historySize = 0

        /** Small reusable `history tail + chunk head` view for declarations straddling two reads. */
        private val seam = ByteArray(HISTORY_BYTES + SEAM_HEAD_BYTES)
        private val singleByte = ByteArray(1)

        override fun read(): Int {
            val value = `in`.read()
            if (value >= 0) {
                singleByte[0] = value.toByte()
                onBytes(singleByte, 0, 1)
            }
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

            // The chunk is scanned in place (no per-read copy of the whole chunk); only the seam
            // with the previous chunk, at most a few dozen bytes, is stitched together.
            if (historySize > 0) {
                val head = minOf(count, SEAM_HEAD_BYTES)
                System.arraycopy(history, 0, seam, 0, historySize)
                System.arraycopy(buffer, offset, seam, historySize, head)
                if (containsDeclaration(seam, 0, historySize + head)) throw declarationFound()
            }
            if (containsDeclaration(buffer, offset, count)) throw declarationFound()

            if (count >= HISTORY_BYTES) {
                System.arraycopy(buffer, offset + count - HISTORY_BYTES, history, 0, HISTORY_BYTES)
                historySize = HISTORY_BYTES
            } else {
                val keep = minOf(HISTORY_BYTES - count, historySize)
                System.arraycopy(history, historySize - keep, history, 0, keep)
                System.arraycopy(buffer, offset, history, keep, count)
                historySize = keep + count
            }
        }

        private fun declarationFound() =
            ExportFormatException("$label must not contain a DOCTYPE or ENTITY declaration")
    }

    private const val READ_AHEAD_BLOCK_BYTES = 256 * 1024
    private const val READ_AHEAD_BLOCKS = 4

    private class ReadAheadInputStream(private val source: InputStream) : InputStream() {
        private class Block(val data: ByteArray, val length: Int, val failure: Throwable?, val eof: Boolean)

        private val queue = java.util.concurrent.ArrayBlockingQueue<Block>(READ_AHEAD_BLOCKS)
        private var current: Block? = null
        private var position = 0
        private var finished = false
        private val oneByte = ByteArray(1)

        @Volatile private var closed = false
        private val worker = Thread({ pump() }, "fieldtick-xml-readahead").apply {
            isDaemon = true
            start()
        }

        private fun pump() {
            try {
                while (!closed) {
                    val buffer = ByteArray(READ_AHEAD_BLOCK_BYTES)
                    val count = source.read(buffer, 0, buffer.size)
                    when {
                        count < 0 -> { queue.put(Block(buffer, 0, null, true)); return }
                        count > 0 -> queue.put(Block(buffer, count, null, false))
                    }
                }
            } catch (_: InterruptedException) {
                // close() interrupted a blocked put: nobody is listening any more.
            } catch (t: Throwable) {
                if (!closed) {
                    try { queue.put(Block(EMPTY, 0, t, false)) } catch (_: InterruptedException) { /* closed */ }
                }
            }
        }

        override fun read(): Int {
            val count = read(oneByte, 0, 1)
            return if (count < 0) -1 else oneByte[0].toInt() and 0xFF
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            while (true) {
                val block = current
                if (block != null && position < block.length) {
                    val count = minOf(length, block.length - position)
                    System.arraycopy(block.data, position, buffer, offset, count)
                    position += count
                    return count
                }
                if (finished) return -1
                if (closed) throw IOException("Stream closed")
                val next = try {
                    queue.take()
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw java.io.InterruptedIOException("Interrupted while reading XML")
                }
                next.failure?.let { finished = true; throw it }
                if (next.eof) { finished = true; return -1 }
                current = next
                position = 0
            }
        }

        override fun close() {
            if (closed) return
            closed = true
            worker.interrupt()
            runCatching { worker.join(CLOSE_JOIN_MS) }
            runCatching { source.close() }
            queue.clear()
            current = null
        }

        private companion object {
            val EMPTY = ByteArray(0)
            const val CLOSE_JOIN_MS = 2_000L
        }
    }

    private enum class XmlState { NORMAL, COMMENT, CDATA, PROCESSING_INSTRUCTION }

    private data class Encoding(val unitSize: Int, val littleEndian: Boolean)

    /**
     * A small-state streaming filter for ASCII-compatible XML and UTF-16/UTF-32. Only a chunk and
     * a possible split marker are retained; in particular, a comment is never copied into a
     * document-sized buffer. The input is pushed back after encoding detection so no bytes are lost.
     *
     * The filter works on two reusable buffers (pending input, produced output) so a large
     * comment-free document is scanned and copied a bounded number of times per chunk rather than
     * allocating per chunk. Marker search is a tight first-byte loop, not a per-offset matcher call.
     */
    private class CommentStrippingInputStream(input: InputStream) : InputStream() {
        private val source = PushbackInputStream(input, 4)
        private val encoding = detectEncoding()
        private val unitSize = encoding.unitSize
        private val littleEndian = encoding.littleEndian
        private val commentOpen = ascii("<!--")
        private val commentClose = ascii("-->")
        private val cdataOpen = ascii("<![CDATA[")
        private val cdataClose = ascii("]]>")
        private val piOpen = ascii("<?")
        private val piClose = ascii("?>")
        private val maxMarkerSize = maxOf(commentOpen.size, cdataOpen.size, piOpen.size)

        private var pending = ByteArray(0)
        private var pendingLen = 0
        private var out = ByteArray(STRIP_READ_BUFFER + maxMarkerSize)
        private var outLen = 0
        private var outOffset = 0
        private val oneByte = ByteArray(1)
        private var inputEof = false
        private var state = XmlState.NORMAL
        private var consecutiveZeroReads = 0

        override fun read(): Int {
            val count = read(oneByte, 0, 1)
            return if (count < 0) -1 else oneByte[0].toInt() and 0xFF
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            while (outOffset >= outLen) {
                outLen = 0
                outOffset = 0
                if (!inputEof) {
                    if (pending.size < STRIP_READ_BUFFER) pending = ByteArray(STRIP_READ_BUFFER)
                    val count = source.read(pending, pendingLen, pending.size - pendingLen)
                    when {
                        count < 0 -> inputEof = true
                        count > 0 -> {
                            consecutiveZeroReads = 0
                            pendingLen += count
                            process(false)
                        }
                        else -> {
                            // A stream that returns 0 for a full buffer would spin here forever;
                            // surface it instead of hanging the caller.
                            if (++consecutiveZeroReads > MAX_CONSECUTIVE_ZERO_READS) {
                                throw IOException("Underlying stream delivered no data")
                            }
                        }
                    }
                }
                if (inputEof && pendingLen > 0) process(true)
                if (outLen > 0) {
                    outOffset = 0
                } else if (inputEof) {
                    return -1
                }
            }
            val count = minOf(length, outLen - outOffset)
            System.arraycopy(out, outOffset, buffer, offset, count)
            outOffset += count
            return count
        }

        override fun close() = source.close()

        /**
         * Scans [0, pendingLen) of [pending], appending transformated bytes to [out]. Input and
         * output are separate buffers: output is never larger than input (comments are dropped,
         * everything else is copied verbatim), so no intermediate copies are needed.
         */
        private fun process(final: Boolean) {
            var position = 0
            val data = pending
            val size = pendingLen
            ensureOut(size - position)
            while (position < size) {
                when (state) {
                    XmlState.NORMAL -> {
                        // Only `<!` and `<?` can open a comment/CDATA/PI, so ordinary tags are copied
                        // in long runs instead of being stopped at, one write per element.
                        val start = indexOfDeclaration(data, position, size)
                        if (start < 0) {
                            val complete = if (final) size else scanLimit
                            if (complete > position) writeOut(data, position, complete - position)
                            position = maxOf(position, complete)
                            break
                        }
                        if (start > position) {
                            writeOut(data, position, start - position)
                            position = start
                        }
                        // Wait for a possible marker split across input chunks. At EOF the bytes are
                        // emitted normally, allowing the XML parser to report the original malformed XML.
                        if (!final && size - position < maxMarkerSize) break
                        when {
                            matches(data, position, commentOpen) -> {
                                state = XmlState.COMMENT
                                position += commentOpen.size
                            }
                            matches(data, position, cdataOpen) -> {
                                writeOut(data, position, cdataOpen.size)
                                state = XmlState.CDATA
                                position += cdataOpen.size
                            }
                            matches(data, position, piOpen) -> {
                                writeOut(data, position, piOpen.size)
                                state = XmlState.PROCESSING_INSTRUCTION
                                position += piOpen.size
                            }
                            else -> {
                                // `<!DOCTYPE`-like or truncated: pass one code unit through for the parser.
                                val count = minOf(unitSize, size - position)
                                writeOut(data, position, count)
                                position += count
                            }
                        }
                    }

                    XmlState.COMMENT -> {
                        val end = indexOfMarker(data, position, size, commentClose)
                        if (end >= 0) {
                            state = XmlState.NORMAL
                            position = end + commentClose.size
                        } else {
                            position = if (final) size else tailPosition(size, position, commentClose.size)
                            break
                        }
                    }

                    XmlState.CDATA, XmlState.PROCESSING_INSTRUCTION -> {
                        val close = if (state == XmlState.CDATA) cdataClose else piClose
                        val end = indexOfMarker(data, position, size, close)
                        if (end >= 0) {
                            val after = end + close.size
                            writeOut(data, position, after - position)
                            position = after
                            state = XmlState.NORMAL
                        } else {
                            val complete = if (final) size else size - size % unitSize
                            val keep = if (final) 0 else minOf(close.size - unitSize, (complete - position).coerceAtLeast(0))
                            val emitEnd = complete - keep
                            if (emitEnd > position) writeOut(data, position, emitEnd - position)
                            position = if (final) size else emitEnd
                            break
                        }
                    }
                }
            }
            // Keep the unconsumed tail (a possibly split marker) for the next chunk.
            val remaining = size - position
            if (remaining > 0) {
                if (pending.size < remaining) pending = ByteArray(remaining)
                System.arraycopy(data, position, pending, 0, remaining)
            }
            pendingLen = remaining
        }

        private fun ensureOut(needed: Int) {
            if (out.size - outLen < needed) {
                out = ByteArray(maxOf(out.size * 2, outLen + needed))
            }
        }

        private fun writeOut(data: ByteArray, from: Int, count: Int) {
            ensureOut(count)
            System.arraycopy(data, from, out, outLen, count)
            outLen += count
        }

        private fun tailPosition(size: Int, position: Int, closeSize: Int): Int {
            val complete = size - size % unitSize
            val keep = minOf(closeSize - unitSize, (complete - position).coerceAtLeast(0))
            return complete - keep
        }

        /**
         * First occurrence of [pattern] at or after [from], stepping by code unit. The scan is a
         * tight loop on the pattern's first byte; the remaining bytes are compared only at
         * candidates, which keeps multi-MiB comments and comment-free documents cheap to stream.
         */
        private fun indexOfMarker(data: ByteArray, from: Int, size: Int, pattern: ByteArray): Int {
            val lead = pattern[0]
            var offset = from
            val last = size - pattern.size
            while (offset <= last) {
                if (data[offset] == lead && matches(data, offset, pattern)) return offset
                offset += unitSize
            }
            return -1
        }

        /** Byte index, within a code unit, of the ASCII character (little-endian/1-byte: first; big-endian: last). */
        private val charIndex = if (unitSize > 1 && !littleEndian) unitSize - 1 else 0
        private val lessByte = '<'.code.toByte()
        private val bangByte = '!'.code.toByte()
        private val questionByte = '?'.code.toByte()

        /** Offset of the first unit-aligned `<` followed by `!` or `?` that fits in [size]; or -1. */
        private fun indexOfDeclaration(data: ByteArray, from: Int, size: Int): Int {
            var offset = from
            val last = size - 2 * unitSize
            val c = charIndex
            val n = unitSize + c
            while (offset <= last) {
                if (data[offset + c] == lessByte) {
                    val next = data[offset + n]
                    if (next == bangByte || next == questionByte) return offset
                }
                offset += unitSize
            }
            scanLimit = offset
            return -1
        }

        /** First unit-aligned offset that [indexOfDeclaration] could not inspect for lack of look-ahead. */
        private var scanLimit = 0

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

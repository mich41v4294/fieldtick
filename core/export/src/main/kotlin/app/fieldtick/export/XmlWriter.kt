package app.fieldtick.export

import java.io.Writer

/**
 * Minimal streaming, pretty-printing XML writer with correct escaping. Intentionally tiny:
 * no namespaces bookkeeping (callers write `xmlns` attributes themselves), no validation of names.
 *
 * Guarantees:
 * - text and attribute values are escaped (`&`, `<`, `>`, and `"`/`'` in attributes; `\t\n\r` in
 *   attributes become character references so they survive attribute-value normalisation);
 * - characters that are illegal in XML 1.0 (C0 controls other than TAB/LF/CR, lone surrogates,
 *   U+FFFE/U+FFFF) are dropped everywhere, **including inside CDATA**;
 * - CDATA sections containing `]]>` are split so the document stays well-formed;
 * - lines end with `\n` regardless of platform.
 */
class XmlWriter(
    private val out: Writer,
    private val indentUnit: String = "  ",
) {
    private val stack = ArrayDeque<String>()
    /** True while the current element's start tag is still open (`<a` without `>` yet). */
    private var startTagOpen = false
    /** True if the current open element has received child elements (so its end tag goes on its own line). */
    private val hasChildren = ArrayDeque<Boolean>()

    /** Writes the XML declaration. */
    fun declaration(encoding: String = "utf-8"): XmlWriter = apply {
        out.write("<?xml version=\"1.0\" encoding=\"$encoding\"?>\n")
    }

    /** Opens an element. [attrs] values are escaped; `null` values are skipped. */
    fun start(name: String, vararg attrs: Pair<String, String?>): XmlWriter = apply {
        closeStartTagForChild()
        if (stack.isNotEmpty()) out.write("\n")
        indent(stack.size)
        out.write("<")
        out.write(name)
        writeAttrs(attrs)
        stack.addLast(name)
        hasChildren.addLast(false)
        startTagOpen = true
    }

    /** Closes the innermost element (self-closing if it is empty). */
    fun end(): XmlWriter = apply {
        val name = stack.removeLast()
        val children = hasChildren.removeLast()
        if (startTagOpen) {
            out.write(" />")
            startTagOpen = false
        } else {
            if (children) {
                out.write("\n")
                indent(stack.size)
            }
            out.write("</")
            out.write(name)
            out.write(">")
        }
        if (stack.isEmpty()) out.write("\n")
    }

    /** Writes escaped character data into the current element. */
    fun text(value: String): XmlWriter = apply {
        closeStartTag()
        out.write(escapeText(value))
    }

    /** Writes a CDATA section into the current element (splitting `]]>` safely). */
    fun cdata(value: String): XmlWriter = apply {
        closeStartTag()
        out.write(cdataSection(value))
    }

    /** `<name attrs>escaped text</name>` on one line. */
    fun leaf(name: String, value: String, vararg attrs: Pair<String, String?>): XmlWriter = apply {
        start(name, *attrs)
        text(value)
        end()
    }

    /** `<name><![CDATA[value]]></name>` on one line. */
    fun leafCdata(name: String, value: String): XmlWriter = apply {
        start(name)
        cdata(value)
        end()
    }

    /** `<name />` (or with attributes). */
    fun empty(name: String, vararg attrs: Pair<String, String?>): XmlWriter = apply {
        start(name, *attrs)
        end()
    }

    /** Writes a comment; `--` sequences are broken up so the comment stays well-formed. */
    fun comment(value: String): XmlWriter = apply {
        closeStartTagForChild()
        if (stack.isNotEmpty()) out.write("\n")
        indent(stack.size)
        var body = stripInvalidXmlChars(value)
        while (body.contains("--")) body = body.replace("--", "- -")
        if (body.endsWith("-")) body += " "
        out.write("<!--")
        out.write(body)
        out.write("-->")
        if (stack.isEmpty()) out.write("\n")
    }

    /** Number of currently open elements. */
    val depth: Int get() = stack.size

    /** Closes every open element. */
    fun endAll(): XmlWriter = apply { while (stack.isNotEmpty()) end() }

    fun flush() = out.flush()

    private fun writeAttrs(attrs: Array<out Pair<String, String?>>) {
        for ((k, v) in attrs) {
            if (v == null) continue
            out.write(" ")
            out.write(k)
            out.write("=\"")
            out.write(escapeAttr(v))
            out.write("\"")
        }
    }

    private fun closeStartTag() {
        if (startTagOpen) {
            out.write(">")
            startTagOpen = false
        }
    }

    private fun closeStartTagForChild() {
        closeStartTag()
        if (hasChildren.isNotEmpty()) {
            hasChildren.removeLast()
            hasChildren.addLast(true)
        }
    }

    private fun indent(level: Int) {
        repeat(level) { out.write(indentUnit) }
    }

    companion object {
        /** True if [cp] is a character allowed by the XML 1.0 `Char` production. */
        fun isValidXmlCodePoint(cp: Int): Boolean =
            cp == 0x9 || cp == 0xA || cp == 0xD ||
                cp in 0x20..0xD7FF || cp in 0xE000..0xFFFD || cp in 0x10000..0x10FFFF

        /** Removes characters that may not appear in an XML 1.0 document (including lone surrogates). */
        fun stripInvalidXmlChars(s: String): String {
            var i = 0
            var clean = true
            while (i < s.length) {
                val cp = s.codePointAt(i)
                // An unpaired surrogate comes back from codePointAt as itself (D800..DFFF), which is invalid.
                if (!isValidXmlCodePoint(cp)) {
                    clean = false
                    break
                }
                i += Character.charCount(cp)
            }
            if (clean) return s
            val sb = StringBuilder(s.length)
            i = 0
            while (i < s.length) {
                val cp = s.codePointAt(i)
                if (isValidXmlCodePoint(cp)) sb.appendCodePoint(cp)
                i += Character.charCount(cp)
            }
            return sb.toString()
        }

        /** Escapes character data. `>` is escaped too so `]]>` can never appear in text. */
        fun escapeText(s: String): String {
            val v = stripInvalidXmlChars(s)
            val sb = StringBuilder(v.length + 16)
            for (c in v) when (c) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '\r' -> sb.append("&#13;") // a raw CR would be normalised to LF by parsers
                else -> sb.append(c)
            }
            return sb.toString()
        }

        /** Escapes an attribute value (for use inside double quotes). */
        fun escapeAttr(s: String): String {
            val v = stripInvalidXmlChars(s)
            val sb = StringBuilder(v.length + 16)
            for (c in v) when (c) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '"' -> sb.append("&quot;")
                '\'' -> sb.append("&apos;")
                '\t' -> sb.append("&#9;")
                '\n' -> sb.append("&#10;")
                '\r' -> sb.append("&#13;")
                else -> sb.append(c)
            }
            return sb.toString()
        }

        /**
         * Returns a CDATA section for [s]. `]]>` is split into `]]]]><![CDATA[>` and invalid
         * characters are dropped. Note CR inside CDATA is normalised to LF by any parser.
         */
        fun cdataSection(s: String): String {
            val v = stripInvalidXmlChars(s)
            return "<![CDATA[" + v.replace("]]>", "]]]]><![CDATA[>") + "]]>"
        }
    }
}

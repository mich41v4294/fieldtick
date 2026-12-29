package app.fieldtick.export

/**
 * Reads the HTML that OsmAnd (and many converters) put in a GPX `<desc>` - `<b>key:</b> value<br/>` pairs,
 * `<a href="…">Photo</a>` links, tables of two cells - into fields, links and plain text. It never renders or runs
 * anything: tags are recognised by a single forward scan, `<script>`/`<style>` bodies and comments are dropped, every
 * other tag is stripped, entities are decoded once. Work and output are bounded ([MAX_INPUT] characters are read at
 * most, each `<` costs a bounded look-ahead) so a broken or hostile description cannot stall an import.
 *
 * A description without any recognised tag is plain text and is kept as written (line breaks included).
 */
internal object DescriptionHtml {
    const val MAX_INPUT = 64_000
    private const val MAX_TAG = 4_096

    private val TAGS = setOf(
        "a", "b", "strong", "i", "em", "u", "s", "small", "big", "sub", "sup", "span", "font", "br", "p", "div", "img",
        "table", "tbody", "thead", "tfoot", "tr", "td", "th", "ul", "ol", "li", "dl", "dt", "dd", "h1", "h2", "h3", "h4",
        "h5", "h6", "hr", "pre", "code", "blockquote", "center", "html", "body", "head", "title", "meta", "script",
        "style", "caption", "section", "article", "header", "footer", "nobr", "wbr", "abbr", "cite", "q", "mark",
    )
    private val BREAKS = setOf(
        "br", "p", "div", "li", "tr", "table", "ul", "ol", "dl", "dt", "dd", "h1", "h2", "h3", "h4", "h5", "h6", "hr",
        "pre", "blockquote", "center", "caption", "section", "article", "header", "footer", "body", "html", "tbody", "thead", "tfoot",
    )
    private val BOLD = setOf("b", "strong")
    private val SKIP_CONTENT = setOf("script", "style", "head", "title")

    /** True when [s] contains at least one recognised HTML tag, comment or CDATA section. */
    fun looksLikeHtml(s: String): Boolean {
        val n = minOf(s.length, MAX_INPUT)
        var i = s.indexOf('<')
        while (i in 0 until n - 1) {
            val c = s[i + 1]
            if (c == '!' && (s.startsWith("<!--", i) || s.startsWith("<![CDATA[", i))) return true
            var j = if (c == '/') i + 2 else i + 1
            val start = j
            while (j < n && j - start < 12 && s[j].isLetterOrDigit()) j++
            if (j > start && j < n && (s[j] == '>' || s[j] == '/' || s[j].isWhitespace())) {
                if (s.substring(start, j).lowercase() in TAGS) return true
            }
            i = s.indexOf('<', i + 1)
        }
        return false
    }

    fun parseInto(desc: String, acc: PointRecord.Accumulator) {
        val s = if (desc.length > MAX_INPUT) desc.substring(0, MAX_INPUT) else desc
        if (!looksLikeHtml(s)) {
            // Plain text stays as written (only control characters and surrounding blanks go).
            for (line in PointText.cleanLines(s, PointRecord.MAX_TEXT_CHARS).split('\n')) acc.line(line)
            return
        }
        Scanner(s, acc).run()
    }

    /** One line of output being built: its text, where a leading bold run ends, table cells and the links in it. */
    private class Line {
        val text = StringBuilder()
        /** [text] without anchor text, to tell "key: <a>Photo</a>" (links only) from a value with words. */
        val plain = StringBuilder()
        var boldStartsLine = false
        var boldEnd = -1
        var boldEndPlain = -1
        var cells = 0
        val links = ArrayList<PointLink>()
        fun clear() {
            text.setLength(0); plain.setLength(0); boldStartsLine = false; boldEnd = -1; boldEndPlain = -1; cells = 0; links.clear()
        }
    }

    private class Scanner(private val s: String, private val acc: PointRecord.Accumulator) {
        private val n = s.length
        private val line = Line()
        private var bold = 0
        private var anchorUrl: String? = null
        private var anchorStart = -1
        private var anchorText = StringBuilder()
        private var pendingSpace = false
        /** Next '>' at or after the current position (-1 = none left): keeps the tag look-ahead linear overall. */
        private var nextGt = -2

        fun run() {
            var i = 0
            while (i < n) {
                val c = s[i]
                if (c == '<') {
                    val next = tag(i)
                    if (next > i) { i = next; continue }
                    text("<")
                    i++
                } else if (c == '&') {
                    i = entity(i)
                } else {
                    var j = i
                    while (j < n && s[j] != '<' && s[j] != '&') j++
                    text(s, i, j)
                    i = j
                }
            }
            closeAnchor()
            endLine()
        }

        private fun gtAfter(i: Int): Int {
            if (nextGt == -1) return -1
            if (nextGt < i) nextGt = s.indexOf('>', i)
            return nextGt
        }

        /** Handles the markup at [i] (a '<'); returns the index after it, or [i] when it is not markup (a literal '<'). */
        private fun tag(i: Int): Int {
            if (i + 1 >= n) return i
            if (s.startsWith("<!--", i)) {
                val end = s.indexOf("-->", i + 4)
                return if (end < 0) n else end + 3
            }
            if (s.startsWith("<![CDATA[", i)) {
                val end = s.indexOf("]]>", i + 9)
                val stop = if (end < 0) n else end
                text(s, i + 9, stop)
                return if (end < 0) n else end + 3
            }
            val c = s[i + 1]
            if (c == '!' || c == '?') {
                val gt = gtAfter(i)
                return if (gt < 0) n else gt + 1
            }
            val closing = c == '/'
            var j = if (closing) i + 2 else i + 1
            val nameStart = j
            while (j < n && j - nameStart < 16 && (s[j].isLetterOrDigit())) j++
            if (j == nameStart || !s[nameStart].isLetter()) return i
            val name = s.substring(nameStart, j).lowercase()
            var gt = gtAfter(j)
            if (gt < 0 || gt - i > MAX_TAG) return i
            // A '>' inside a quoted attribute value does not end the tag.
            var guard = 0
            while (guard++ < 8 && quotesOpen(j, gt)) {
                val more = s.indexOf('>', gt + 1)
                if (more < 0 || more - i > MAX_TAG) break
                gt = more
            }
            if (name !in TAGS) return gt + 1
            // Attributes are only read for <a>, <img> and the skip check (most tags are a bare <b>, </b> or <br/>).
            val attrs = if (closing || gt - j <= 1) "" else s.substring(j, gt)
            if (closing) closeTag(name) else openTag(name, attrs)
            if (!closing && name in SKIP_CONTENT && !(gt > j && s[gt - 1] == '/')) {
                val end = indexOfIgnoreCase("</$name", gt + 1)
                if (end < 0) return n
                val endGt = s.indexOf('>', end)
                return if (endGt < 0) n else endGt + 1
            }
            return gt + 1
        }

        private fun quotesOpen(from: Int, to: Int): Boolean {
            var q = 0.toChar()
            for (k in from until to) {
                val ch = s[k]
                if (q == 0.toChar()) { if (ch == '"' || ch == '\'') q = ch } else if (ch == q) q = 0.toChar()
            }
            return q != 0.toChar()
        }

        private fun indexOfIgnoreCase(needle: String, from: Int): Int {
            var k = from
            while (true) {
                k = s.indexOf('<', k)
                if (k < 0) return -1
                if (s.regionMatches(k, needle, 0, needle.length, ignoreCase = true)) return k
                k++
            }
        }

        private fun openTag(name: String, attrs: String) {
            when (name) {
                "a" -> {
                    closeAnchor()
                    anchorUrl = attr(attrs, "href")?.let(PointLinks::safeUrl)
                    anchorStart = line.text.length
                    anchorText.setLength(0)
                }
                "img" -> {
                    val src = attr(attrs, "src")?.let(PointLinks::safeUrl)
                    if (src != null) {
                        val alt = PointText.clean(attr(attrs, "alt") ?: attr(attrs, "title") ?: "", PointRecord.MAX_LABEL_CHARS)
                        line.links += PointLink(src, alt, true)
                    }
                }
                "td", "th" -> {
                    if (line.cells > 0) { line.text.append(CELL); line.plain.append(CELL); pendingSpace = false }
                    line.cells++
                }
                in BOLD -> {
                    if (bold == 0 && line.text.isBlank() && line.boldEnd < 0) line.boldStartsLine = true
                    bold++
                }
                else -> if (name in BREAKS) {
                    if (name == "tr" || name == "table" || line.cells == 0) { closeAnchor(); endLine() }
                }
            }
        }

        private fun closeTag(name: String) {
            when (name) {
                "a" -> closeAnchor()
                in BOLD -> if (bold > 0) {
                    bold--
                    if (bold == 0 && line.boldStartsLine && line.boldEnd < 0) {
                        line.boldEnd = line.text.length
                        line.boldEndPlain = line.plain.length
                    }
                }
                "td", "th" -> {}
                else -> if (name in BREAKS && name != "br") {
                    if (name == "tr" || name == "table" || line.cells == 0) { closeAnchor(); endLine() }
                }
            }
        }

        private fun closeAnchor() {
            val url = anchorUrl
            if (anchorStart >= 0 && url != null) {
                val label = PointText.clean(anchorText.toString(), PointRecord.MAX_LABEL_CHARS)
                line.links += PointLink(url, label, PointLinks.looksLikeImage(url, label))
            }
            anchorUrl = null
            anchorStart = -1
            anchorText.setLength(0)
        }

        private fun text(t: String) = text(t, 0, t.length)

        private fun text(src: String, from: Int, to: Int) {
            for (k in from until to) {
                val ch = src[k]
                if (ch.isWhitespace() || ch == '\u00a0') { pendingSpace = true; continue }
                if (ch < ' ' || ch in '\u007f'..'\u009f' || ch == '\ufeff' || ch in '\u202a'..'\u202e' || ch in '\u2066'..'\u2069') continue
                if (line.text.length > PointRecord.MAX_VALUE_CHARS * 2) { pendingSpace = false; continue }
                if (pendingSpace && line.text.isNotEmpty()) {
                    line.text.append(' ')
                    if (anchorStart < 0) line.plain.append(' ')
                    if (anchorStart >= 0 && anchorText.isNotEmpty()) anchorText.append(' ')
                }
                pendingSpace = false
                line.text.append(ch)
                if (anchorStart >= 0) { if (anchorText.length < PointRecord.MAX_LABEL_CHARS * 2) anchorText.append(ch) } else line.plain.append(ch)
            }
        }

        private fun entity(i: Int): Int {
            var j = i + 1
            while (j < n && j - i <= 12 && (s[j].isLetterOrDigit() || s[j] == '#')) j++
            val decoded = if (j < n && s[j] == ';' && j > i + 1) HtmlEntities.decode(s.substring(i + 1, j)) else null
            if (decoded == null) { text("&"); return i + 1 }
            text(decoded)
            return j + 1
        }

        private fun endLine() {
            pendingSpace = false
            val links = line.links
            if (line.cells >= 2) {
                val cells = line.text.split(CELL).map { it.trim() }
                if (cells.size == 2 && cells[0].isNotEmpty()) {
                    val key = cells[0].trimEnd(':').trim()
                    val plainCells = line.plain.split(CELL)
                    val valuePlain = plainCells.getOrNull(1)?.trim().orEmpty()
                    if (valuePlain.isEmpty() && links.isNotEmpty()) addLinks(links, key)
                    else { acc.field(key, cells[1]); addLinks(links, key) }
                } else {
                    acc.line(cells.filter { it.isNotEmpty() }.joinToString(" · "))
                    addLinks(links, "")
                }
                line.clear()
                return
            }
            val text = line.text.toString()
            if (line.boldEnd >= 0) {
                var key = text.substring(0, line.boldEnd).trim()
                var rest = text.substring(line.boldEnd).trim()
                var restPlain = line.plain.substring(line.boldEndPlain.coerceIn(0, line.plain.length)).trim()
                val keyed = when {
                    key.endsWith(":") -> { key = key.dropLast(1).trim(); true }
                    rest.startsWith(":") -> { rest = rest.drop(1).trim(); restPlain = restPlain.removePrefix(":").trim(); true }
                    else -> false
                }
                if (keyed && key.isNotEmpty()) {
                    if (restPlain.isEmpty() && links.isNotEmpty()) addLinks(links, key)
                    else {
                        if (rest.isNotEmpty()) acc.field(key, rest)
                        addLinks(links, key)
                    }
                    line.clear()
                    return
                }
            }
            acc.line(text)
            addLinks(links, "")
            line.clear()
        }

        private fun addLinks(links: List<PointLink>, key: String) {
            for (l in links) {
                val label = l.label.ifEmpty { key }
                acc.link(l.url, label, l.image || PointLinks.looksLikeImage(l.url, label))
            }
        }

        private fun attr(attrs: String, name: String): String? {
            var k = 0
            val len = attrs.length
            while (k < len) {
                while (k < len && (attrs[k].isWhitespace() || attrs[k] == '/')) k++
                val ns = k
                while (k < len && !attrs[k].isWhitespace() && attrs[k] != '=' && attrs[k] != '/') k++
                val an = attrs.substring(ns, k)
                while (k < len && attrs[k].isWhitespace()) k++
                var value: String? = null
                if (k < len && attrs[k] == '=') {
                    k++
                    while (k < len && attrs[k].isWhitespace()) k++
                    if (k < len && (attrs[k] == '"' || attrs[k] == '\'')) {
                        val q = attrs[k]
                        val end = attrs.indexOf(q, k + 1).let { if (it < 0) len else it }
                        value = attrs.substring(k + 1, end)
                        k = end + 1
                    } else {
                        val vs = k
                        while (k < len && !attrs[k].isWhitespace()) k++
                        value = attrs.substring(vs, k)
                    }
                }
                if (an.equals(name, ignoreCase = true)) return value?.let(HtmlEntities::decodeAll)
                if (an.isEmpty()) k++
            }
            return null
        }
    }

    private const val CELL = '\u001f'
}

/** HTML character references: numeric ones and the named ones that occur in real descriptions. */
object HtmlEntities {
    private val NAMED = mapOf(
        "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to "\u00a0",
        "ndash" to "–", "mdash" to "—", "hellip" to "…", "laquo" to "«", "raquo" to "»", "lsquo" to "‘", "rsquo" to "’",
        "ldquo" to "“", "rdquo" to "”", "bdquo" to "„", "sbquo" to "‚", "deg" to "°", "plusmn" to "±", "times" to "×",
        "divide" to "÷", "micro" to "µ", "middot" to "·", "bull" to "•", "copy" to "©", "reg" to "®", "trade" to "™",
        "euro" to "€", "pound" to "£", "yen" to "¥", "cent" to "¢", "sect" to "§", "para" to "¶", "shy" to "",
        "frac12" to "½", "frac14" to "¼", "frac34" to "¾", "sup2" to "²", "sup3" to "³", "prime" to "′", "Prime" to "″",
        "minus" to "−", "ensp" to " ", "emsp" to " ", "thinsp" to " ", "zwnj" to "", "zwj" to "", "lrm" to "", "rlm" to "",
        "iexcl" to "¡", "iquest" to "¿", "ordm" to "º", "ordf" to "ª", "auml" to "ä", "ouml" to "ö", "uuml" to "ü",
        "Auml" to "Ä", "Ouml" to "Ö", "Uuml" to "Ü", "szlig" to "ß", "eacute" to "é", "aacute" to "á", "iacute" to "í",
        "oacute" to "ó", "uacute" to "ú", "yacute" to "ý", "Eacute" to "É", "Aacute" to "Á", "egrave" to "è",
        "agrave" to "à", "ccedil" to "ç", "ntilde" to "ñ", "scaron" to "š", "Scaron" to "Š", "zcaron" to "ž", "Zcaron" to "Ž",
    )

    /** Decodes the body of one reference ("amp", "#39", "#x27"); null when it is not one. */
    fun decode(body: String): String? {
        if (body.startsWith("#")) {
            val cp = if (body.length > 1 && (body[1] == 'x' || body[1] == 'X')) body.substring(2).toIntOrNull(16) else body.substring(1).toIntOrNull()
            cp ?: return null
            if (cp <= 0 || cp > 0x10FFFF || cp in 0xD800..0xDFFF) return "\uFFFD"
            if (cp < 0x20 && cp != 0x09 && cp != 0x0A) return " "
            return String(Character.toChars(cp))
        }
        return NAMED[body]
    }

    /** Decodes every reference in an attribute value (so `&amp;` in an href becomes `&`). */
    fun decodeAll(s: String): String {
        if ('&' !in s) return s
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '&') {
                var j = i + 1
                while (j < s.length && j - i <= 12 && (s[j].isLetterOrDigit() || s[j] == '#')) j++
                val d = if (j < s.length && s[j] == ';' && j > i + 1) decode(s.substring(i + 1, j)) else null
                if (d != null) { sb.append(d); i = j + 1; continue }
            }
            sb.append(c)
            i++
        }
        return sb.toString()
    }
}

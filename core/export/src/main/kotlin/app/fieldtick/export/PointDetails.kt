package app.fieldtick.export

import app.fieldtick.model.CustomMapLink

/** One labelled value of an imported point, label exactly as the file gives it. */
data class PointField(val label: String, val value: String)

/**
 * A web address an imported point links to (only http/https ever get here, see [PointLinks.safeUrl]). [image] is true
 * when the file presents it as a picture: an `<img>`, a link labelled as a photo, a GPX link of an image type, or a
 * photo list field such as GDAL's `obr`.
 */
data class PointLink(val url: String, val label: String = "", val image: Boolean = false) {
    val host: String get() = PointLinks.host(url)
    val https: Boolean get() = url.startsWith("https://")
}

/**
 * The parsed, display-ready content of one waypoint. Built by [PointRecord.details] for both small (in-memory) layers
 * and big (indexed) layers, so a point reads the same either way.
 */
data class PointDetails(
    /** Name to show; "" when the point has nothing name-like (the UI then shows its coordinates). */
    val title: String,
    val fields: List<PointField> = emptyList(),
    /** Free text that is not a key/value pair (a plain-text description, a comment), lines separated by '\n'. */
    val text: String = "",
    val links: List<PointLink> = emptyList(),
) {
    /** Pictures the gallery may load: https only (the app allows no cleartext traffic). */
    val photos: List<PointLink> get() = links.filter { it.image && it.https }
    /** Everything else, including an http picture: opened in the browser. */
    val otherLinks: List<PointLink> get() = links.filter { !(it.image && it.https) }

    companion object {
        val EMPTY = PointDetails("")
    }
}

/**
 * The bounded, storable form of a point's details: what the layer index keeps per waypoint and what [details] turns
 * into a [PointDetails]. [name] is the point's `<name>` or, when that is missing, a name-like field of its description
 * or extensions (so the index can search it); [type] is the GPX `<type>`, used only as a fallback title.
 */
data class PointRecord(
    val name: String,
    val type: String = "",
    val text: String = "",
    val fields: List<PointField> = emptyList(),
    val links: List<PointLink> = emptyList(),
) {
    val isEmpty: Boolean get() = name.isEmpty() && type.isEmpty() && text.isEmpty() && fields.isEmpty() && links.isEmpty()

    fun details(): PointDetails {
        val title = name.ifBlank { PointNames.kindOf(type, fields) }
        return PointDetails(title, fields, text, links)
    }

    companion object {
        const val MAX_FIELDS = 300
        const val MAX_LINKS = 120
        const val MAX_LABEL_CHARS = 120
        const val MAX_VALUE_CHARS = 2_000
        const val MAX_TEXT_CHARS = 6_000
        const val MAX_NAME_CHARS = 200

        /**
         * Parses everything a GPX waypoint says about itself: `<name>`, the description (OsmAnd-style HTML with
         * `<b>key:</b> value<br/>` pairs and `<a href>` photo links, or plain text), `<cmt>`, `<type>`, `<link>`s and
         * simple extension values (GDAL/OGR `ogr:*` fields; OsmAnd styling such as `osmand:icon` is not data and is
         * left out). Work is bounded by the size caps, whatever the input.
         */
        fun of(
            name: String,
            description: String = "",
            comment: String = "",
            type: String = "",
            links: List<CustomMapLink> = emptyList(),
            extensions: Map<String, String> = emptyMap(),
        ): PointRecord {
            val acc = Accumulator()
            val desc = description.trim()
            val cmt = comment.trim()
            if (desc.isNotEmpty()) DescriptionHtml.parseInto(desc, acc)
            if (cmt.isNotEmpty() && cmt != desc) DescriptionHtml.parseInto(cmt, acc)
            for (l in links) {
                val url = PointLinks.safeUrl(l.href) ?: continue
                val label = PointText.clean(l.text, MAX_LABEL_CHARS)
                acc.link(url, label, PointLinks.looksLikeImage(url, label, l.type))
            }
            ExtensionFields.addTo(extensions, acc)
            val ownName = PointText.clean(name, MAX_NAME_CHARS)
            val resolved = ownName.ifEmpty { PointNames.nameOf(acc.fields) }
            return PointRecord(
                name = resolved,
                type = PointText.clean(type, MAX_NAME_CHARS),
                text = acc.text(),
                fields = acc.fields,
                links = acc.links,
            )
        }
    }

    /** Collects fields, text and links under the caps of [PointRecord]. */
    internal class Accumulator {
        val fields = ArrayList<PointField>()
        val links = ArrayList<PointLink>()
        private val seen = HashSet<String>()
        private val text = StringBuilder()

        /**
         * Adds a field. When [otherSource] is given (an extension value) the same label with the same value is not
         * repeated, and the same label with a different value is shown under [otherSource] (for example `osmand:bis_id`)
         * so the two can be told apart.
         */
        fun field(label: String, value: String, otherSource: String? = null) {
            if (fields.size >= MAX_FIELDS) return
            var l = PointText.clean(label, MAX_LABEL_CHARS)
            val v = PointNumbers.display(PointText.clean(value, MAX_VALUE_CHARS))
            if (l.isEmpty() || v.isEmpty()) return
            if (otherSource != null && fields.any { it.label == l }) {
                if (fields.any { it.label == l && it.value == v }) return
                l = PointText.clean(otherSource, MAX_LABEL_CHARS)
                if (fields.any { it.label == l && it.value == v }) return
            }
            fields += PointField(l, v)
        }

        fun link(url: String, label: String, image: Boolean) {
            if (links.size >= MAX_LINKS || !seen.add(url)) return
            links += PointLink(url, label, image)
        }

        fun line(s: String) {
            val v = s.trim()
            if (v.isEmpty() || text.length >= MAX_TEXT_CHARS) return
            if (text.isNotEmpty()) text.append('\n')
            text.append(v, 0, minOf(v.length, MAX_TEXT_CHARS - text.length + 1).coerceAtMost(v.length))
        }

        fun text(): String = text.toString().take(MAX_TEXT_CHARS).trim()
    }
}

/** Title choice for points without a `<name>`. */
internal object PointNames {
    // A field holding the point's own name, best first. Deliberately not "anything ending in name": USGS layers carry
    // `topo_name` (the map sheet), which is not the name of the feature.
    private val EXACT = listOf(
        "name", "title", "nazev", "název", "nazov", "názov", "naziv", "nazwa", "bezeichnung", "nom", "nombre", "nome",
        "navn", "namn", "nimi", "név", "ime", "denumire",
    )
    private val PREFIXES = listOf("nazev_", "název_", "nazov_", "názov_", "naziv_", "nazwa_", "name_", "name:")
    private val SPECIFIC = listOf("ftr_name", "feature_name", "site_name", "mine_name", "deposit_name", "dep_name", "prospect_name")

    // What kind of thing it is: a better title than bare coordinates (for example `ftr_type` "Adit", `druh_objektu` "Štola").
    private val KIND = listOf("type", "ftr_type", "feature_type", "typ", "druh", "druh_dila", "kind", "dep_type", "site_type")

    private fun key(label: String): String = label.trim().trimEnd(':').trim().lowercase().replace(' ', '_')

    fun nameOf(fields: List<PointField>): String {
        if (fields.isEmpty()) return ""
        val keys = fields.map { key(it.label) }
        fun pick(i: Int) = fields[i].value.take(PointRecord.MAX_NAME_CHARS)
        for (want in EXACT) keys.indexOf(want).takeIf { it >= 0 }?.let { return pick(it) }
        for (p in PREFIXES) keys.indexOfFirst { it.startsWith(p) }.takeIf { it >= 0 }?.let { return pick(it) }
        for (want in SPECIFIC) keys.indexOf(want).takeIf { it >= 0 }?.let { return pick(it) }
        return ""
    }

    fun kindOf(type: String, fields: List<PointField>): String {
        // "Area 0042" is OsmAnd's grouping of the points of one area (see GpxAreas), not something to call the point.
        if (type.isNotBlank() && !GpxAreas.isAreaMarker(type)) return type
        if (fields.isEmpty()) return ""
        val keys = fields.map { key(it.label) }
        fun pick(i: Int) = fields[i].value.take(PointRecord.MAX_NAME_CHARS)
        for (want in KIND) keys.indexOf(want).takeIf { it >= 0 }?.let { return pick(it) }
        keys.indexOfFirst { it.startsWith("druh_") }.takeIf { it >= 0 }?.let { return pick(it) }
        return ""
    }
}

/** Display form of plain decimal numbers: `489.00000000` -> `489`, `2.50000` -> `2.5`; anything else unchanged. */
internal object PointNumbers {
    /**
     * Only a value that is purely a decimal number with a fraction part (optional sign, no leading zeros) is touched, so
     * identifiers such as `0214`, codes, dates (`1. 8. 1954`), versions (`1.2.3`) and text stay exactly as written.
     */
    fun display(v: String): String {
        val n = v.length
        if (n < 3 || n > 40) return v
        var i = 0
        if (v[0] == '+' || v[0] == '-') i++
        val intStart = i
        while (i < n && v[i] in '0'..'9') i++
        val intLen = i - intStart
        if (intLen == 0 || i >= n || v[i] != '.') return v
        if (intLen > 1 && v[intStart] == '0') return v
        val dot = i
        i++
        if (i >= n) return v
        while (i < n && v[i] in '0'..'9') i++
        if (i != n) return v
        var end = n
        while (end > dot + 1 && v[end - 1] == '0') end--
        if (end == dot + 1) end = dot
        val out = v.substring(0, end)
        return if (out == "-0" || out == "+0") "0" else out
    }
}

/** Text clean-up shared by the parsers: control characters out, runs of white space collapsed, length capped. */
internal object PointText {
    fun clean(s: String, max: Int): String {
        if (s.isEmpty()) return ""
        if (s.length <= max && isClean(s)) return s
        val sb = StringBuilder(minOf(s.length, max + 1))
        var space = false
        for (c in s) {
            if (sb.length > max) break
            when {
                c == '\u00a0' || c.isWhitespace() -> space = sb.isNotEmpty()
                c < ' ' || c in '\u007f'..'\u009f' || c == '\ufeff' -> {}
                // Bidi overrides could make a value read differently from what it is.
                c in '\u202a'..'\u202e' || c in '\u2066'..'\u2069' -> {}
                else -> {
                    if (space) { sb.append(' '); space = false }
                    sb.append(c)
                }
            }
        }
        if (sb.length > max) {
            var end = max
            if (end > 0 && Character.isHighSurrogate(sb[end - 1])) end--
            sb.setLength(end)
            return sb.toString().trimEnd() + "…"
        }
        return sb.toString()
    }

    /** True when [clean] would return [s] unchanged: no edge or repeated blanks, no control or bidi characters (no copy needed). */
    private fun isClean(s: String): Boolean {
        if (s[0].isWhitespace() || s[s.length - 1].isWhitespace()) return false
        var prevSpace = false
        for (c in s) {
            if (c == ' ') { if (prevSpace) return false; prevSpace = true; continue }
            prevSpace = false
            if (c < ' ' || c in '\u007f'..'\u00a0' || c == '\ufeff' || c in '\u202a'..'\u202e' || c in '\u2066'..'\u2069') return false
            if (c > '\u00a0' && c.isWhitespace()) return false
        }
        return true
    }

    /** Like [clean] but keeps line breaks (for multi-line plain text). */
    fun cleanLines(s: String, max: Int): String =
        s.replace("\r\n", "\n").replace('\r', '\n').split('\n').map { clean(it, max) }.filter { it.isNotEmpty() }.joinToString("\n").take(max)
}

/** Web addresses an imported file may point to. Only http and https are ever accepted. */
object PointLinks {
    private const val MAX_URL = 2_048

    /** [raw] trimmed and checked: an absolute http(s) URL with a plain host and no user info, else null. */
    fun safeUrl(raw: String): String? {
        val s = raw.trim()
        if (s.length < 10 || s.length > MAX_URL) return null
        val schemeEnd = s.indexOf("://")
        if (schemeEnd <= 0) return null
        val scheme = s.substring(0, schemeEnd).lowercase()
        if (scheme != "http" && scheme != "https") return null
        val out = StringBuilder(s.length + 8).append(scheme).append("://")
        for (i in schemeEnd + 3 until s.length) {
            val c = s[i]
            when {
                c == ' ' -> out.append("%20")
                c < ' ' || c == '\u007f' || c.isWhitespace() -> return null
                c == '\\' || c == '"' || c == '<' || c == '>' -> return null
                else -> out.append(c)
            }
        }
        val url = out.toString()
        val authority = authority(url)
        // "https://bank.example@evil.example" would show one host and open another.
        if (authority.isEmpty() || '@' in authority) return null
        val host = hostOf(authority)
        if (host.isEmpty() || !host.all { it.isLetterOrDigit() || it == '.' || it == '-' || it == '[' || it == ']' || it == ':' }) return null
        return url
    }

    /** Host of an accepted URL, lower case ("" when there is none). */
    fun host(url: String): String = hostOf(authority(url)).lowercase()

    private fun authority(url: String): String {
        val start = url.indexOf("://").takeIf { it >= 0 }?.plus(3) ?: return ""
        var end = url.length
        for (i in start until url.length) if (url[i] == '/' || url[i] == '?' || url[i] == '#') { end = i; break }
        return url.substring(start, end)
    }

    private fun hostOf(authority: String): String {
        if (authority.startsWith("[")) return authority.substringBefore(']') + "]"
        return authority.substringBefore(':')
    }

    private val IMAGE_EXT = listOf(".jpg", ".jpeg", ".png", ".webp", ".gif", ".heic", ".heif", ".bmp", ".avif")
    private val IMAGE_WORDS = listOf(
        "photo", "foto", "fotka", "fotografie", "fotografia", "image", "img", "obr", "obrázek", "obrazek", "obrázok", "obrazok",
        "picture", "bild", "zdjęcie", "zdjecie", "kép", "slika", "snímek", "snimek", "snímka",
    )

    /** True when [url] / [label] / [mimeType] say the link is a picture. */
    fun looksLikeImage(url: String, label: String, mimeType: String = ""): Boolean {
        if (mimeType.trim().startsWith("image/", ignoreCase = true)) return true
        val path = url.substringBefore('#').substringBefore('?').lowercase()
        if (IMAGE_EXT.any { path.endsWith(it) }) return true
        val l = label.trim().lowercase()
        if (l.isNotEmpty() && IMAGE_WORDS.any { l == it || l.startsWith("$it ") || l.startsWith("$it:") || l.startsWith("${it}_") || l.startsWith("$it-") }) return true
        // A download script with a photo parameter (for example get.php?id=…&type=photo).
        val q = url.substringAfter('?', "").lowercase()
        return q.contains("foto") || q.contains("photo")
    }
}

/**
 * GPX extension values as fields. GDAL/OGR writes attribute columns as `<ogr:column>`; list columns use its
 * `(count:item,item)` notation, for example `(1:https://…)` or `(0:)` for none. Styling extensions (OsmAnd, Garmin,
 * Locus) are not data.
 */
internal object ExtensionFields {
    // Device/track-recording and styling namespaces: never point data. OsmAnd's own namespace can carry data columns
    // (converters write e.g. `osmand:bis_id`), so only its styling names are hidden there.
    private val STYLE_PREFIXES = setOf("gpxtpx", "gpxx", "wptx1", "trp", "locus", "ctx", "opencpn", "gpxstyle", "gpx_style")
    private val STYLE_NAMES = setOf(
        "color", "colour", "displaycolor", "icon", "background", "width", "line_style", "hidden", "pinned", "show_arrows",
        "show_start_finish", "coloring_type", "color_palette", "opacity", "symbol", "sym", "speed", "heading", "bearing",
        "split_type", "split_interval", "line_3d_visualization_by_type", "line_3d_visualization_wall_color_type",
        "line_3d_visualization_position_type", "vertical_exaggeration_scale", "elevation_meters", "points_groups",
        "shield_waycolor", "profile", "trkpt_idx", "activity",
    )

    fun addTo(extensions: Map<String, String>, acc: PointRecord.Accumulator) {
        if (extensions.isEmpty()) return
        for ((key, raw) in extensions) {
            if (acc.fields.size >= PointRecord.MAX_FIELDS) return
            val prefix = key.substringBefore(':', "")
            val local = key.substringAfter(':')
            if (prefix.lowercase() in STYLE_PREFIXES) continue
            if (prefix != "ogr" && local.lowercase() in STYLE_NAMES) continue
            add(local, raw, acc, key)
        }
    }

    private fun add(label: String, raw: String, acc: PointRecord.Accumulator, source: String) {
        val value = raw.trim()
        if (value.isEmpty()) return
        val items = gdalList(value)
        if (items != null) {
            if (items.isEmpty()) return
            val urls = items.map { PointLinks.safeUrl(it) }
            if (urls.all { it != null }) {
                urls.forEachIndexed { i, u ->
                    val l = if (urls.size == 1) label else "$label ${i + 1}"
                    acc.link(u!!, l, PointLinks.looksLikeImage(u, label))
                }
            } else {
                acc.field(label, items.joinToString(", "), source)
            }
            return
        }
        val url = PointLinks.safeUrl(value)
        if (url != null) {
            acc.link(url, label, PointLinks.looksLikeImage(url, label))
            return
        }
        if (DescriptionHtml.looksLikeHtml(value)) {
            val inner = PointRecord.Accumulator()
            DescriptionHtml.parseInto(value, inner)
            inner.links.forEach { acc.link(it.url, it.label.ifEmpty { label }, it.image) }
            val text = (inner.fields.map { "${it.label}: ${it.value}" } + listOfNotNull(inner.text().takeIf { it.isNotEmpty() })).joinToString("; ")
            if (text.isNotEmpty()) acc.field(label, text, source)
            return
        }
        acc.field(label, value, source)
    }

    /** Items of a GDAL list value `(n:a,b,…)`, empty for `(0:)`, or null when [v] is not one. */
    fun gdalList(v: String): List<String>? {
        if (v.length < 3 || v[0] != '(' || v[v.length - 1] != ')') return null
        var i = 1
        while (i < v.length && v[i].isDigit()) i++
        if (i == 1 || i >= v.length || v[i] != ':' || i > 8) return null
        val n = v.substring(1, i).toInt()
        val inner = v.substring(i + 1, v.length - 1).trim()
        if (n == 0 || inner.isEmpty()) return emptyList()
        if (n == 1) return listOf(inner)
        // URLs may contain commas: when the list holds URLs, split only where a new URL starts.
        val parts = if (inner.startsWith("http", ignoreCase = true)) {
            inner.split(Regex(",(?=\\s*https?://)", RegexOption.IGNORE_CASE))
        } else {
            inner.split(',')
        }
        return parts.map { it.trim() }.filter { it.isNotEmpty() }.take(PointRecord.MAX_LINKS)
    }
}

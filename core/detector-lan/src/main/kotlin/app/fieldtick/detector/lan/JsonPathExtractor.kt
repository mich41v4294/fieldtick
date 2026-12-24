package app.fieldtick.detector.lan

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

/**
 * Lightweight dot/JSONPath extractor over `kotlinx.serialization.json` elements.
 *
 * Supported syntax:
 * - Optional leading `$.` or `$` (e.g. `$.data.cpm` == `data.cpm`)
 * - Dot-separated object properties (`data.sensor.cpm`)
 * - Array indices (`sensors[0].cpm`, `$[1].value`)
 * - Bracketed quoted keys (`data['cpm']`, `data["cpm"]`)
 */
object JsonPathExtractor {
    sealed interface Segment {
        data class Key(val name: String) : Segment
        data class Index(val index: Int) : Segment
    }

    /** Parses [expression] into path segments. Throws [IllegalArgumentException] on invalid syntax. */
    fun parse(expression: String): List<Segment> {
        var s = expression.trim()
        require(s.isNotEmpty()) { "JSON path must not be blank" }
        if (s == "$") return emptyList()
        if (s.startsWith("$.")) {
            s = s.substring(2)
        } else if (s.startsWith("$[")) {
            s = s.substring(1)
        } else if (s.startsWith("$")) {
            throw IllegalArgumentException("Invalid JSONPath root syntax: '$expression'")
        }
        val out = ArrayList<Segment>()
        var i = 0
        while (i < s.length) {
            when (s[i]) {
                '.' -> {
                    require(i > 0 && i < s.lastIndex) { "Unexpected '.' in JSON path '$expression'" }
                    i++
                }
                '[' -> {
                    val close = s.indexOf(']', i + 1)
                    require(close > i + 1) { "Unclosed '[' in JSON path '$expression'" }
                    val inner = s.substring(i + 1, close).trim()
                    if ((inner.startsWith("'") && inner.endsWith("'")) || (inner.startsWith("\"") && inner.endsWith("\""))) {
                        require(inner.length >= 2) { "Empty quoted key in JSON path '$expression'" }
                        out += Segment.Key(inner.substring(1, inner.length - 1))
                    } else {
                        val idx = inner.toIntOrNull()
                            ?: throw IllegalArgumentException("Invalid array index '$inner' in JSON path '$expression'")
                        require(idx >= 0) { "Negative array index $idx in JSON path '$expression'" }
                        out += Segment.Index(idx)
                    }
                    i = close + 1
                }
                else -> {
                    val start = i
                    while (i < s.length && s[i] != '.' && s[i] != '[') i++
                    val key = s.substring(start, i)
                    require(key.isNotEmpty()) { "Empty path segment in JSON path '$expression'" }
                    out += Segment.Key(key)
                }
            }
        }
        require(out.isNotEmpty()) { "JSON path '$expression' resolved to no segments" }
        return out
    }

    /** Returns the [JsonElement] at [path], or null if missing. */
    fun extractElement(root: JsonElement, path: String?): JsonElement? {
        if (path.isNullOrBlank()) return null
        val segments = runCatching { parse(path) }.getOrNull() ?: return null
        var cur: JsonElement = root
        for (seg in segments) {
            cur = when (seg) {
                is Segment.Key -> (cur as? JsonObject)?.get(seg.name) ?: return null
                is Segment.Index -> {
                    val arr = cur as? JsonArray ?: return null
                    if (seg.index !in arr.indices) return null
                    arr[seg.index]
                }
            }
        }
        return cur
    }

    /** Extracts a finite [Double] at [path] (accepts JSON numbers and numeric strings). */
    fun extractDouble(root: JsonElement, path: String?): Double? {
        val prim = extractElement(root, path) as? JsonPrimitive ?: return null
        val v = prim.doubleOrNull ?: prim.contentOrNull?.trim()?.toDoubleOrNull() ?: return null
        return v.takeIf { it.isFinite() }
    }

    /** Extracts a non-blank [String] at [path]. */
    fun extractString(root: JsonElement, path: String?): String? {
        val prim = extractElement(root, path) as? JsonPrimitive ?: return null
        return prim.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
    }

    /** Validates that [path] is syntactically valid (blank/null allowed when optional). */
    fun validateOptional(path: String?, label: String): String? {
        if (path.isNullOrBlank()) return null
        return try {
            parse(path)
            null
        } catch (e: IllegalArgumentException) {
            "Invalid $label path '$path': ${e.message}"
        }
    }
}

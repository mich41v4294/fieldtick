package app.fieldtick.data

/**
 * org.json (Android's and the JVM copy) parses nested values by recursion without a limit, so a few hundred KB of `[` or
 * `{"a":` ends in a StackOverflowError, which no `catch (e: Exception)` sees. Files and messages that other people can hand
 * to the app are checked with this before they reach `JSONObject(...)`.
 */
internal object JsonGuard {
    /** True when [json] nests objects/arrays deeper than [maxDepth] (counted outside string literals). */
    fun exceedsDepth(json: String, maxDepth: Int): Boolean {
        var depth = 0
        var inString = false
        var i = 0
        while (i < json.length) {
            when (json[i]) {
                '\\' -> if (inString) i++
                '"' -> inString = !inString
                '{', '[' -> if (!inString && ++depth > maxDepth) return true
                '}', ']' -> if (!inString) depth--
                else -> Unit
            }
            i++
        }
        return false
    }

    /** Throws [IllegalArgumentException] for a document nested deeper than [maxDepth]. */
    fun requireShallow(json: String, maxDepth: Int) {
        require(!exceedsDepth(json, maxDepth)) { "JSON is nested too deeply" }
    }

    /**
     * `JSONObject(json)` for untrusted text. [exceedsDepth] is only a fast path: org.json is lenient (single-quoted strings and
     * `/* */`, `//`, `#` comments), so a crafted document can hide brackets from the string-aware count. The tokenizer's own
     * StackOverflowError is therefore converted too, to the [IllegalArgumentException] the callers already document.
     * Malformed JSON still throws [org.json.JSONException].
     */
    fun parseObject(json: String, maxDepth: Int): org.json.JSONObject {
        requireShallow(json, maxDepth)
        return try {
            org.json.JSONObject(json)
        } catch (e: StackOverflowError) {
            throw IllegalArgumentException("JSON is nested too deeply")
        }
    }
}

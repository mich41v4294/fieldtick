package app.fieldtick.json

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * The one set of lenient accessors for JSON we do not control (captures, Drive, community APIs, persisted stores): a missing key, a
 * JSON `null` or a value of the wrong shape yields null (or the stated default) and never throws. Names say what is accepted.
 */

private fun JsonObject.primitive(key: String): JsonPrimitive? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }

/** The text of a primitive value (strings as they are, numbers and booleans as written), else null. */
fun JsonObject.str(key: String): String? = primitive(key)?.contentOrNull

/** Any primitive as text, strings unquoted and other primitives as their JSON form; null for a missing key or objects/arrays. */
fun JsonObject.text(key: String): String? = this[key].text()

/** @see text */
fun JsonElement?.text(): String? = (this as? JsonPrimitive)?.let { if (it.isString) it.content else it.toString() }

fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull

/** A whole number written as a JSON number or numeric string, else null. */
fun JsonObject.longOrNull(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull

/** [longOrNull], or [default]. */
fun JsonObject.long(key: String, default: Long = 0L): Long = longOrNull(key) ?: default

/** A strict JSON boolean (`true` / `false`, also as a string), else null. */
fun JsonObject.boolOrNull(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull

/** [boolOrNull], or false. */
fun JsonObject.bool(key: String): Boolean = boolOrNull(key) ?: false

/** The first of [keys] holding a non-blank text (trimmed; the literal `null` does not count). */
fun JsonObject.string(vararg keys: String): String? {
    for (k in keys) {
        val s = primitive(k)?.content?.trim() ?: continue
        if (s.isNotEmpty() && s != "null") return s
    }
    return null
}

/** A finite number from a JSON number or numeric string (surrounding blanks and a decimal comma allowed). */
fun JsonElement.lenientDouble(): Double? {
    val p = this as? JsonPrimitive ?: return null
    if (p is JsonNull) return null
    return p.content.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() }
}

/** The first of [keys] that holds a [lenientDouble]. */
fun JsonObject.double(vararg keys: String): Double? {
    for (k in keys) this[k]?.lenientDouble()?.let { return it }
    return null
}

/** The first of [keys] that holds a whole, non-negative number (`12`, `"12"`, `12.0`), as a Long. */
fun JsonObject.wholeNumber(vararg keys: String): Long? {
    for (k in keys) {
        val d = this[k]?.lenientDouble() ?: continue
        if (d == Math.floor(d) && d >= 0) return d.toLong()
    }
    return null
}

/** A number or numeric string truncated to a Long (`"12.7"` becomes 12), else null. */
fun JsonObject.truncatedLong(key: String): Long? =
    primitive(key)?.content?.let { it.toLongOrNull() ?: it.toDoubleOrNull()?.toLong() }

/** A truthy flag: `1`, `true`, `yes` or `on` (any case, trimmed) is true, any other value false; null for a missing key or JSON null. */
fun JsonObject.flagOrNull(key: String): Boolean? =
    primitive(key)?.content?.trim()?.lowercase()?.let { it == "1" || it == "true" || it == "yes" || it == "on" }

/** [flagOrNull], or false. */
fun JsonObject.flag(key: String): Boolean = flagOrNull(key) ?: false

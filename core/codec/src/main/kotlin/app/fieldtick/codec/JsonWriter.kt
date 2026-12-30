package app.fieldtick.codec

import java.io.Flushable

/**
 * The one hand-written JSON writer (RFC 8259 string escaping through [JsonText]). Two ways to drive it, which can be mixed:
 * the streaming calls ([beginObject], [name], [value], [endObject], ...) and the block builders ([obj], [arr], [field], [item], ...).
 *
 * Pretty output indents by two spaces; a [beginArray] with `compact = true` (and everything inside) is written on one line.
 * Writes to any [Appendable] (a file writer or, through [buffered], a string); non-finite numbers become `null` or `0` as documented per call.
 */
class JsonWriter(
    private val out: Appendable,
    private val pretty: Boolean = true,
    /** Write `\n` after the outermost container closes (file exports). */
    private val endWithNewline: Boolean = false,
) {
    private val first = ArrayDeque<Boolean>()
    private var afterKey = false

    /** Containers opened while this is > 0 are written on one line. */
    private var compactDepth = 0
    private val compactStack = ArrayDeque<Boolean>()

    // ---- streaming ----------------------------------------------------------------------------------

    fun beginObject(): JsonWriter = open('{', false)
    fun endObject(): JsonWriter = close('}')

    /** Opens an array; a [compact] array (and everything inside it) is written on one line. */
    fun beginArray(compact: Boolean = false): JsonWriter = open('[', compact)
    fun endArray(): JsonWriter = close(']')

    fun name(k: String): JsonWriter = apply {
        separator()
        out.append(JsonText.quote(k))
        out.append(if (pretty) ": " else ":")
        afterKey = true
    }

    fun value(v: String?): JsonWriter = raw(if (v == null) "null" else JsonText.quote(v))
    fun value(v: Boolean): JsonWriter = raw(v.toString())
    fun value(v: Long): JsonWriter = raw(v.toString())

    /** Writes [v] with at most [maxDecimals] decimals, or `null` if it is null/NaN/infinite. */
    fun value(v: Double?, maxDecimals: Int): JsonWriter =
        raw(if (v == null || !v.isFinite()) "null" else NumberText.decimal(v, maxDecimals))

    fun nullValue(): JsonWriter = raw("null")

    /** Writes [token], which must already be valid JSON, as a value. */
    fun raw(token: String): JsonWriter = apply {
        separator()
        out.append(token)
    }

    fun flush() { (out as? Flushable)?.flush() }

    // ---- block builders -----------------------------------------------------------------------------

    fun obj(block: JsonWriter.() -> Unit) { beginObject(); block(); endObject() }
    fun arr(block: JsonWriter.() -> Unit) { beginArray(); block(); endArray() }

    fun field(name: String, value: String) { name(name).value(value) }
    fun field(name: String, value: Int) { name(name).value(value.toLong()) }
    fun field(name: String, value: Long) { name(name).value(value) }
    fun field(name: String, value: Boolean) { name(name).value(value) }

    /** A number with at most [maxDecimals] decimals; NaN and infinities are written as `0`. */
    fun number(name: String, value: Double, maxDecimals: Int = 6) {
        name(name).raw(if (value.isFinite()) NumberText.decimal(value, maxDecimals) else "0")
    }

    /** A number, or `null` when absent or not finite. */
    fun nullableNumber(name: String, value: Double?, maxDecimals: Int = 6) { name(name).value(value, maxDecimals) }

    /** A number, left out entirely when absent or not finite. */
    fun optionalNumber(name: String, value: Double?, maxDecimals: Int = 6) {
        if (value != null && value.isFinite()) name(name).raw(NumberText.decimal(value, maxDecimals))
    }

    fun objField(name: String, block: JsonWriter.() -> Unit) { name(name); obj(block) }
    fun arrField(name: String, block: JsonWriter.() -> Unit) { name(name); arr(block) }

    fun item(value: String) { value(value) }
    fun itemRaw(rawJson: String) { raw(rawJson) }

    /** The text written so far when this writer was made with [buffered]. */
    override fun toString(): String = out.toString()

    // ---- layout -------------------------------------------------------------------------------------

    private fun open(c: Char, compact: Boolean): JsonWriter = apply {
        separator()
        out.append(c)
        first.addLast(true)
        compactStack.addLast(compact)
        if (compact) compactDepth++
    }

    private fun close(c: Char): JsonWriter = apply {
        val wasEmpty = first.removeLast()
        if (!wasEmpty) newline() // no-op while this container is compact
        if (compactStack.removeLast()) compactDepth--
        out.append(c)
        if (first.isEmpty() && endWithNewline) out.append('\n')
    }

    private fun separator() {
        if (afterKey) { afterKey = false; return }
        if (first.isEmpty()) return
        if (first.last()) {
            first.removeLast(); first.addLast(false)
        } else {
            out.append(',')
            if (pretty && compactDepth > 0) out.append(' ')
        }
        newline()
    }

    private fun newline() {
        if (!pretty || compactDepth > 0) return
        out.append('\n')
        repeat(first.size) { out.append("  ") }
    }

    companion object {
        /** A writer that collects into a string ([toString]); compact by default. */
        fun buffered(pretty: Boolean = false): JsonWriter = JsonWriter(StringBuilder(256), pretty)
    }
}

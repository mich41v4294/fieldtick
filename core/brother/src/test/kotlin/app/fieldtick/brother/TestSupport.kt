package app.fieldtick.brother

import app.fieldtick.model.FakeClock
import java.io.IOException

/** Builds a 32-byte status frame the way the references lay it out. */
fun statusFrame(
    model: BrotherModel,
    e1: Int = 0,
    e2: Int = 0,
    widthMm: Int = 0,
    typeCode: Int = 0,
    lengthMm: Int = 0,
    statusType: Int = 0,
    notification: Int = 0,
    extended: Int = 0,
    battery: Int = 0,
): ByteArray {
    val b = ByteArray(32)
    b[0] = 0x80.toByte(); b[1] = 0x20; b[2] = 0x42
    b[3] = model.seriesCode.toByte()
    b[4] = (model.modelCode ?: 0x30).toByte()
    b[5] = 0x30
    b[6] = battery.toByte()
    b[7] = extended.toByte()
    b[8] = e1.toByte(); b[9] = e2.toByte()
    b[10] = widthMm.toByte(); b[11] = typeCode.toByte()
    b[17] = lengthMm.toByte()
    b[18] = statusType.toByte()
    b[22] = notification.toByte()
    return b
}

/** Hex of the first [n] bytes, for readable assertion failures. */
fun ByteArray.hex(from: Int = 0, n: Int = size - from): String =
    (from until minOf(size, from + n)).joinToString(" ") { "%02X".format(this[it].toInt() and 0xFF) }

fun bytesOf(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

/** Width-proportional meter: every glyph is 0.55 em wide (monospace-like), deterministic across machines. */
object FakeMeter : TextMeter {
    override fun width(text: String, style: LineStyle, sizeDots: Float): Float = text.length * sizeDots * 0.55f
}

/**
 * A scripted printer: after each write, [respond] may queue bytes for the reader. [clock] advances by the read timeout
 * whenever a read finds nothing, so timeouts are simulated without sleeping.
 */
class FakeLink(
    private val clock: FakeClock = FakeClock(wallMs = 1_000L),
    private val respond: (written: ByteArray, all: List<ByteArray>) -> List<ByteArray> = { _, _ -> emptyList() },
) : PrinterLink {
    val writes = ArrayList<ByteArray>()
    private val inbox = ArrayDeque<ByteArray>()
    var closed = false
    var failWritesAfter: Int = Int.MAX_VALUE
    var eofOnRead = false

    override fun write(bytes: ByteArray) {
        if (writes.size >= failWritesAfter) throw IOException("broken pipe")
        writes += bytes
        inbox.addAll(respond(bytes, writes))
    }

    override fun read(maxBytes: Int, timeoutMs: Int): ByteArray {
        if (eofOnRead) throw IOException("printer closed the connection")
        val next = inbox.removeFirstOrNull()
        if (next != null) return next
        clock.advance(timeoutMs.toLong())
        return ByteArray(0)
    }

    override fun close() { closed = true }

    fun all(): ByteArray = writes.fold(ByteArray(0)) { a, b -> a + b }
}

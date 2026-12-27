package app.fieldtick.printing

import app.fieldtick.brother.BrotherModel
import app.fieldtick.brother.PrinterLink
import java.io.IOException

/** A 32-byte status frame (QL layout) with the given media; synthetic, no real device involved. */
fun qlStatus(model: BrotherModel, widthMm: Int = 62, typeCode: Int = 0x4A, lengthMm: Int = 0, statusType: Int = 0, e1: Int = 0, e2: Int = 0): ByteArray {
    val b = ByteArray(32)
    b[0] = 0x80.toByte(); b[1] = 0x20; b[2] = 0x42
    b[3] = model.seriesCode.toByte(); b[4] = (model.modelCode ?: 0x30).toByte(); b[5] = 0x30
    b[8] = e1.toByte(); b[9] = e2.toByte(); b[10] = widthMm.toByte(); b[11] = typeCode.toByte(); b[17] = lengthMm.toByte(); b[18] = statusType.toByte()
    return b
}

/** A scripted printer link: [onWrite] decides what the "printer" answers. */
class ScriptedLink(private val onWrite: (ByteArray, ScriptedLink) -> Unit = { _, _ -> }) : PrinterLink {
    val writes = ArrayList<ByteArray>()
    private val inbox = ArrayDeque<ByteArray>()
    var closed = false
    private var clock = 0

    fun reply(bytes: ByteArray) { inbox.add(bytes) }

    override fun write(bytes: ByteArray) {
        if (closed) throw IOException("closed")
        writes += bytes
        onWrite(bytes, this)
    }

    override fun read(maxBytes: Int, timeoutMs: Int): ByteArray {
        if (closed) throw IOException("closed")
        inbox.removeFirstOrNull()?.let { return it }
        // No data: let the (real) clock of the client advance a little instead of busy-looping.
        Thread.sleep(minOf(timeoutMs, 2).toLong())
        clock += timeoutMs
        return ByteArray(0)
    }

    override fun close() { closed = true }
}

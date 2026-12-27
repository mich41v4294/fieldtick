package app.fieldtick.wearbridge

import app.fieldtick.model.crash.CrashKind
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Phone → watch request on [WearPaths.CRASH_REQUEST] / [WearPaths.CRASH_DELETE] (and the watch's delete
 * confirmation on [WearPaths.CRASH_DELETED]): `[version = 1][requestId i64 LE]`. Decoders ignore trailing bytes.
 */
data class CrashRequest(val requestId: Long) {
    fun encode(): ByteArray = ByteBuffer.allocate(SIZE).order(ByteOrder.LITTLE_ENDIAN).put(VERSION).putLong(requestId).array()

    companion object {
        const val VERSION: Byte = 1
        const val SIZE = 9

        fun decode(bytes: ByteArray): CrashRequest? {
            if (bytes.size < SIZE || bytes[0] != VERSION) return null
            return CrashRequest(ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getLong(1))
        }
    }
}

/** One crash record from the watch (already scrubbed on the watch; the phone scrubs again before it is shared). */
data class WatchCrashEntry(val name: String, val timeMs: Long, val kind: CrashKind, val text: String)

/**
 * Watch → phone reply on [WearPaths.CRASH_RESPONSE]: a description of the watch app plus its newest crash records.
 *
 * ## Wire layout (little-endian)
 * `[version = 1][requestId i64][flags u8: bit0 = some text was cut to fit][appVersion][osVersion][model]`
 * `[count u8]` then `count ×` `[name][timeMs i64][kind u8 = CrashKind ordinal][text i32 length + UTF-8]`.
 * Each `[string]` is `u16 length + UTF-8` (at most [MAX_FIELD_BYTES]). Append-only within version 1: decoders ignore
 * trailing bytes; an unknown major version is rejected.
 *
 * ## Size
 * Data Layer messages are limited to about 100 KB, and five records can be 240 KB, so [encode] caps the payload
 * at [MAX_PAYLOAD_BYTES]: newest records first, each cut (head kept, with a marker) to what still fits, older
 * records dropped once the budget is used. Chunking was rejected: the cap keeps a single message, no partial state.
 */
data class WatchCrashReport(
    val requestId: Long,
    val appVersion: String,
    val osVersion: String,
    val model: String,
    val records: List<WatchCrashEntry>,
    /** Set by [decode] when the sender had to cut text or drop records to fit [MAX_PAYLOAD_BYTES]. */
    val truncated: Boolean = false,
) {
    /** Encodes at most [maxBytes] (newest records first; the input order is taken as newest first). */
    fun encode(maxBytes: Int = MAX_PAYLOAD_BYTES): ByteArray {
        val out = ByteArrayOutputStream()
        val header = ByteArrayOutputStream()
        header.write(byteArrayOf(VERSION))
        header.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(requestId).array())
        val headerTail = ByteArrayOutputStream().also {
            it.writeString(appVersion); it.writeString(osVersion); it.writeString(model)
        }.toByteArray()
        // version + id + flags + 3 strings + count
        var budget = maxBytes - (header.size() + 1 + headerTail.size + 1)
        var cut = truncated
        val body = ByteArrayOutputStream()
        var written = 0
        for (r in records.take(MAX_RECORDS)) {
            val name = r.name.toByteArray(Charsets.UTF_8).take(MAX_FIELD_BYTES).toByteArray()
            val fixed = 2 + name.size + 8 + 1 + 4
            val room = budget - fixed
            if (room < MIN_TEXT_BYTES) { cut = true; break }
            var text = r.text.toByteArray(Charsets.UTF_8)
            if (text.size > room) {
                val marker = TRUNCATED_MARK.toByteArray(Charsets.UTF_8)
                text = cutUtf8(text, room - marker.size) + marker
                cut = true
            }
            body.writeShortLen(name.size); body.write(name)
            body.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(r.timeMs).array())
            body.write(r.kind.ordinal)
            body.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(text.size).array())
            body.write(text)
            budget -= fixed + text.size
            written++
        }
        if (written < records.size && !cut) cut = true
        out.write(header.toByteArray())
        out.write(if (cut) FLAG_TRUNCATED else 0)
        out.write(headerTail)
        out.write(written)
        out.write(body.toByteArray())
        return out.toByteArray()
    }

    companion object {
        const val VERSION: Byte = 1
        /** Stays below the Data Layer's ~100 KB message limit with headroom. */
        const val MAX_PAYLOAD_BYTES = 90_000
        const val MAX_RECORDS = 10
        const val MAX_FIELD_BYTES = 200
        private const val MIN_TEXT_BYTES = 64
        private const val FLAG_TRUNCATED = 1
        const val TRUNCATED_MARK = "\n[truncated for transfer]\n"

        /** Returns null for anything that is not a well-formed version-1 report; never throws. */
        fun decode(bytes: ByteArray): WatchCrashReport? = runCatching {
            if (bytes.size < 10 || bytes[0] != VERSION) return null
            val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            b.get()
            val id = b.long
            val flags = b.get().toInt()
            val app = b.readString()
            val os = b.readString()
            val model = b.readString()
            val count = b.get().toInt() and 0xFF
            val list = ArrayList<WatchCrashEntry>()
            repeat(count) {
                val name = b.readString()
                val time = b.long
                val kind = CrashKind.entries.getOrNull(b.get().toInt() and 0xFF) ?: CrashKind.CRASH
                val len = b.int
                if (len < 0 || len > b.remaining()) return null
                val t = ByteArray(len).also { b.get(it) }.toString(Charsets.UTF_8)
                list += WatchCrashEntry(name, time, kind, t)
            }
            WatchCrashReport(id, app, os, model, list, truncated = flags and FLAG_TRUNCATED != 0)
        }.getOrNull()

        private fun cutUtf8(bytes: ByteArray, max: Int): ByteArray {
            if (max <= 0) return ByteArray(0)
            var n = minOf(max, bytes.size)
            // Do not end inside a multi-byte sequence: back up over continuation bytes.
            while (n > 0 && n < bytes.size && (bytes[n].toInt() and 0xC0) == 0x80) n--
            return bytes.copyOf(n)
        }

        private fun ByteArrayOutputStream.writeShortLen(n: Int) {
            write(n and 0xFF); write((n shr 8) and 0xFF)
        }

        private fun ByteArrayOutputStream.writeString(s: String) {
            val raw = cutUtf8(s.toByteArray(Charsets.UTF_8), MAX_FIELD_BYTES)
            writeShortLen(raw.size); write(raw)
        }

        private fun ByteBuffer.readString(): String {
            val n = short.toInt() and 0xFFFF
            if (n > remaining()) throw IllegalArgumentException("short")
            return ByteArray(n).also { get(it) }.toString(Charsets.UTF_8)
        }
    }
}

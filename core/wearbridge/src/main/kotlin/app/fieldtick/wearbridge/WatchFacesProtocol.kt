package app.fieldtick.wearbridge

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Phone → watch "can you show your Watch faces page, and which FieldTick face is installed?" on
 * [WearPaths.FACES_REQUEST]: `[version = 1][requestId i64 LE]`. Decoders ignore trailing bytes. Watch builds that
 * predate the path ignore it (the phone times out and says the watch did not answer).
 */
data class WatchFacesRequest(val requestId: Long) {
    fun encode(): ByteArray = ByteBuffer.allocate(SIZE).order(ByteOrder.LITTLE_ENDIAN).put(VERSION).putLong(requestId).array()

    companion object {
        const val VERSION: Byte = 1
        const val SIZE = 9

        fun decode(bytes: ByteArray): WatchFacesRequest? {
            if (bytes.size < SIZE || bytes[0] != VERSION) return null
            return WatchFacesRequest(ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getLong(1))
        }
    }
}

/** What the watch can do with the Watch faces page. **Wire format = ordinal: append only.** */
enum class WatchFacesStatus {
    /** The watch has the Watch faces page (Wear OS 6, Watch Face Push): the phone may open it. */
    READY,

    /** Older Wear OS or no Watch Face Push: the page does not exist on this watch. */
    NEEDS_WEAR_6,
}

/**
 * Watch → phone reply on [WearPaths.FACES_REPLY].
 *
 * | offset | size | field |
 * |---|---|---|
 * | 0 | 1 | version = 1 |
 * | 1 | 8 | requestId (i64) |
 * | 9 | 1 | [WatchFacesStatus] ordinal |
 * | 10 | 2 + n | installed FieldTick face name (u16 length + UTF-8; length 0 = none or unknown), optional |
 *
 * Little-endian, append-only: decoders ignore trailing bytes, read a missing name as none, and reject an unknown
 * major version or status.
 */
data class WatchFacesReply(val requestId: Long, val status: WatchFacesStatus, val installedFace: String? = null) {
    fun encode(): ByteArray {
        val name = (installedFace ?: "").toByteArray(Charsets.UTF_8).let { if (it.size > MAX_NAME_BYTES) cutUtf8(it, MAX_NAME_BYTES) else it }
        return ByteBuffer.allocate(SIZE_MIN + 2 + name.size).order(ByteOrder.LITTLE_ENDIAN)
            .put(VERSION).putLong(requestId).put(status.ordinal.toByte()).putShort(name.size.toShort()).put(name).array()
    }

    companion object {
        const val VERSION: Byte = 1
        const val SIZE_MIN = 10
        const val MAX_NAME_BYTES = 120

        fun decode(bytes: ByteArray): WatchFacesReply? {
            if (bytes.size < SIZE_MIN || bytes[0] != VERSION) return null
            val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            b.get()
            val id = b.long
            val status = WatchFacesStatus.entries.getOrNull(b.get().toInt() and 0xFF) ?: return null
            val name = if (b.remaining() >= 2) {
                val n = b.short.toInt() and 0xFFFF
                if (n in 1..b.remaining()) ByteArray(n).also { b.get(it) }.toString(Charsets.UTF_8) else null
            } else null
            return WatchFacesReply(id, status, name)
        }

        /** Cuts [raw] to at most [max] bytes without splitting a UTF-8 sequence. */
        private fun cutUtf8(raw: ByteArray, max: Int): ByteArray {
            var end = max
            while (end > 0 && (raw[end].toInt() and 0xC0) == 0x80) end--
            return raw.copyOf(end)
        }
    }
}

/** What the phone's "Watch faces" row ends with. */
enum class WatchFacesOpen {
    /** The watch app was asked to come up on its Watch faces page. */
    OPENED,

    /** No answer: no watch, not connected, or a watch app that predates the request. */
    NOT_CONNECTED,

    /** The watch answered but has no Watch faces page (Wear OS 5 or older). */
    NEEDS_WEAR_6,

    /** The watch has the page but the phone could not bring it up; the wearer can swipe to it. */
    FAILED,
}

/** [open] plus the installed FieldTick face the watch reported (null = none or unknown). */
data class WatchFacesResult(val open: WatchFacesOpen, val installedFace: String? = null) {
    companion object {
        /** Combines the watch's [reply] (null = none came) with whether the remote open went through. */
        fun of(reply: WatchFacesReply?, remoteOpened: Boolean): WatchFacesResult = when {
            reply == null -> WatchFacesResult(WatchFacesOpen.NOT_CONNECTED)
            reply.status == WatchFacesStatus.NEEDS_WEAR_6 -> WatchFacesResult(WatchFacesOpen.NEEDS_WEAR_6)
            remoteOpened -> WatchFacesResult(WatchFacesOpen.OPENED, reply.installedFace)
            else -> WatchFacesResult(WatchFacesOpen.FAILED, reply.installedFace)
        }
    }
}

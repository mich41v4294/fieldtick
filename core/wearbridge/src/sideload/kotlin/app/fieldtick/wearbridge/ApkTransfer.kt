package app.fieldtick.wearbridge

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random

/**
 * Phone → watch APK transfer ("install the watch app from the phone, no ADB, no Google Play").
 *
 * Android has no API that lets one app install an APK onto another device; the only sanctioned
 * channels for a *first* install are Google Play and ADB. What Android *does* allow is an app on
 * the watch committing a [android.app.PackageInstaller] session for an APK it holds itself, with
 * the wearer confirming the system installer (and having granted FieldTick "install unknown apps"
 * once). This package therefore moves the APK over the Wear Data Layer in [CHUNK_SIZE] pieces
 * (a single Data Layer message is capped at ~100 KB) and lets the watch install what arrived.
 *
 * Consequence: a receiver must exist — the FieldTick watch app has to be installed already. This
 * updates/reinstalls watch builds without a computer; it cannot do the very first install.
 *
 * Wire formats are pinned by `ApkTransferTest` / `WearContractTest`; versions and enums are
 * append-only, like the rest of the bridge.
 */
object ApkTransfer {
    /**
     * Message paths of the transfer: phone → watch chunks ([ApkChunk]) and watch → phone statuses
     * ([ApkStatus]) — the status path is used in both directions (the phone sends CANCELLED on it).
     * Older builds ignore unknown paths (the phone then reports "no response"). These live here, not
     * in [WearPaths], so Google Play builds (which exclude this file) carry no trace of the transfer.
     */
    const val PATH_CHUNK = "${WearPaths.PREFIX}/apk_chunk"
    const val PATH_STATUS = "${WearPaths.PREFIX}/apk_status"

    /** Payload bytes per chunk. Comfortably below the ~100 KB Data Layer message limit. */
    const val CHUNK_SIZE = 32 * 1024

    /** Sanity cap: a watch APK is a few MB; anything near this is the wrong file. */
    const val MAX_APK_BYTES = 64L * 1024 * 1024

    /** Largest [totalChunks] a header can carry (MAX_APK_BYTES / CHUNK_SIZE, rounded up). */
    const val MAX_CHUNKS = ((MAX_APK_BYTES + CHUNK_SIZE - 1) / CHUNK_SIZE).toInt()

    /** Chunk count for a file of [sizeBytes] bytes (0 for an empty file — rejected before transfer). */
    fun chunkCount(sizeBytes: Long): Int = ((sizeBytes + CHUNK_SIZE - 1) / CHUNK_SIZE).toInt()

    /** Fresh random transfer id (1..Int.MAX_VALUE); 0 means "nothing received yet" on the watch. */
    fun newSessionId(): Int = Random.nextInt(1, Int.MAX_VALUE)
}

/**
 * One APK piece, phone → watch on [ApkTransfer.PATH_CHUNK].
 *
 * | offset | size | field |
 * |---|---|---|
 * | 0 | 1 | version = 1 |
 * | 1 | 4 | sessionId (u32, ties the chunks of one transfer together) |
 * | 5 | 4 | seq (u32, 0-based chunk index) |
 * | 9 | 4 | totalChunks (u32) |
 * | 13 | 8 | totalSize (i64, the whole APK in bytes) |
 * | 21 | n | chunk bytes (≤ [ApkTransfer.CHUNK_SIZE]; only the last chunk may be shorter) |
 *
 * Little-endian. [decode] rejects unknown versions, broken sizes and impossible seq/total values;
 * trailing bytes are rejected too (a chunk is exactly header + its slice).
 */
data class ApkChunk(
    val sessionId: Int,
    val seq: Int,
    val totalChunks: Int,
    val totalSize: Long,
    val data: ByteArray,
) {
    fun encode(): ByteArray = ByteBuffer.allocate(HEADER_SIZE + data.size).order(ByteOrder.LITTLE_ENDIAN)
        .put(VERSION)
        .putInt(sessionId)
        .putInt(seq)
        .putInt(totalChunks)
        .putLong(totalSize)
        .put(data)
        .array()

    companion object {
        const val VERSION: Byte = 1
        const val HEADER_SIZE = 1 + 4 + 4 + 4 + 8

        fun decode(bytes: ByteArray): ApkChunk? {
            if (bytes.size < HEADER_SIZE + 1 || bytes[0] != VERSION) return null
            val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            b.get()
            val sessionId = b.int
            val seq = b.int
            val totalChunks = b.int
            val totalSize = b.long
            if (sessionId <= 0 || seq < 0 || totalChunks <= 0 || totalChunks > ApkTransfer.MAX_CHUNKS) return null
            if (seq >= totalChunks || totalSize <= 0 || totalSize > ApkTransfer.MAX_APK_BYTES) return null
            val data = bytes.copyOfRange(HEADER_SIZE, bytes.size)
            if (data.isEmpty() || data.size > ApkTransfer.CHUNK_SIZE) return null
            // Only the last chunk may be short; a short chunk earlier means a corrupt/truncated message.
            val expected = if (seq == totalChunks - 1) totalSize - seq.toLong() * ApkTransfer.CHUNK_SIZE else ApkTransfer.CHUNK_SIZE.toLong()
            if (data.size != expected.toInt()) return null
            return ApkChunk(sessionId, seq, totalChunks, totalSize, data)
        }
    }
}

/**
 * Transfer/install status, sent on [ApkTransfer.PATH_STATUS] in both directions.
 * **Wire format = ordinal: append only, never reorder or remove** (older builds reject unknown
 * codes instead of guessing).
 */
enum class ApkStatusCode {
    /** Watch → phone: chunk [ApkStatus.seq] of session [ApkStatus.sessionId] received (acks duplicate sends too). */
    ACK,

    /** Watch → phone: every chunk of the session arrived; the watch is verifying/handing it to the installer. */
    COMPLETE,

    /** Watch → phone: a PackageInstaller session was committed; the wearer must confirm on the watch. */
    INSTALLING,

    /** Watch → phone: the system reported a successful install. */
    INSTALLED,

    /** Watch → phone: the system refused the install (bad signature, downgrade, …). */
    INSTALL_FAILED,

    /** Watch → phone: FieldTick may not install unknown apps on the watch; settings were opened to grant it. */
    NO_PERMISSION,

    /** Watch → phone: the assembled file did not match the promised size. */
    CORRUPT,

    /** Phone → watch: abort the running transfer (user cancelled, or the phone gave up). */
    CANCELLED,
}

/**
 * [ApkStatusCode] carrier.
 *
 * | offset | size | field |
 * |---|---|---|
 * | 0 | 1 | version = 1 |
 * | 1 | 4 | sessionId (u32) |
 * | 5 | 1 | [ApkStatusCode] ordinal |
 * | 6 | 4 | seq (u32; for ACK the acknowledged chunk, otherwise the last chunk seen) |
 * | 10 | 4 | received (u32; chunks received so far in this session) |
 *
 * Little-endian. Decoders ignore trailing bytes (append-only, like [WatchStatus]) and reject
 * unknown versions or code ordinals.
 */
data class ApkStatus(
    val sessionId: Int,
    val code: ApkStatusCode,
    val seq: Int = 0,
    val received: Int = 0,
) {
    fun encode(): ByteArray = ByteBuffer.allocate(SIZE).order(ByteOrder.LITTLE_ENDIAN)
        .put(VERSION)
        .putInt(sessionId)
        .put(code.ordinal.toByte())
        .putInt(seq)
        .putInt(received)
        .array()

    companion object {
        const val VERSION: Byte = 1
        const val SIZE = 1 + 4 + 1 + 4 + 4

        fun decode(bytes: ByteArray): ApkStatus? {
            if (bytes.size < SIZE || bytes[0] != VERSION) return null
            val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            b.get()
            val sessionId = b.int
            val code = ApkStatusCode.entries.getOrNull(b.get().toInt() and 0xFF) ?: return null
            val seq = b.int
            val received = b.int
            return ApkStatus(sessionId, code, seq, received)
        }
    }
}
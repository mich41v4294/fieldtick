package app.fieldtick.wearbridge

import java.io.File
import java.io.RandomAccessFile

/**
 * Reassembles the chunks of one [ApkChunk] transfer into a file (watch side, pure JVM).
 *
 * The Data Layer does not promise ordering or delivery, so the phone retries unacknowledged chunks
 * and this keeps per-seen-chunk state: duplicates are ignored (the phone re-sends after a lost ACK),
 * a chunk of a *different* session supersedes the current one, and metadata that contradicts the
 * session in progress is rejected. Chunks land at `seq * [ApkTransfer.CHUNK_SIZE]`, so no buffering
 * of the whole APK in memory is needed; [verify] checks the assembled length before install.
 */
class ApkAssembler(val file: File) {
    enum class Verdict { ACCEPTED, DUPLICATE, REJECTED }

    /** Transfer id currently being assembled; 0 = nothing yet. */
    var sessionId: Int = 0
        private set

    var totalChunks: Int = 0
        private set

    /** Promised total APK size in bytes (from the chunk header). */
    var totalSize: Long = 0L
        private set

    var receivedCount: Int = 0
        private set

    private var received: BooleanArray? = null
    private var raf: RandomAccessFile? = null

    /** True when every chunk of the session arrived (call [verify] before trusting the file). */
    val isComplete: Boolean get() = totalChunks > 0 && receivedCount == totalChunks

    /**
     * Stores one chunk. A chunk whose [ApkChunk.sessionId] differs from the running session starts
     * a fresh assembly (the phone restarted, or an abandoned transfer was superseded); a chunk that
     * contradicts the running session's metadata is [Verdict.REJECTED] and changes nothing.
     */
    fun accept(chunk: ApkChunk): Verdict {
        if (chunk.sessionId <= 0 || chunk.totalChunks <= 0 || chunk.totalChunks > ApkTransfer.MAX_CHUNKS) return Verdict.REJECTED
        if (chunk.sessionId != sessionId) {
            closeRaf()
            // Open the target first: a failed open must leave the state untouched so the next chunk retries.
            val out = runCatching { RandomAccessFile(file, "rw").apply { setLength(chunk.totalSize) } }.getOrNull()
                ?: return Verdict.REJECTED
            sessionId = chunk.sessionId
            totalChunks = chunk.totalChunks
            totalSize = chunk.totalSize
            received = BooleanArray(totalChunks)
            receivedCount = 0
            raf = out
        } else if (chunk.totalChunks != totalChunks || chunk.totalSize != totalSize) {
            return Verdict.REJECTED
        }
        if (chunk.seq < 0 || chunk.seq >= totalChunks) return Verdict.REJECTED
        // Validate the payload before the duplicate shortcut: a malformed re-send is still malformed.
        if (chunk.data.size !in 1..ApkTransfer.CHUNK_SIZE) return Verdict.REJECTED
        val expected = if (chunk.seq == totalChunks - 1) totalSize - chunk.seq.toLong() * ApkTransfer.CHUNK_SIZE else ApkTransfer.CHUNK_SIZE.toLong()
        if (chunk.data.size.toLong() != expected) return Verdict.REJECTED
        val seen = received ?: return Verdict.REJECTED
        if (seen[chunk.seq]) return Verdict.DUPLICATE
        val out = raf ?: return Verdict.REJECTED
        runCatching {
            out.seek(chunk.seq.toLong() * ApkTransfer.CHUNK_SIZE)
            out.write(chunk.data)
        }.onFailure { return Verdict.REJECTED }
        seen[chunk.seq] = true
        receivedCount++
        return Verdict.ACCEPTED
    }

    /** True when the file on disk has exactly the promised size. */
    fun verify(): Boolean = runCatching { file.length() == totalSize && totalSize > 0 }.getOrDefault(false)

    /** Drops the assembly state and deletes the partial file (transfer cancelled / superseded). */
    fun delete() {
        closeRaf()
        sessionId = 0
        totalChunks = 0
        totalSize = 0
        receivedCount = 0
        received = null
        runCatching { if (file.exists()) file.delete() }
    }

    /** Drops the assembly state but keeps the partial file (the phone may still resume it). */
    fun reset() {
        closeRaf()
        sessionId = 0
        totalChunks = 0
        totalSize = 0
        receivedCount = 0
        received = null
    }

    private fun closeRaf() {
        runCatching { raf?.close() }
        raf = null
    }
}
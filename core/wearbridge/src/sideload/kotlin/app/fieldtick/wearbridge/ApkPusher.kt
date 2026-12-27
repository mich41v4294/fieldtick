package app.fieldtick.wearbridge

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Sends one APK to the watch over the Data Layer: a sliding window of [WINDOW] unacknowledged
 * chunks, each retried up to [MAX_TRIES] times when its [ApkStatusCode.ACK] does not arrive within
 * [ACK_TIMEOUT_MS], and the whole transfer abandoned after [DEADLINE_MS].
 *
 * Pure JVM (the caller injects [loadChunk], [send] and the [acks] flow), so the retry/timeout
 * behaviour is unit-testable without Android or a watch. Cancellation of the calling coroutine
 * cancels the transfer (the caller then tells the watch via [ApkStatusCode.CANCELLED]).
 */
class ApkPusher(
    private val totalChunks: Int,
    private val totalSize: Long,
    private val sessionId: Int,
    private val loadChunk: suspend (seq: Int) -> ByteArray,
    private val send: suspend (seq: Int, payload: ByteArray) -> Unit,
    private val acks: Flow<ApkStatus>,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    enum class Result { SUCCESS, READ_FAILED, SEND_FAILED, TIMED_OUT, DEADLINE_EXCEEDED }

    private data class Outstanding(val tries: Int, val payload: ByteArray)

    /**
     * Pushes every chunk. [onProgress] receives the number of acknowledged chunks and the total
     * after each acknowledgement. Returns [Result.SUCCESS] only when the watch acknowledged all
     * chunks of this session.
     */
    suspend fun push(onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }): Result = coroutineScope {
        require(totalChunks in 1..ApkTransfer.MAX_CHUNKS)
        val inbox = Channel<ApkStatus>(Channel.UNLIMITED)
        // UNDISPATCHED: subscribed to `acks` before the first chunk goes out, so a fast ACK is never lost.
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            acks.collect { if (it.sessionId == sessionId && it.code == ApkStatusCode.ACK) inbox.trySend(it) }
        }
        try {
            val startedAt = nowMs()
            val outstanding = sortedMapOf<Int, Outstanding>()
            var next = 0
            var acked = 0
            while (acked < totalChunks) {
                // Fill the window.
                while (outstanding.size < WINDOW && next < totalChunks) {
                    val payload = try {
                        loadChunk(next)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        return@coroutineScope Result.READ_FAILED
                    }
                    outstanding[next] = Outstanding(1, payload)
                    try {
                        send(next, encodeChunk(next, payload))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        return@coroutineScope Result.SEND_FAILED
                    }
                    next++
                }
                val ack = withTimeoutOrNull(ACK_TIMEOUT_MS) { inbox.receive() }
                if (ack == null) {
                    if (nowMs() - startedAt > DEADLINE_MS) return@coroutineScope Result.DEADLINE_EXCEEDED
                    // No ACK in time: retry the oldest unacknowledged chunk, or give up on it.
                    val oldest = outstanding.entries.firstOrNull() ?: continue
                    val o = oldest.value
                    if (o.tries >= MAX_TRIES) return@coroutineScope Result.TIMED_OUT
                    outstanding[oldest.key] = o.copy(tries = o.tries + 1)
                    try {
                        send(oldest.key, encodeChunk(oldest.key, o.payload))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        return@coroutineScope Result.SEND_FAILED
                    }
                } else {
                    if (outstanding.remove(ack.seq) != null) {
                        acked++
                        onProgress(acked, totalChunks)
                    }
                    // An ACK for a chunk we already dropped (a duplicate send) is ignored.
                }
            }
            Result.SUCCESS
        } finally {
            collector.cancel()
        }
    }

    private fun encodeChunk(seq: Int, payload: ByteArray): ByteArray =
        ApkChunk(sessionId, seq, totalChunks, totalSize, payload).encode()

    companion object {
        /** Unacknowledged chunks in flight at once (hides the ACK round trip). */
        const val WINDOW = 16

        /** Wait for an ACK before retrying the oldest outstanding chunk. */
        const val ACK_TIMEOUT_MS = 4_000L

        /** Sends of one chunk before the transfer fails. */
        const val MAX_TRIES = 4

        /** Hard cap for the whole transfer (a stalled Data Layer must not hang the UI forever). */
        const val DEADLINE_MS = 15 * 60_000L
    }
}
package app.fieldtick.wearbridge

import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Wire format and behaviour of the phone → watch APK transfer ("install from the phone, no ADB").
 * The phone and the watch are installed separately, so the byte layouts are pinned here like the
 * rest of the bridge: append fields, never reorder.
 */
class ApkTransferTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    private fun chunk(seq: Int, size: Int, fill: Int = 0) = ByteArray(size) { (fill + it).toByte() }

    // ---- ApkChunk ------------------------------------------------------------------------------------------

    @Test fun chunkLayoutIsPinned() {
        val c = ApkChunk(sessionId = 0x01020304, seq = 1, totalChunks = 3, totalSize = 100, data = byteArrayOf(0x11, 0x22))
        // data.size (2) != expected for seq 1 of 3 — encode anyway (encode does not validate), decode does.
        val bytes = c.encode()
        assertThat(bytes).hasLength(ApkChunk.HEADER_SIZE + 2)
        assertThat(bytes[0]).isEqualTo(1.toByte())
        // sessionId LE
        assertThat(hex(bytes.copyOfRange(1, 5))).isEqualTo("04030201")
        // seq LE
        assertThat(hex(bytes.copyOfRange(5, 9))).isEqualTo("01000000")
        // totalChunks LE
        assertThat(hex(bytes.copyOfRange(9, 13))).isEqualTo("03000000")
        // totalSize LE
        assertThat(hex(bytes.copyOfRange(13, 21))).isEqualTo("6400000000000000")
        assertThat(hex(bytes.copyOfRange(21, 23))).isEqualTo("1122")
    }

    @Test fun chunkRoundTrips() {
        val full = chunk(0, ApkTransfer.CHUNK_SIZE, 7)
        val last = chunk(1, 123, 9)
        for ((seq, data) in listOf(0 to full, 1 to last)) {
            val c = ApkChunk(sessionId = 42, seq = seq, totalChunks = 2, totalSize = ApkTransfer.CHUNK_SIZE + 123L, data = data)
            val back = ApkChunk.decode(c.encode())!!
            // ByteArray fields compare by reference: check the fields, not the data class equality.
            assertThat(back.sessionId).isEqualTo(c.sessionId)
            assertThat(back.seq).isEqualTo(c.seq)
            assertThat(back.totalChunks).isEqualTo(c.totalChunks)
            assertThat(back.totalSize).isEqualTo(c.totalSize)
            assertThat(back.data).isEqualTo(c.data)
        }
    }

    @Test fun chunkDecodingRejectsBrokenMessages() {
        val good = ApkChunk(1, 0, 2, ApkTransfer.CHUNK_SIZE.toLong() + 5, chunk(0, ApkTransfer.CHUNK_SIZE)).encode()
        assertThat(ApkChunk.decode(good.copyOf(ApkChunk.HEADER_SIZE - 1))).isNull() // truncated header
        assertThat(ApkChunk.decode(good.copyOf(ApkChunk.HEADER_SIZE))).isNull() // empty chunk
        assertThat(ApkChunk.decode(good + byteArrayOf(0))).isNull() // trailing byte
        val wrongVersion = good.copyOf().also { it[0] = 2 }
        assertThat(ApkChunk.decode(wrongVersion)).isNull()
        // seq out of range, nonsense totals, oversized chunk
        assertThat(ApkChunk.decode(ApkChunk(1, 5, 2, 10, byteArrayOf(1)).encode())).isNull()
        assertThat(ApkChunk.decode(ApkChunk(1, 0, 0, 10, byteArrayOf(1)).encode())).isNull()
        assertThat(ApkChunk.decode(ApkChunk(1, 0, 1, 0, byteArrayOf(1)).encode())).isNull()
        assertThat(ApkChunk.decode(ApkChunk(-1, 0, 1, 10, byteArrayOf(1)).encode())).isNull()
        // A short chunk that is not the last one is corrupt.
        assertThat(ApkChunk.decode(ApkChunk(1, 0, 2, 1000, byteArrayOf(1, 2)).encode())).isNull()
    }

    @Test fun chunkCountMatchesTheWire() {
        assertThat(ApkTransfer.chunkCount(0)).isEqualTo(0)
        assertThat(ApkTransfer.chunkCount(1)).isEqualTo(1)
        assertThat(ApkTransfer.chunkCount(ApkTransfer.CHUNK_SIZE.toLong())).isEqualTo(1)
        assertThat(ApkTransfer.chunkCount(ApkTransfer.CHUNK_SIZE.toLong() + 1)).isEqualTo(2)
        assertThat(ApkTransfer.newSessionId()).isAtLeast(1)
    }

    // ---- ApkStatus -----------------------------------------------------------------------------------------

    @Test fun statusLayoutIsPinnedAndRoundTrips() {
        val s = ApkStatus(0x11223344, ApkStatusCode.ACK, seq = 9, received = 10)
        val bytes = s.encode()
        assertThat(bytes).hasLength(ApkStatus.SIZE)
        assertThat(hex(bytes)).isEqualTo("01" + "44332211" + "00" + "09000000" + "0a000000")
        assertThat(ApkStatus.decode(bytes)).isEqualTo(s)
        for (code in ApkStatusCode.entries) {
            assertThat(ApkStatus.decode(ApkStatus(7, code).encode())).isEqualTo(ApkStatus(7, code))
        }
    }

    @Test fun statusDecodingRejectsUnknownVersionsAndCodes() {
        val good = ApkStatus(1, ApkStatusCode.INSTALLING).encode()
        assertThat(ApkStatus.decode(good.copyOf(ApkStatus.SIZE - 1))).isNull()
        // Trailing bytes from a later revision are ignored (append-only, like WatchStatus).
        assertThat(ApkStatus.decode(good + byteArrayOf(0))).isEqualTo(ApkStatus(1, ApkStatusCode.INSTALLING))
        assertThat(ApkStatus.decode(good.copyOf().also { it[0] = 2 })).isNull()
        assertThat(ApkStatus.decode(good.copyOf().also { it[5] = 99 })).isNull() // unknown code ordinal
        // Ordinals are the wire format: ACK stays 0, CANCELLED stays last (append-only).
        assertThat(ApkStatusCode.ACK.ordinal).isEqualTo(0)
        assertThat(ApkStatusCode.entries.last()).isEqualTo(ApkStatusCode.CANCELLED)
    }

    // ---- ApkAssembler --------------------------------------------------------------------------------------

    private fun newAssembler(name: String = "transfer.apk") = ApkAssembler(File(tmp.root, name))

    @Test fun assemblerWritesChunksInOrderAndCompletes() {
        val a = newAssembler()
        val size = (2 * ApkTransfer.CHUNK_SIZE + 77).toLong()
        val v0 = a.accept(ApkChunk(1, 0, 3, size, chunk(0, ApkTransfer.CHUNK_SIZE, 0x11)))
        val v1 = a.accept(ApkChunk(1, 2, 3, size, chunk(2, 77, 0x33))) // last first: out of order
        val v2 = a.accept(ApkChunk(1, 1, 3, size, chunk(1, ApkTransfer.CHUNK_SIZE, 0x22)))
        assertThat(listOf(v0, v1, v2)).containsExactly(
            ApkAssembler.Verdict.ACCEPTED, ApkAssembler.Verdict.ACCEPTED, ApkAssembler.Verdict.ACCEPTED,
        ).inOrder()
        assertThat(a.receivedCount).isEqualTo(3)
        assertThat(a.isComplete).isTrue()
        assertThat(a.verify()).isTrue()
        assertThat(a.file.length()).isEqualTo(size)
        // Splice check: each slice landed at seq * CHUNK_SIZE.
        val bytes = a.file.readBytes()
        assertThat(bytes[0]).isEqualTo(0x11)
        assertThat(bytes[ApkTransfer.CHUNK_SIZE]).isEqualTo(0x22)
        assertThat(bytes[2 * ApkTransfer.CHUNK_SIZE]).isEqualTo(0x33)
        assertThat(bytes.size).isEqualTo(size.toInt())
    }

    @Test fun assemblerIgnoresDuplicatesAndRejectsBadChunks() {
        val a = newAssembler()
        val size = ApkTransfer.CHUNK_SIZE.toLong()
        assertThat(a.accept(ApkChunk(1, 0, 1, size, chunk(0, ApkTransfer.CHUNK_SIZE)))).isEqualTo(ApkAssembler.Verdict.ACCEPTED)
        assertThat(a.accept(ApkChunk(1, 0, 1, size, chunk(0, ApkTransfer.CHUNK_SIZE)))).isEqualTo(ApkAssembler.Verdict.DUPLICATE)
        assertThat(a.receivedCount).isEqualTo(1)
        assertThat(a.accept(ApkChunk(1, 0, 1, size + 1, chunk(0, ApkTransfer.CHUNK_SIZE)))).isEqualTo(ApkAssembler.Verdict.REJECTED)
        assertThat(a.accept(ApkChunk(1, 1, 1, size, chunk(0, 10)))).isEqualTo(ApkAssembler.Verdict.REJECTED) // seq >= totalChunks
        assertThat(a.accept(ApkChunk(1, 0, 1, size, chunk(0, ApkTransfer.CHUNK_SIZE + 1)))).isEqualTo(ApkAssembler.Verdict.REJECTED)
    }

    @Test fun assemblerStartsFreshWhenTheSessionChanges() {
        val a = newAssembler()
        val size = (2 * ApkTransfer.CHUNK_SIZE).toLong()
        a.accept(ApkChunk(1, 0, 2, size, chunk(0, ApkTransfer.CHUNK_SIZE, 0xAA)))
        a.accept(ApkChunk(1, 1, 2, size, chunk(1, ApkTransfer.CHUNK_SIZE, 0xBB)))
        assertThat(a.isComplete).isTrue()
        // A new transfer supersedes the old one, reusing the same file.
        val v = a.accept(ApkChunk(2, 0, 1, ApkTransfer.CHUNK_SIZE.toLong(), chunk(0, ApkTransfer.CHUNK_SIZE, 0xCC)))
        assertThat(v).isEqualTo(ApkAssembler.Verdict.ACCEPTED)
        assertThat(a.sessionId).isEqualTo(2)
        assertThat(a.receivedCount).isEqualTo(1)
        assertThat(a.isComplete).isTrue()
        assertThat(a.verify()).isTrue()
        assertThat(a.file.length()).isEqualTo(ApkTransfer.CHUNK_SIZE.toLong())
        assertThat(a.file.readBytes()[0]).isEqualTo(0xCC.toByte())
    }

    @Test fun assemblerVerifyFailsOnTruncatedFileAndDeleteRemovesIt() {
        val a = newAssembler()
        val size = (ApkTransfer.CHUNK_SIZE + 10).toLong()
        a.accept(ApkChunk(1, 0, 2, size, chunk(0, ApkTransfer.CHUNK_SIZE)))
        a.accept(ApkChunk(1, 1, 2, size, chunk(1, 10)))
        assertThat(a.isComplete).isTrue()
        assertThat(a.verify()).isTrue()
        // Truncate behind the assembler's back (OS cleaned the cache): verify must notice.
        java.io.RandomAccessFile(a.file, "rw").use { it.setLength(size - 1) }
        assertThat(a.verify()).isFalse()
        a.delete()
        assertThat(a.file.exists()).isFalse()
        assertThat(a.sessionId).isEqualTo(0)
        assertThat(a.receivedCount).isEqualTo(0)
    }

    // ---- ApkPusher -----------------------------------------------------------------------------------------

    private fun pusher(
        totalChunks: Int,
        acks: MutableSharedFlow<ApkStatus>,
        sent: MutableMap<Int, Int>,
        onSend: (Int) -> Unit = {},
        sessionId: Int = 7,
        nowMs: () -> Long = { 0L },
    ) = ApkPusher(
        totalChunks = totalChunks,
        totalSize = (totalChunks.toLong() * ApkTransfer.CHUNK_SIZE),
        sessionId = sessionId,
        loadChunk = { chunk(it, ApkTransfer.CHUNK_SIZE, it) },
        send = { seq, _ ->
            sent[seq] = (sent[seq] ?: 0) + 1
            onSend(seq)
        },
        acks = acks,
        nowMs = nowMs,
    )

    @Test fun pusherAcksEveryChunkAndReportsProgress() = runTest {
        val acks = MutableSharedFlow<ApkStatus>(extraBufferCapacity = 64)
        val sent = mutableMapOf<Int, Int>()
        val progress = mutableListOf<Pair<Int, Int>>()
        val p = pusher(totalChunks = 3, acks = acks, sent = sent, onSend = { seq -> acks.tryEmit(ApkStatus(7, ApkStatusCode.ACK, seq)) })
        val r = p.push { d, t -> progress.add(d to t) }
        assertThat(r).isEqualTo(ApkPusher.Result.SUCCESS)
        assertThat(sent.keys).containsExactly(0, 1, 2)
        assertThat(progress).containsExactly(1 to 3, 2 to 3, 3 to 3).inOrder()
    }

    @Test fun pusherResendsAChunkWhoseAckWasLost() = runTest {
        val acks = MutableSharedFlow<ApkStatus>(extraBufferCapacity = 64)
        val sent = mutableMapOf<Int, Int>()
        val p = pusher(totalChunks = 1, acks = acks, sent = sent, onSend = { seq ->
            // The first send's ACK is lost; the resend is acknowledged.
            if ((sent[seq] ?: 0) >= 2) acks.tryEmit(ApkStatus(7, ApkStatusCode.ACK, seq))
        })
        val r = p.push()
        assertThat(r).isEqualTo(ApkPusher.Result.SUCCESS)
        assertThat(sent[0]).isEqualTo(2)
    }

    @Test fun pusherFailsAfterTooManyMissingAcks() = runTest {
        val acks = MutableSharedFlow<ApkStatus>(extraBufferCapacity = 64)
        val sent = mutableMapOf<Int, Int>()
        val p = pusher(totalChunks = 1, acks = acks, sent = sent) // never acks
        val r = p.push()
        assertThat(r).isEqualTo(ApkPusher.Result.TIMED_OUT)
        assertThat(sent[0]).isEqualTo(ApkPusher.MAX_TRIES)
    }

    @Test fun pusherIgnoresAcksOfOtherSessions() = runTest {
        val acks = MutableSharedFlow<ApkStatus>(extraBufferCapacity = 64)
        val sent = mutableMapOf<Int, Int>()
        val p = pusher(totalChunks = 1, acks = acks, sent = sent, onSend = { acks.tryEmit(ApkStatus(8, ApkStatusCode.ACK, it)) })
        val r = p.push()
        assertThat(r).isEqualTo(ApkPusher.Result.TIMED_OUT)
    }

    @Test fun pusherStopsAtTheDeadline() = runTest {
        val acks = MutableSharedFlow<ApkStatus>(extraBufferCapacity = 64)
        val sent = mutableMapOf<Int, Int>()
        // The clock is read once at start, then once per ACK timeout: jump past the deadline there.
        var calls = 0
        val nowMs = { if (calls++ == 0) 0L else ApkPusher.DEADLINE_MS + 1 }
        val p = pusher(totalChunks = 1, acks = acks, sent = sent, nowMs = nowMs)
        val r = p.push()
        assertThat(r).isEqualTo(ApkPusher.Result.DEADLINE_EXCEEDED)
        assertThat(sent[0]).isEqualTo(1) // gave up at the deadline, before exhausting the retries
    }

    @Test fun pusherReportsSendAndReadFailures() = runTest {
        val acks = MutableSharedFlow<ApkStatus>(extraBufferCapacity = 64)
        val sent = mutableMapOf<Int, Int>()
        val failing = ApkPusher(
            totalChunks = 1, totalSize = ApkTransfer.CHUNK_SIZE.toLong(), sessionId = 7,
            loadChunk = { error("disk gone") }, send = { _, _ -> }, acks = acks,
        )
        assertThat(failing.push()).isEqualTo(ApkPusher.Result.READ_FAILED)
        val broken = ApkPusher(
            totalChunks = 1, totalSize = ApkTransfer.CHUNK_SIZE.toLong(), sessionId = 7,
            loadChunk = { chunk(0, ApkTransfer.CHUNK_SIZE) }, send = { _, _ -> error("data layer gone") }, acks = acks,
        )
        assertThat(broken.push()).isEqualTo(ApkPusher.Result.SEND_FAILED)
    }

    @Test fun messagePathsArePinnedAndUnderTheWatchManifestPrefix() {
        assertThat(ApkTransfer.PATH_CHUNK).isEqualTo("/fieldtick/apk_chunk")
        assertThat(ApkTransfer.PATH_STATUS).isEqualTo("/fieldtick/apk_status")
        // The watch's WearableListenerService filters on pathPrefix="/fieldtick".
        assertThat(ApkTransfer.PATH_CHUNK).startsWith(WearPaths.PREFIX + "/")
        assertThat(ApkTransfer.PATH_STATUS).startsWith(WearPaths.PREFIX + "/")
    }
}

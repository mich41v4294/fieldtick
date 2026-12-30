package app.fieldtick.group

import app.fieldtick.codec.Digests
import app.fieldtick.codec.Hex

/** Where a photo blob stands on this phone (see GROUP_MODE.md 14.2). */
enum class BlobStatus { UNKNOWN, NOT_REQUESTED, QUEUED, DOWNLOADING, READY, WAITING_FOR_UNMETERED, UNAVAILABLE, EVICTED, QUOTA, FAILED }

data class BlobState(val blobId: String, val status: BlobStatus, val receivedBytes: Long = 0, val totalBytes: Long = 0)

/** Counted against the per-outing or per-group photo quota. */
class BlobQuotaException(message: String) : IllegalStateException(message)

internal object BlobIds {
    /** Content-derived id: `hex(SHA-256(plaintext)[0..16))`. */
    fun of(plain: ByteArray): String = Hex.encode(Digests.sha256(plain).copyOf(16))
}

internal class BlobRef(val outing: OutingId, val sha256: ByteArray, val size: Int, val kind: Int)

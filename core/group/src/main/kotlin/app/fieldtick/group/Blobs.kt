package app.fieldtick.group

import app.fieldtick.codec.Hex
import java.security.MessageDigest

/** Where a photo blob stands on this phone (see GROUP_MODE.md 14.2). */
enum class BlobStatus { UNKNOWN, NOT_REQUESTED, QUEUED, DOWNLOADING, READY, WAITING_FOR_UNMETERED, UNAVAILABLE, EVICTED, QUOTA, FAILED }

data class BlobState(val blobId: String, val status: BlobStatus, val receivedBytes: Long = 0, val totalBytes: Long = 0)

/** Counted against the per-outing or per-group photo quota. */
class BlobQuotaException(message: String) : IllegalStateException(message)

internal object BlobIds {
    /** Content-derived id: `hex(SHA-256(plaintext)[0..16))`. */
    fun of(plain: ByteArray): String = Hex.encode(sha256(plain).copyOf(16))
    fun sha256(b: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(b)
}

internal class BlobRef(val outing: OutingId, val sha256: ByteArray, val size: Int, val kind: Int)

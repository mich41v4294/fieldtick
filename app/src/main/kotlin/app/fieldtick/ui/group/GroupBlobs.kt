package app.fieldtick.ui.group

import app.fieldtick.group.OutingId
import app.fieldtick.group.PhotoBlob
import app.fieldtick.model.coroutines.runCatchingCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import java.io.File

/** State of one blob (thumbnail or full photo) on this phone, in the UI's terms (GROUP_MODE.md 14.2). */
sealed interface BlobUiState {
    data object Unknown : BlobUiState
    data object Ready : BlobUiState
    data class Downloading(val received: Long, val total: Long) : BlobUiState {
        val fraction: Float get() = if (total <= 0) 0f else (received.toFloat() / total).coerceIn(0f, 1f)
    }
    data object Queued : BlobUiState
    /** Waits for Wi-Fi or a hotspot (a full photo is not sent over Nearby unless the user insists). */
    data object WaitingForUnmetered : BlobUiState
    data object Unavailable : BlobUiState
    /** Was cached and removed to free space: refetched only on request. */
    data object Evicted : BlobUiState
    data object QuotaReached : BlobUiState
}

/** The photo side of group mode as the app uses it; `CoreGroupBlobs` adapts `GroupRepository` (GROUP_MODE.md 14.2). */
interface GroupBlobApi {
    /** Stores [thumbnail] (and optionally [full]) for sending and returns the reference for `FindSnapshot.photoBlobs`. */
    suspend fun addPhoto(outing: OutingId, thumbnail: ByteArray, full: ByteArray?): PhotoBlob
    fun blobState(blobId: String): Flow<BlobUiState>
    /** Plaintext bytes of a ready blob. */
    suspend fun readBlob(blobId: String): ByteArray?
    /** "Get full photo". [allowMetered] = the user chose to use Nearby anyway. */
    suspend fun requestBlob(blobId: String, allowMetered: Boolean)
    suspend fun cancelBlob(blobId: String)
    /** Bytes of received photos kept on this phone (never in backups). */
    val cacheBytes: Flow<Long>
    suspend fun clearCache()
    val available: Boolean get() = true
}

/** Used until the core blob API is wired, and in previews: nothing is sent or shown. */
object NoGroupBlobs : GroupBlobApi {
    override suspend fun addPhoto(outing: OutingId, thumbnail: ByteArray, full: ByteArray?): PhotoBlob = throw UnsupportedOperationException()
    override fun blobState(blobId: String): Flow<BlobUiState> = flowOf(BlobUiState.Unknown)
    override suspend fun readBlob(blobId: String): ByteArray? = null
    override suspend fun requestBlob(blobId: String, allowMetered: Boolean) {}
    override suspend fun cancelBlob(blobId: String) {}
    override val cacheBytes: Flow<Long> = flowOf(0L)
    override suspend fun clearCache() {}
    override val available: Boolean get() = false
}

/**
 * Makes the small copy of a find photo that goes to the group: at most [MAX_EDGE_PX] px on the long edge and at most
 * [MAX_BYTES] bytes, JPEG, upright, with every trace of EXIF / GPS removed. [encode] is
 * `TripPhotoProcessor.prepare(file, maxEdgePx, quality)`, which does the decode, rotation, downscale and strip.
 */
class GroupThumbnailer(private val encode: (File, Int, Int) -> ByteArray?) {
    fun thumbnail(photo: File): ByteArray? {
        for (edge in EDGES) for (quality in QUALITIES) {
            val bytes = encode(photo, edge, quality) ?: return null
            if (bytes.size <= MAX_BYTES) return bytes
        }
        return null
    }

    /** The larger copy offered on request: 1600 px, quality 82, stripped (about 0.3 to 0.8 MB), within the 8 MB cap. */
    fun full(photo: File): ByteArray? = encode(photo, FULL_EDGE_PX, FULL_QUALITY)?.takeIf { it.size <= MAX_FULL_BYTES }

    companion object {
        const val MAX_EDGE_PX = 640
        const val MAX_BYTES = 60_000
        const val FULL_EDGE_PX = 1600
        const val FULL_QUALITY = 82
        const val MAX_FULL_BYTES = 8 * 1024 * 1024
        internal val EDGES = intArrayOf(MAX_EDGE_PX, 512, 400, 320)
        internal val QUALITIES = intArrayOf(78, 62, 48, 35)
    }
}

/**
 * Turns the photos of a find into `PhotoBlob` references (thumbnail + optional full copy). Idempotent: the blob ids
 * are content hashes, so the same photo yields the same reference; a small memo avoids re-encoding on every edit.
 */
class GroupPhotoSender(
    private val blobs: () -> GroupBlobApi,
    private val photoFile: (String) -> File?,
    private val thumbnailer: GroupThumbnailer,
    private val outing: () -> OutingId?,
) {
    private val memo = java.util.concurrent.ConcurrentHashMap<String, PhotoBlob>()

    /** References for [photoNames] (file names from `Find.photoPaths`); photos that cannot be encoded are skipped. */
    suspend fun blobsFor(photoNames: List<String>): List<PhotoBlob> {
        val api = blobs()
        val id = outing() ?: return emptyList()
        if (!api.available) return emptyList()
        val out = ArrayList<PhotoBlob>()
        for (name in photoNames.take(MAX_PHOTOS)) {
            memo[name]?.let { out += it; continue }
            val file = photoFile(name)?.takeIf { it.isFile } ?: continue
            val thumb = thumbnailer.thumbnail(file) ?: continue
            val ref = runCatchingCancellable { api.addPhoto(id, thumb, thumbnailer.full(file)) }.getOrNull() ?: continue
            memo[name] = ref
            out += ref
        }
        return out
    }

    private companion object { const val MAX_PHOTOS = 4 }
}

/**
 * Adapter over `GroupRepository` (the blob calls of GROUP_MODE.md 14.2). The cache size and "Clear cached photos" read
 * and drop the received blobs through the group store: the repository has no call for them.
 */
class CoreGroupBlobs(
    private val core: () -> app.fieldtick.group.GroupRepository?,
    private val store: () -> app.fieldtick.group.GroupStore? = { null },
) : GroupBlobApi {
    override val available: Boolean get() = core() != null

    override suspend fun addPhoto(outing: OutingId, thumbnail: ByteArray, full: ByteArray?): PhotoBlob =
        core()?.addPhoto(outing, thumbnail, full) ?: throw UnsupportedOperationException()

    override fun blobState(blobId: String): Flow<BlobUiState> =
        (core()?.blobState(blobId) ?: flowOf(app.fieldtick.group.BlobState(blobId, app.fieldtick.group.BlobStatus.UNKNOWN))).map { toUi(it) }

    override suspend fun readBlob(blobId: String): ByteArray? = core()?.readBlob(blobId)
    override suspend fun requestBlob(blobId: String, allowMetered: Boolean) { core()?.requestBlob(blobId, allowMetered) }
    override suspend fun cancelBlob(blobId: String) { core()?.cancelBlob(blobId) }

    /** Bytes of photos received from friends (own photos are not counted: they are not a cache). */
    override val cacheBytes: Flow<Long> = flow {
        while (true) {
            emit(receivedInfos().sumOf { it.received })
            kotlinx.coroutines.delay(5_000)
        }
    }

    override suspend fun clearCache() {
        val s = store() ?: return
        for (info in receivedInfos()) {
            s.dropBlobData(info.blobId)
            s.saveBlobInfo(info.copy(received = 0, complete = false, evicted = true))
        }
    }

    private suspend fun receivedInfos(): List<app.fieldtick.group.BlobInfo> {
        val s = store() ?: return emptyList()
        val groups = core()?.groups?.value.orEmpty()
        return groups.flatMap { g -> runCatchingCancellable { s.blobInfos(g.group.id) }.getOrDefault(emptyList()) }.filter { !it.own && !it.evicted && it.received > 0 }
    }

    companion object {
        fun toUi(s: app.fieldtick.group.BlobState): BlobUiState = when (s.status) {
            app.fieldtick.group.BlobStatus.READY -> BlobUiState.Ready
            app.fieldtick.group.BlobStatus.DOWNLOADING -> BlobUiState.Downloading(s.receivedBytes, s.totalBytes)
            app.fieldtick.group.BlobStatus.QUEUED -> BlobUiState.Queued
            app.fieldtick.group.BlobStatus.WAITING_FOR_UNMETERED -> BlobUiState.WaitingForUnmetered
            app.fieldtick.group.BlobStatus.UNAVAILABLE, app.fieldtick.group.BlobStatus.FAILED -> BlobUiState.Unavailable
            app.fieldtick.group.BlobStatus.EVICTED -> BlobUiState.Evicted
            app.fieldtick.group.BlobStatus.QUOTA -> BlobUiState.QuotaReached
            app.fieldtick.group.BlobStatus.UNKNOWN, app.fieldtick.group.BlobStatus.NOT_REQUESTED -> BlobUiState.Unknown
        }
    }
}

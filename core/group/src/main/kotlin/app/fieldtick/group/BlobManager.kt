package app.fieldtick.group

import app.fieldtick.codec.Digests
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map

/**
 * Photo blobs of shared finds (GROUP_MODE.md 14.2): own photos are stored by [addPhoto]; photos of friends are fetched chunk by chunk over
 * any link with `BlobRequest` / `BlobChunk`, resumable, verified against the hash in the `Find`, relayed to others, bounded by a per-outing
 * and a per-group quota with LRU eviction of received photos. Every method runs under the engine lock.
 */
internal class BlobManager(private val e: GroupEngine) {
    private val states = MutableStateFlow<Map<String, BlobState>>(emptyMap())
    /** User-asked blobs: id -> allowMetered. */
    private val wanted = HashMap<String, Boolean>()
    private val cancelled = HashSet<String>()
    /** blob id -> the session currently downloading it. */
    private val inflight = HashMap<String, Any>()
    /** Blobs that failed verification or that nobody has: not retried before this time. */
    private val retryAt = HashMap<String, Long>()
    private val missedBy = HashMap<Pair<Any, String>, Long>()

    private fun set(id: String, st: BlobState) { states.value = states.value + (id to st) }

    fun observe(id: String): Flow<BlobState> = flow {
        emit(stateNow(id))
        var last: BlobState? = null
        states.map { it[id] }.collect { s -> if (s != null && s != last) { last = s; emit(s) } }
    }

    private suspend fun stateNow(id: String): BlobState {
        states.value[id]?.let { return it }
        val info = e.store.blobInfo(id)
        val ref = e.rts.values.firstNotNullOfOrNull { it.blobRefs[id] }
        return when {
            info != null && info.complete -> BlobState(id, BlobStatus.READY, info.size, info.size)
            info != null && info.evicted -> BlobState(id, BlobStatus.EVICTED, 0, info.size)
            ref == null -> BlobState(id, BlobStatus.UNKNOWN)
            ref.kind == 1 && id !in wanted -> BlobState(id, BlobStatus.NOT_REQUESTED, 0, ref.size.toLong())
            else -> BlobState(id, BlobStatus.QUEUED, info?.received ?: 0, ref.size.toLong())
        }
    }

    /** Indexes the photo refs of a find (called for every FindMade / FindEdited that is applied or loaded). */
    fun index(rt: GroupRuntime, outing: OutingId, blobs: List<PhotoBlob>) {
        for (b in blobs) {
            if (b.size in 1..Limits.BLOB_THUMB_MAX && BLOB_ID.matches(b.blobId)) rt.blobRefs.putIfAbsent(b.blobId, BlobRef(outing, b.sha256, b.size, 0))
            val fid = b.fullBlobId; val fs = b.fullSha256
            if (fid != null && fs != null && b.fullSize in 1..Limits.BLOB_FULL_MAX && BLOB_ID.matches(fid)) rt.blobRefs.putIfAbsent(fid, BlobRef(outing, fs, b.fullSize, 1))
        }
    }

    // ------------------------------------------------------------------------------------------------ own photos

    suspend fun addPhoto(rt: GroupRuntime, outing: OutingId, thumb: ByteArray, full: ByteArray?): PhotoBlob {
        require(thumb.isNotEmpty() && thumb.size <= Limits.BLOB_THUMB_MAX) { "thumbnail must be 1..${Limits.BLOB_THUMB_MAX} bytes" }
        require(full == null || full.size in 1..Limits.BLOB_FULL_MAX) { "full photo must be 1..${Limits.BLOB_FULL_MAX} bytes" }
        val infos = e.store.blobInfos(rt.id).filter { it.outing == outing }
        val tid = BlobIds.of(thumb); val fid = full?.let { BlobIds.of(it) }
        var add = 0L
        if (infos.none { it.blobId == tid && it.complete }) add += thumb.size
        if (full != null && infos.none { it.blobId == fid && it.complete }) add += full.size
        val used = infos.filter { !it.evicted }.sumOf { it.received }
        if (used + add > Limits.BLOB_MAX_PER_OUTING) throw BlobQuotaException("this outing already holds ${used / 1024} kB of photos")
        storeOwn(rt, outing, tid, thumb, 0)
        if (full != null && fid != null) storeOwn(rt, outing, fid, full, 1)
        val pb = PhotoBlob(tid, Digests.sha256(thumb), thumb.size, fid, full?.let { Digests.sha256(it) }, full?.size ?: 0)
        index(rt, outing, listOf(pb))
        return pb
    }

    private suspend fun storeOwn(rt: GroupRuntime, outing: OutingId, id: String, bytes: ByteArray, kind: Int) {
        val have = e.store.blobInfo(id)
        // X10: the same photo added again (another outing or group) is re-registered with the outing it is added to now, not the old one:
        // quota and serving are per outing (the old outing's find still references it, and serving checks the find's own outing key)
        if (have != null && have.complete) { e.store.saveBlobInfo(BlobInfo(id, rt.id, outing, have.size, have.sha256, have.size, true, true, false, e.now(), have.kind)); set(id, BlobState(id, BlobStatus.READY, bytes.size.toLong(), bytes.size.toLong())); return }
        e.store.dropBlobData(id)
        e.store.saveBlobInfo(BlobInfo(id, rt.id, outing, bytes.size.toLong(), Digests.sha256(bytes), 0, false, true, false, e.now(), kind))
        e.store.appendBlob(id, 0, bytes)
        e.store.saveBlobInfo(BlobInfo(id, rt.id, outing, bytes.size.toLong(), Digests.sha256(bytes), bytes.size.toLong(), true, true, false, e.now(), kind))
        set(id, BlobState(id, BlobStatus.READY, bytes.size.toLong(), bytes.size.toLong()))
    }

    suspend fun read(id: String): ByteArray? {
        val info = e.store.blobInfo(id) ?: return null
        if (!info.complete) return null
        val b = e.store.readBlob(id, 0, info.size.toInt()) ?: return null
        if (b.size.toLong() != info.size) return null
        if (e.now() - info.lastUsedMs > 60_000) e.store.saveBlobInfo(info.copy(lastUsedMs = e.now()))
        return b
    }

    // ------------------------------------------------------------------------------------------------ user requests

    suspend fun request(id: String, allowMetered: Boolean) {
        val rt = e.rts.values.firstOrNull { it.blobRefs.containsKey(id) } ?: return
        val ref = rt.blobRefs.getValue(id)
        val info = e.store.blobInfo(id)
        if (info != null && info.complete) return
        if (info != null && info.evicted) e.store.saveBlobInfo(info.copy(received = 0, evicted = false))
        cancelled.remove(id); retryAt.remove(id)
        wanted[id] = allowMetered || wanted[id] == true
        set(id, BlobState(id, if (allowMetered || ref.kind == 0) BlobStatus.QUEUED else BlobStatus.WAITING_FOR_UNMETERED, info?.received ?: 0, ref.size.toLong()))
        e.links?.pokeBlobs()
    }

    suspend fun cancel(id: String) {
        wanted.remove(id); cancelled += id; inflight.remove(id)
        val info = e.store.blobInfo(id)
        if (info != null && !info.complete) { e.store.dropBlobData(id); e.store.saveBlobInfo(info.copy(received = 0)) }
        stateNow0(id)
    }

    private suspend fun stateNow0(id: String) { states.value = states.value - id; set(id, stateNow(id)) }

    // ------------------------------------------------------------------------------------------------ serving

    /** Answers a peer's request with the chunk at [offset], or "none". Returns the frame body. */
    /** [requesterScopes]: the scopes the requester listed in its summary (it holds their keys); null = no restriction (tests). */
    suspend fun serve(rt: GroupRuntime, blobId: String, offset: Long, requesterScopes: Set<String>? = null): ByteArray {
        val none = Bodies.blobChunk(blobId, offset, 2, 0, ByteArray(0))
        val ref = rt.blobRefs[blobId] ?: return none
        // group-orgs (16.5): only for an outing the requester holds the key of (a member outside the history window gets nothing)
        if (requesterScopes != null && ref.outing.hex !in requesterScopes) return none
        val info = e.store.blobInfo(blobId)
        if (info == null || !info.complete || info.size != ref.size.toLong() || offset % Limits.BLOB_CHUNK != 0L || offset >= info.size) return none
        val scope = ref.outing.hex
        val gen = rt.currentGen(scope) ?: return none
        val key = rt.key(scope, gen) ?: return none
        val plain = e.store.readBlob(blobId, offset, Limits.BLOB_CHUNK) ?: return none
        val last = offset + plain.size >= info.size
        // random 96-bit nonce per chunk (sent in front of the ciphertext): a relay serving the same chunk to several peers never seals twice under one nonce
        val nonce = e.crypto.random(12)
        val sealed = nonce + e.crypto.seal(e.kdf.blobKey(key), nonce, aad(blobId, offset, gen), plain)
        e.power.blobOut.addAndGet(plain.size.toLong())
        return Bodies.blobChunk(blobId, offset, if (last) 1 else 0, gen, sealed)
    }

    private fun aad(blobId: String, offset: Long, gen: Int) = ByteWriter().str(blobId).varint(offset).u32(gen).toByteArray()

    // ------------------------------------------------------------------------------------------------ fetching

    /** What a session asks next (a blob and the offset), or null. [unmetered]: the link is LAN / hotspot class. */
    suspend fun next(rt: GroupRuntime, session: Any, unmetered: Boolean): Pair<String, Long>? {
        val now = e.now()
        fun ok(id: String): Boolean = id !in inflight && (retryAt[id] ?: 0L) <= now && (missedBy[session to id] ?: 0L) <= now && id !in cancelled
        // 1. what the user asked for (full photos obey the metered policy)
        for ((id, allowMetered) in wanted.entries.toList()) {
            val ref = rt.blobRefs[id] ?: continue
            if (!ok(id)) continue
            if (ref.kind == 1 && !allowMetered && !unmetered) { set(id, BlobState(id, BlobStatus.WAITING_FOR_UNMETERED, 0, ref.size.toLong())); continue }
            start(rt, id, ref, session)?.let { return it }
        }
        // 2. thumbnails of the group's finds, newest outing first
        if (!e.settings.value.fetchThumbnails) return null
        val outings = rt.outings.values.sortedByDescending { it.startMs }.map { it.id }
        for (o in outings) for ((id, ref) in rt.blobRefs) {
            if (ref.kind != 0 || ref.outing != o || !ok(id)) continue
            val info = e.store.blobInfo(id)
            if (info != null && (info.complete || info.evicted)) continue
            start(rt, id, ref, session)?.let { return it }
        }
        return null
    }

    private suspend fun start(rt: GroupRuntime, id: String, ref: BlobRef, session: Any): Pair<String, Long>? {
        var info = e.store.blobInfo(id)
        if (info != null && info.complete) { wanted.remove(id); return null }
        val used = e.store.blobInfos(rt.id).filter { it.outing == ref.outing && !it.evicted && it.blobId != id }.sumOf { it.received }
        if (used + ref.size > Limits.BLOB_MAX_PER_OUTING) { set(id, BlobState(id, BlobStatus.QUOTA, 0, ref.size.toLong())); retryAt[id] = e.now() + 600_000; return null }
        if (info == null) {
            info = BlobInfo(id, rt.id, ref.outing, ref.size.toLong(), ref.sha256, 0, false, false, false, e.now(), ref.kind)
            e.store.saveBlobInfo(info)
        }
        inflight[id] = session
        set(id, BlobState(id, BlobStatus.DOWNLOADING, info.received, ref.size.toLong()))
        return id to info.received
    }

    /** The peer answered. Returns the next offset to request, or null when this blob is finished or the session should ask for something else. */
    suspend fun onChunk(rt: GroupRuntime, session: Any, c: Bodies.BlobChunk): Pair<String, Long>? {
        val id = c.blobId
        if (inflight[id] !== session) return null
        val ref = rt.blobRefs[id] ?: run { inflight.remove(id); return null }
        val info = e.store.blobInfo(id) ?: run { inflight.remove(id); return null }
        if (c.flags and 2 != 0) { // the peer does not hold it
            inflight.remove(id); missedBy[session to id] = e.now() + 120_000
            if (missedBy.size > 4000) missedBy.clear()
            set(id, BlobState(id, if (info.received > 0) BlobStatus.QUEUED else BlobStatus.UNAVAILABLE, info.received, ref.size.toLong()))
            return null
        }
        if (c.offset != info.received) { inflight.remove(id); return null }
        val scope = ref.outing.hex
        val key = rt.key(scope, c.gen)
        val plain = if (key == null || c.sealed.size < 12 + 16) null else e.crypto.open(e.kdf.blobKey(key), c.sealed.copyOf(12), aad(id, c.offset, c.gen), c.sealed.copyOfRange(12, c.sealed.size))
        if (plain == null || plain.isEmpty() || c.offset + plain.size > ref.size) {
            inflight.remove(id); retryAt[id] = e.now() + 60_000
            set(id, BlobState(id, BlobStatus.FAILED, info.received, ref.size.toLong())); return null
        }
        val got = e.store.appendBlob(id, c.offset, plain)
        e.power.blobIn.addAndGet(plain.size.toLong())
        val upd = info.copy(received = got, lastUsedMs = e.now())
        if (got < ref.size) {
            e.store.saveBlobInfo(upd)
            set(id, BlobState(id, BlobStatus.DOWNLOADING, got, ref.size.toLong()))
            return id to got
        }
        // complete: the hash of the whole thing must match the one in the Find
        inflight.remove(id)
        val all = e.store.readBlob(id, 0, ref.size)
        if (all == null || all.size != ref.size || !java.security.MessageDigest.isEqual(Digests.sha256(all), ref.sha256)) {
            e.store.dropBlobData(id); e.store.saveBlobInfo(info.copy(received = 0))
            retryAt[id] = e.now() + 600_000
            set(id, BlobState(id, BlobStatus.FAILED, 0, ref.size.toLong())); return null
        }
        e.store.saveBlobInfo(upd.copy(received = got, complete = true))
        wanted.remove(id)
        set(id, BlobState(id, BlobStatus.READY, got, got))
        enforceQuota(rt, keep = id)
        return null
    }

    /** A session went away: what it was downloading is free for the next one (the partial bytes stay and resume). */
    fun sessionClosed(session: Any) {
        val gone = inflight.filterValues { it === session }.keys.toList()
        for (id in gone) { inflight.remove(id); states.value[id]?.let { if (it.status == BlobStatus.DOWNLOADING) set(id, it.copy(status = BlobStatus.QUEUED)) } }
        missedBy.keys.removeAll { it.first === session }
    }

    /** Drops the least recently used received photos of the group above the quota (own photos never). */
    suspend fun enforceQuota(rt: GroupRuntime, keep: String? = null) {
        val infos = e.store.blobInfos(rt.id).filter { !it.evicted }
        var total = infos.sumOf { it.received }
        if (total <= e.config.blobQuotaBytes) return
        for (i in infos.filter { it.complete && !it.own && it.blobId != keep }.sortedBy { it.lastUsedMs }) {
            if (total <= e.config.blobQuotaBytes) break
            e.store.dropBlobData(i.blobId)
            e.store.saveBlobInfo(i.copy(received = 0, complete = false, evicted = true))
            set(i.blobId, BlobState(i.blobId, BlobStatus.EVICTED, 0, i.size))
            total -= i.received
        }
    }

    private companion object { val BLOB_ID = Regex("[0-9a-f]{1,64}") }
}

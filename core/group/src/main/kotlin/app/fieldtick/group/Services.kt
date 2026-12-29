package app.fieldtick.group

import app.fieldtick.model.Clock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf

/** Public keys of this install and the self-certifying member id. */
class Identity(val signPub: ByteArray, val agreePub: ByteArray) {
    val memberId: MemberId = MemberId.of(
        java.security.MessageDigest.getInstance("SHA-256").digest(signPub + agreePub).copyOf(16),
    )
}

/** A one-shot ECDH key pair (never stored). */
interface EphemeralKey {
    val pub: ByteArray
    fun agree(peerPub: ByteArray): ByteArray
}

/**
 * The only place cryptographic primitives appear. JVM tests use `JdkGroupCrypto`; production uses the Android
 * Keystore for the two private keys and the JCA for the rest (see `AndroidGroupCrypto` in `:core:data`).
 * Public keys are the 65-byte uncompressed P-256 point; signatures are raw 64-byte `r||s`; [seal] returns
 * `ciphertext||tag(16)`.
 */
interface GroupCrypto {
    fun identity(): Identity
    fun sign(data: ByteArray): ByteArray
    fun verify(pub: ByteArray, data: ByteArray, sig: ByteArray): Boolean
    fun agree(peerAgreePub: ByteArray): ByteArray
    fun ephemeral(): EphemeralKey
    fun hkdf(ikm: ByteArray, salt: ByteArray, info: ByteArray, len: Int): ByteArray
    fun seal(key: ByteArray, nonce: ByteArray, aad: ByteArray, plain: ByteArray): ByteArray

    /** null = authentication failure. */
    fun open(key: ByteArray, nonce: ByteArray, aad: ByteArray, cipher: ByteArray): ByteArray?
    fun random(n: Int): ByteArray

    /** Deletes the identity key pairs (restore purge, section 2.5). A new [identity] is generated lazily afterwards. */
    fun wipeIdentity() {}
}

/**
 * Persistence of the group state. Room implementation in `:core:data` (`RoomGroupStore`), `InMemoryGroupStore` in
 * testFixtures. The database must run with `synchronous=FULL`: the seq reservation is what keeps a crashed writer
 * from ever reusing a sequence number (and therefore a GCM nonce).
 */
interface GroupStore {
    suspend fun groups(): List<Group>
    suspend fun saveGroup(g: Group)
    suspend fun members(g: GroupId): List<Member>
    suspend fun upsertMember(g: GroupId, m: Member)

    /**
     * Roster members trusted outright (the creator's own entry, or the `JoinWelcome` roster): the root of the
     * deterministic roster fold. Written once per group; the derived [members] table is rebuilt from seed + events.
     */
    suspend fun saveSeed(g: GroupId, seed: List<Member>)
    suspend fun seed(g: GroupId): List<Member>
    suspend fun outings(g: GroupId): List<Outing>
    suspend fun saveOuting(o: Outing)

    /** Idempotent. Inserted, Duplicate (same bytes) or Conflict (same (stream, seq), different bytes). */
    suspend fun putEnvelope(e: Envelope): PutResult

    /** Reserves and returns one more seq (write-ahead). The engine itself uses [reserveSeqBlock]. */
    suspend fun nextSeq(stream: StreamId): Long

    /** Highest seq ever reserved for [stream] (0 if none), durable. */
    suspend fun seqReserved(stream: StreamId): Long

    /** Atomically raises the reserved high-water by [count] (or to at least [atLeast]) and returns the new value. */
    suspend fun reserveSeqBlock(stream: StreamId, count: Int, atLeast: Long = 0): Long

    /** Everything held (live, compacted or rejected): the `have` of every stream of [g]. Ranges a `SeqSkip` declares empty are NOT included (real events may exist elsewhere). */
    suspend fun versionVector(g: GroupId): VersionVector

    /** Live (not compacted, not rejected) envelopes with `from <= seq <= to`, ascending, at most [limit]. */
    suspend fun envelopes(stream: StreamId, from: Long, to: Long, limit: Int): List<Envelope>
    suspend fun streams(g: GroupId): List<StreamId>

    /** Live envelopes of [scope] whose type is in [types], ascending by (member, seq). */
    suspend fun envelopesByType(scope: String, types: Set<Int>): List<Envelope>

    /** Number of live envelopes of [type] written by [member] in [scope]. Override with a COUNT query: the default loads every payload. */
    suspend fun countLive(scope: String, member: MemberId, type: Int): Int = envelopesByType(scope, setOf(type)).count { it.writer == member }

    /** Drops the payload of `Fix` rows with `seq < below` of [stream] (row, hash and seq stay; counted in `have`). */
    suspend fun markCompacted(stream: StreamId, below: Long)
    suspend fun compactedBelow(stream: StreamId): Long

    /**
     * Deletes the compacted (payload-less) rows of [stream] with `seq <= upTo` and returns how many went (retention, section 4.6).
     * The engine records their seqs first, so they stay in its vector. Live and rejected rows are never touched.
     */
    suspend fun dropCompacted(stream: StreamId, upTo: Long): Int = 0

    /** Records a validly signed envelope that was refused for good (cap, cutoff, bad time...): counted in `have`, payload not kept. */
    suspend fun putRejected(e: Envelope)

    /** Turns every live row of [stream] with `seq > cutoff` into a rejected row (revoke purge). Returns the count. */
    suspend fun purgeAbove(stream: StreamId, cutoff: Long): Int

    suspend fun recordEquivocation(e: Envelope)
    suspend fun equivocations(g: GroupId): List<Envelope>

    suspend fun saveKey(g: GroupId, scope: String, gen: Int, key: ByteArray)
    suspend fun loadKey(g: GroupId, scope: String, gen: Int): ByteArray?
    suspend fun keyGens(g: GroupId, scope: String): List<Int>
    suspend fun deleteKeys(g: GroupId, scope: String)

    /** Hybrid-clock high-water (durable, reserved ahead) used as presence `pSeq` so it is monotone across restarts. */
    suspend fun loadHlc(): Long
    suspend fun saveHlc(value: Long)

    // ---- projections (rebuildable from the events) ----
    suspend fun putTrackPoints(o: OutingId, points: List<TrackPoint>)
    suspend fun trackPoints(o: OutingId, m: MemberId): List<TrackPoint>
    suspend fun deleteTrackPoints(o: OutingId, m: MemberId? = null)

    /** Removes the points of [m] with `from <= seq <= to` (synthetic points of a track summary). */
    suspend fun deleteTrackPointRange(o: OutingId, m: MemberId, from: Long, to: Long) {
        val keep = trackPoints(o, m).filter { it.seq !in from..to }
        deleteTrackPoints(o, m); if (keep.isNotEmpty()) putTrackPoints(o, keep)
    }
    fun observeTrack(o: OutingId, m: MemberId): Flow<List<TrackPoint>>
    suspend fun upsertFind(f: GroupFind)
    suspend fun finds(o: OutingId): List<GroupFind>
    suspend fun deleteFinds(o: OutingId, m: MemberId? = null)
    suspend fun setSavedFind(findUuid: String, localFindId: Long?)
    fun observeFinds(o: OutingId): Flow<List<GroupFind>>

    /** Grow-only: a cell keeps the smallest (firstMs, member). */
    suspend fun addCoverage(o: OutingId, gridId: String, cells: LongArray, m: MemberId, firstMs: Long)
    suspend fun coverage(o: OutingId, gridId: String): Map<Long, MemberId>
    suspend fun deleteCoverage(o: OutingId, m: MemberId? = null)
    suspend fun saveSweep(o: OutingId, s: SweepState?)
    suspend fun sweep(o: OutingId): SweepState?

    // ---- round 2: small durable state and photo blobs (defaults keep older fakes compiling) ----
    /** Small per-group durable values (rekeyed departures, presence high-water, late admits). */
    suspend fun loadKv(g: GroupId, key: String): ByteArray? = null
    suspend fun saveKv(g: GroupId, key: String, value: ByteArray) {}

    suspend fun blobInfo(blobId: String): BlobInfo? = null
    suspend fun saveBlobInfo(info: BlobInfo) {}
    suspend fun blobInfos(g: GroupId): List<BlobInfo> = emptyList()

    /** Appends [bytes] at [offset] (must equal the bytes received so far); returns the new received size. */
    suspend fun appendBlob(blobId: String, offset: Long, bytes: ByteArray): Long = throw UnsupportedOperationException("no blob storage")

    /** Plaintext bytes [offset, offset + len) of a stored blob, or null. */
    suspend fun readBlob(blobId: String, offset: Long, len: Int): ByteArray? = null

    /** Drops the bytes of a blob (eviction, cancelled or corrupt download); the info row is kept with the given state. */
    suspend fun dropBlobData(blobId: String) {}

    /** Removes every row, key and counter of the group (user "delete group"). Sessions are not touched. */
    suspend fun deleteGroup(g: GroupId)

    /** Restore/identity-loss purge: drops all group state of this install. */
    suspend fun wipeAll()
}

/** The facade the UI and the app use. */
interface GroupRepository {
    val groups: StateFlow<List<GroupSummary>>
    fun outing(id: OutingId): Flow<OutingSnapshot>
    val presence: StateFlow<Map<MemberId, Presence>>
    val syncStatus: StateFlow<SyncStatus>

    suspend fun createGroup(name: String): Group
    fun beginInvite(group: GroupId): InviteSession
    suspend fun joinFromQr(payload: String): JoinSession
    suspend fun startOuting(group: GroupId, name: String): Outing
    suspend fun joinOuting(id: OutingId, mySessionUuid: String?)
    suspend fun leaveOuting(id: OutingId)
    suspend fun setSharing(sharing: SharingState)
    suspend fun removeMember(group: GroupId, member: MemberId)
    suspend fun leaveGroup(group: GroupId)
    suspend fun dissolve(group: GroupId)
    suspend fun keepFind(id: GroupFindId): Long

    // ---- additions (all with defaults so existing fakes keep compiling) ----
    /** Joins with the typed 8-character code (SPAKE2). */
    suspend fun joinFromCode(code: String): JoinSession = joinFromQr(code)

    /** Display name and colour of this install, sent in `JoinRequest` and `MemberProfile`. */
    suspend fun setProfile(name: String, colourArgb: Int) {}
    val profile: StateFlow<Profile> get() = MutableStateFlow(Profile("", 0))

    val sharing: StateFlow<SharingState> get() = MutableStateFlow(SharingState.ON)

    /** Members of [group] (all states), with `lastHeardMs`. */
    fun members(group: GroupId): Flow<List<Member>> = emptyFlow()

    /** Who was endorsed by [member] ("Alex also added Jana"), for the organizer's revoke screen. */
    suspend fun endorsedBy(group: GroupId, member: MemberId): List<Member> = emptyList()

    /** True for the organizer when a member left and the keys were not rotated yet. */
    fun rekeyNeeded(group: GroupId): Flow<Boolean> = flowOf(false)
    suspend fun rekey(group: GroupId) {}

    /**
     * Members admitted only through an endorsement chain that runs through a removed member and that the organizer has not confirmed:
     * they are on the roster but receive no keys. The organizer shows them as "added by a removed member" with Remove / Confirm.
     */
    fun suspectMembers(group: GroupId): Flow<Set<MemberId>> = flowOf(emptySet())

    /** Organizer: vouch for a suspect member (writes an endorsement of the organizer's own); the keys are granted afterwards. */
    suspend fun confirmMember(group: GroupId, member: MemberId) {}

    /** Members that were caught writing two different events for the same seq (evidence kept). */
    fun equivocators(group: GroupId): Flow<Set<MemberId>> = flowOf(emptySet())

    /** The running outing this phone participates in, if any. */
    val activeOuting: StateFlow<Outing?> get() = MutableStateFlow(null)

    /** Member alarms received (newest last), for notifications. */
    val memberAlarms: Flow<GroupAlarm> get() = emptyFlow()

    /** Coverage contract for the coverage helper. */
    val coverage: CoverageBridge get() = NoCoverage

    /** The current sweep plan of the active outing and its split. */
    val sweep: StateFlow<SweepState?> get() = MutableStateFlow(null)
    /** Every plan of the active outing by plan id, each with its own claims and acceptances (`sweep` is the newest). */
    val sweepPlans: StateFlow<Map<String, SweepState>> get() = MutableStateFlow(emptyMap())

    /** @throws SweepPlanTooDetailedException when the plan does not fit even compressed and split. */
    suspend fun publishSweepPlan(plan: SweepPlan) {}

    /** Consent to a proposed plan (or refusal): the split is computed over the proposer and the members who accepted. */
    suspend fun acceptSweepPlan(planId: String, accept: Boolean) {}
    suspend fun claimSweepLine(planId: String, line: Int, claim: Boolean) {}

    /** Live status of each attached transport (permissions missing, Play services missing, Bluetooth off...). */
    val transports: StateFlow<Map<TransportId, TransportStatus>> get() = MutableStateFlow(emptyMap())

    /** Sets [Capabilities.ALLOWS_PUBLIC_SHARING] in the signed profile (default off). */
    suspend fun setAllowsPublicSharing(allow: Boolean) {}

    /** Call with true while the Group screen is visible: a light control-scope sync (so "outing started" reaches phones that are not in an outing). */
    fun setControlSyncWanted(wanted: Boolean) {}

    // ---- photo blobs (GROUP_MODE.md 14.2) ----
    /** Stores a photo's thumbnail (and optionally the full photo) and returns the reference to put into [FindSnapshot.photoBlobs]. */
    suspend fun addPhoto(outing: OutingId, thumbnail: ByteArray, full: ByteArray? = null): PhotoBlob = throw UnsupportedOperationException("photo sharing is not available")
    fun blobState(blobId: String): Flow<BlobState> = flowOf(BlobState(blobId, BlobStatus.UNKNOWN))

    /** The bytes of a READY blob (and marks it recently used), else null. */
    suspend fun readBlob(blobId: String): ByteArray? = null

    /** Asks the group for a blob (full photo). Without [allowMetered] it waits for a LAN/hotspot link. */
    suspend fun requestBlob(blobId: String, allowMetered: Boolean = false) {}
    suspend fun cancelBlob(blobId: String) {}

    /** Per-transport counters for the debug power panel (GROUP_MODE.md 14.3). */
    val powerStats: StateFlow<GroupPowerStats> get() = MutableStateFlow(GroupPowerStats())
    fun resetPowerStats() {}

    /** Frees stored fixes that a track summary covers (user "Free space"). */
    suspend fun compact(outing: OutingId) {}

    // ---- group-orgs: several organizers (GROUP_MODE.md 16) ----
    /** Any organizer: make an active member an organizer too. */
    suspend fun promote(group: GroupId, member: MemberId) {}

    /** Any organizer: an organizer goes back to member (itself included, "step down"). @throws LastOrganizerException for the last one. */
    suspend fun demote(group: GroupId, member: MemberId) {}

    /** "Make [member] organizer and step down", one action: promote, then step down (the group is never without an organizer). */
    suspend fun handOver(group: GroupId, member: MemberId) {}

    /** Any organizer: end a running outing for everyone (it does not have to take part in it). */
    suspend fun endOutingForEveryone(id: OutingId) {}
}

/** The last organizer of a group with other members cannot leave (or step down): it can dissolve or hand over first (16.1). */
class LastOrganizerException : IllegalStateException("the last organizer cannot leave or step down; hand over or dissolve first")

/**
 * What a new member may read of the group's past (history sharing, GROUP_MODE.md 16.5). Outings running when it joins are always
 * shared; the choice decides the outings that already ended.
 */
sealed interface HistoryShare {
    /** Only outings from now on. */
    data object None : HistoryShare
    /** Outings that ran during the last [days] days. */
    data class Days(val days: Int) : HistoryShare
    /** The [count] most recent outings. */
    data class Outings(val count: Int) : HistoryShare
    /** Every outing this phone holds. */
    data object All : HistoryShare
}

data class Profile(val name: String, val colourArgb: Int)

data class GroupSummary(
    val group: Group, val members: List<Member>, val activeOuting: Outing?, val pastOutings: List<Outing> = emptyList(),
    /**
     * This phone left (or dissolved) the group and still holds the control key and a minimal link until a peer has the event or the
     * linger time ([GroupConfig.leaveLingerMs]) is over. Deleting the group's data now would lose the event before anyone has it.
     */
    val leaving: Boolean = false,
    /** No longer a working group here: the leave or dissolve was handed on (keys dropped), or this phone was removed. */
    val left: Boolean = false,
    /**
     * This phone is an active member of a working group right now (round 2): not left, not leaving, not removed, not dissolved, and on
     * its own roster as ACTIVE. The one flag to decide whether the group is a working group or a past one.
     */
    val active: Boolean = false,
    /**
     * Every outing of the group running here, oldest first (round 2): a group can split and run two outings at once in different
     * places. [activeOuting] is the one this phone takes part in, else the newest.
     */
    val runningOutings: List<Outing> = emptyList(),
) {
    val memberCount: Int get() = members.count { it.state == MemberState.ACTIVE }
}

data class MemberSync(val member: MemberId, val complete: Boolean, val missingEvents: Long, val linked: Boolean, val lastHeardMs: Long?)

data class LinkInfo(val link: LinkId, val transport: TransportId, val peer: MemberId?, val group: GroupId?, val state: String)

/** Links, per-member "complete/incomplete", queue and last sync (section 6.4). */
data class SyncStatus(
    val links: List<LinkInfo> = emptyList(),
    val members: List<MemberSync> = emptyList(),
    val queued: Int = 0,
    val lastSyncMs: Long? = null,
) {
    val syncedMembers: Int get() = members.count { it.complete }
}

data class OutingSnapshot(
    val outing: Outing, val members: List<Member>, val presence: Map<MemberId, Presence>,
    val tracks: Map<MemberId, List<TrackPoint>>, val finds: List<GroupFind>, val sync: SyncStatus,
    val alarms: List<GroupAlarm> = emptyList(), val equivocators: Set<MemberId> = emptySet(),
    /** Who is on this outing right now (started or joined it and has not left it): the same rule as discovery duty (3.6). */
    val participants: Set<MemberId> = emptySet(),
    /** Who took part at any time (started it, joined it or wrote into it), for Records chips and per-outing counts. */
    val everParticipants: Set<MemberId> = emptySet(),
)

sealed interface InviteState {
    data object Waiting : InviteState
    data class Request(val name: String, val colourArgb: Int, val confirmationCode: String) : InviteState
    data class Approved(val member: MemberId) : InviteState
    data object Declined : InviteState
    data object Expired : InviteState
    /**
     * No longer emitted: three failed typed-code attempts void only the typed code ([InviteSession.typedCodeVoided]) while the invite
     * keeps waiting for the QR path. Kept so existing `when` branches compile.
     */
    data object Voided : InviteState
    data class Failed(val reason: String) : InviteState
}

interface InviteSession {
    /** `ft-grp1:` + base64url, for the QR. */
    val payload: String
    /** 8-character typed code (Crockford base32), displayed as `XXXX-XXXX`. */
    val code: String
    val expiresAtMs: Long
    val state: StateFlow<InviteState>
    /** True once three failed typed-code attempts voided the typed code; the QR of the same invite still works. */
    val typedCodeVoided: StateFlow<Boolean> get() = MutableStateFlow(false)
    /**
     * The name of the last approved joiner whose phone never confirmed the Welcome (it refused it, or the link went first); the invite
     * is waiting again. Null until that happens, and again once a new request comes in.
     */
    val joinNotCompleted: StateFlow<String?> get() = MutableStateFlow(null)
    /**
     * Approve the shown request, sharing [history] of the group's past with the new member (16.5); [approve] shares none. Only an
     * organizer shares history from before now (group-decisions): for anybody else [history] counts as [HistoryShare.None], and every
     * phone judges the endorsement the same way. Running outings are always shared.
     */
    fun approve(history: HistoryShare) { approve() }
    fun approve()
    fun decline()
    fun close()
}

sealed interface JoinState {
    data object Searching : JoinState
    data object Connecting : JoinState
    data class WaitingForApproval(val confirmationCode: String) : JoinState
    data class Joined(val group: GroupId) : JoinState
    data object Declined : JoinState
    data class Failed(val reason: JoinFailure) : JoinState
}

/** [VERSION] (group-decisions): the two phones run group protocols that do not work together (both need the same app version). */
enum class JoinFailure { INVALID_CODE, EXPIRED, NOT_FOUND, TIMEOUT, REJECTED, GROUP_FULL, ALREADY_MEMBER, PROTOCOL, VERSION }

interface JoinSession {
    val state: StateFlow<JoinState>
    fun close()
}

/** Called by the app side. Everything the survey produces flows in through here. */
interface GroupFeed {
    fun onFix(fix: app.fieldtick.model.GeoFix, doseMicroSvH: Double?, cps: Double?)
    fun onFind(find: FindSnapshot)
    fun onFindEdited(find: FindSnapshot)
    fun onFindDeleted(uuid: String)
    fun onAlarm(level: app.fieldtick.model.AlarmLevel, text: String, doseMicroSvH: Double?, at: app.fieldtick.model.GeoFix?)
    fun onCoverage(gridId: String, cells: LongArray)

    /** Optional extras (battery, detector connected); default no-ops. */
    fun onDeviceState(batteryPct: Int?, detectorLinked: Boolean) {}
}

/** Attached to `RadiacodeService`. */
interface GroupHost {
    fun attach(scope: CoroutineScope, transports: List<GroupTransport>, clock: Clock)
    suspend fun detach()

    /** True while an outing is active and sharing. */
    val needsLocation: Boolean
}

/** Metadata of one stored photo blob ([kind] 0 thumbnail, 1 full photo). Bytes live in the store, [received] counts the contiguous prefix. */
class BlobInfo(
    val blobId: String, val group: GroupId, val outing: OutingId, val size: Long, val sha256: ByteArray,
    val received: Long, val complete: Boolean, val own: Boolean, val evicted: Boolean, val lastUsedMs: Long, val kind: Int,
) {
    fun copy(received: Long = this.received, complete: Boolean = this.complete, evicted: Boolean = this.evicted, lastUsedMs: Long = this.lastUsedMs) =
        BlobInfo(blobId, group, outing, size, sha256, received, complete, own, evicted, lastUsedMs, kind)
}

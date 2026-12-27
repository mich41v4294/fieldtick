package app.fieldtick.group

/** 16-byte member identity: `SHA-256(signPub65 || agreePub65)[0..16)`, 32 lowercase hex characters. */
@JvmInline
value class MemberId(val hex: String) {
    init { require(hex.length == 32 && hex.all { it in '0'..'9' || it in 'a'..'f' }) { "bad member id" } }
    fun bytes(): ByteArray = Hex.decode(hex)
    override fun toString(): String = hex

    companion object {
        fun of(bytes: ByteArray): MemberId { require(bytes.size == 16); return MemberId(Hex.encode(bytes)) }
    }
}

@JvmInline
value class GroupId(val hex: String) {
    init { require(hex.length == 32 && hex.all { it in '0'..'9' || it in 'a'..'f' }) { "bad group id" } }
    fun bytes(): ByteArray = Hex.decode(hex)
    override fun toString(): String = hex

    companion object {
        fun of(bytes: ByteArray): GroupId { require(bytes.size == 16); return GroupId(Hex.encode(bytes)) }
    }
}

@JvmInline
value class OutingId(val hex: String) {
    init { require(hex.length == 32 && hex.all { it in '0'..'9' || it in 'a'..'f' }) { "bad outing id" } }
    fun bytes(): ByteArray = Hex.decode(hex)
    override fun toString(): String = hex

    companion object {
        fun of(bytes: ByteArray): OutingId { require(bytes.size == 16); return OutingId(Hex.encode(bytes)) }
    }
}

/** Stable uuid of a shared find (the UUID string of the local find, lowercase, 36 chars) as used by the UI. */
@JvmInline
value class GroupFindId(val findUuid: String)

/** One writer's append-only log within one scope. [scope] is `GroupId.hex` (control) or `OutingId.hex`. */
data class StreamId(val scope: String, val member: MemberId)

enum class Role { ORGANIZER, MEMBER }
enum class MemberState { ACTIVE, LEFT, REVOKED }

/** A roster entry. [signPub] / [agreePub] are the 65-byte uncompressed P-256 points. */
data class Member(
    val id: MemberId,
    val signPub: ByteArray,
    val agreePub: ByteArray,
    val name: String,
    val colourArgb: Int,
    val role: Role,
    val state: MemberState,
    val clockOffsetMs: Long = 0,
    val lastHeardMs: Long? = null,
    /** Bitmap from the signed profile, see [Capabilities]. */
    val capabilities: Int = 0,
) {
    val allowsPublicSharing: Boolean get() = capabilities and Capabilities.ALLOWS_PUBLIC_SHARING != 0

    override fun equals(other: Any?): Boolean = other is Member && id == other.id && name == other.name &&
        colourArgb == other.colourArgb && role == other.role && state == other.state &&
        signPub.contentEquals(other.signPub) && agreePub.contentEquals(other.agreePub) &&
        clockOffsetMs == other.clockOffsetMs && lastHeardMs == other.lastHeardMs && capabilities == other.capabilities

    override fun hashCode(): Int = id.hashCode() * 31 + name.hashCode()
    override fun toString(): String = "Member($id, $name, $role, $state)"
}

data class Group(
    val id: GroupId, val name: String, val me: MemberId, val organizer: MemberId,
    val controlGen: Int, val createdAtMs: Long, val dissolved: Boolean = false,
)

enum class OutingState { ACTIVE, ENDED }

data class Outing(
    val id: OutingId, val group: GroupId, val name: String, val startMs: Long, val endMs: Long?,
    val startedBy: MemberId, val gen: Int, val state: OutingState,
    val mySessionUuid: String? = null,
    /** This phone joined the outing (shares position and finds, writes `OutingLeave` on leaving). */
    val participating: Boolean = false,
)

/** Result of [GroupStore.putEnvelope]. */
enum class PutResult { Inserted, Duplicate, Conflict }

/**
 * A signed, encrypted, relayable record. [bytes] is the exact wire form (what is stored and forwarded). Compacted
 * rows (payload dropped, still counted in the version vector) are never returned as an [Envelope].
 * [kind]: 0 event, 1 key material (body not group-key encrypted: KeyUpdate, KeyGrant).
 */
class Envelope(
    val group: GroupId, val scope: String, val gen: Int, val writer: MemberId,
    val seq: Long, val type: Int, val hlcMs: Long, val bytes: ByteArray,
    val kind: Int = 0,
) {
    val stream: StreamId get() = StreamId(scope, writer)

    /** Short content hash used to detect equivocation (same stream and seq, different bytes). */
    val hash: ByteArray by lazy(LazyThreadSafetyMode.NONE) {
        java.security.MessageDigest.getInstance("SHA-256").digest(bytes).copyOf(8)
    }

    override fun equals(other: Any?): Boolean =
        other is Envelope && scope == other.scope && writer == other.writer && seq == other.seq && bytes.contentEquals(other.bytes)

    override fun hashCode(): Int = (scope.hashCode() * 31 + writer.hashCode()) * 31 + seq.toInt()
    override fun toString(): String = "Envelope($scope/$writer#$seq type=$type gen=$gen)"
}

/** Last position of a member (live channel, not stored). Staleness is judged by [lastHeardMs] (receive time). */
data class Presence(
    val member: MemberId, val pSeq: Long, val tMs: Long, val lat: Double, val lon: Double,
    val accM: Float, val speedMps: Float?, val headingDeg: Float?, val doseMicroSvH: Double?, val batteryPct: Int?,
    val lastHeardMs: Long,
    val linkedDetector: Boolean = false,
    val sharing: SharingState = SharingState.ON,
)

/** Bits of `MemberProfile.capabilities`. */
object Capabilities {
    const val HAS_DETECTOR = 1
    const val CAN_SHARE_THUMBS = 2
    /** The member allows their finds/tracks to be shared publicly (e.g. to a community map) from group sessions. Default off. */
    const val ALLOWS_PUBLIC_SHARING = 4
}

enum class SharingState { ON, GHOST }

/** A durable fix of a member's track (projection of `Fix` events). */
data class TrackPoint(
    val member: MemberId, val seq: Long, val tMs: Long, val latE7: Int, val lonE7: Int, val accDm: Int,
    val doseNSvH: Long? = null, val cps: Long? = null,
) {
    val lat: Double get() = latE7 / 1e7
    val lon: Double get() = lonE7 / 1e7
}

/**
 * A photo reference of a shared find: the thumbnail ([blobId], [sha256], [size]: at most 640 px and 60 KB, EXIF stripped by the app)
 * and optionally the full photo ([fullBlobId], at most 8 MB, fetched only on request). Ids are `hex(SHA-256(plaintext)[0..16))`.
 */
data class PhotoBlob(
    val blobId: String, val sha256: ByteArray, val size: Int,
    val fullBlobId: String? = null, val fullSha256: ByteArray? = null, val fullSize: Int = 0,
) {
    override fun equals(other: Any?) = other is PhotoBlob && blobId == other.blobId && sha256.contentEquals(other.sha256) && size == other.size &&
        fullBlobId == other.fullBlobId && (fullSha256 == null && other.fullSha256 == null || fullSha256 != null && other.fullSha256 != null && fullSha256.contentEquals(other.fullSha256)) && fullSize == other.fullSize
    override fun hashCode() = blobId.hashCode()
}

/** Projection of one shared find (folded from Find, FindEdit, FindDelete in the owner's seq order). */
data class GroupFind(
    val findUuid: String, val outing: OutingId, val member: MemberId, val tMs: Long,
    val latE7: Int?, val lonE7: Int?, val accDm: Int,
    val name: String, val note: String,
    val peakDoseNSvH: Long, val peakCps: Long, val ratioMilli: Int?, val band: Int,
    val photoBlobs: List<PhotoBlob> = emptyList(),
    val deleted: Boolean = false,
    /** Local id of the user's own find created by "Keep", or null. */
    val savedFindId: Long? = null,
    /**
     * The owner marked the find Public (signed `Find`/`FindEdit` flag, latest by seq). A friend's find may go to a public
     * destination only when this is true AND the owner's profile allows public sharing; false for finds from v2 peers.
     */
    val publishable: Boolean = false,
) {
    val id: GroupFindId get() = GroupFindId(findUuid)
    val lat: Double? get() = latE7?.let { it / 1e7 }
    val lon: Double? get() = lonE7?.let { it / 1e7 }
}

/** Rules of sharing own finds with an outing, shared by the engine and the app's confirmation (section 15.2). */
object FindSharing {
    /**
     * A find counts as "made during the outing" when its time is at most this much before the outing's start. Automatic sharing only
     * sends such finds; an explicit bulk choice that would send older ones asks first. group-orgs (e2e E2E-13): it used to be a whole
     * hour, so finds of an outing that had ended 25 minutes earlier went to the next one without the "share older finds?" question.
     * The start is the starter's wall clock: [madeDuringOuting] takes the starter's measured clock offset, so 2 minutes only has to
     * cover what the offset estimate misses.
     */
    const val OUTING_SLACK_MS = 120_000L

    /**
     * [starterAheadMs]: how far the starter's clock runs ahead of this phone's (the median heartbeat offset, 4.8; 0 for my own outing
     * or when unknown). The outing's start on this phone's clock is `outingStartMs - starterAheadMs`.
     */
    fun madeDuringOuting(findMs: Long, outingStartMs: Long, starterAheadMs: Long = 0L): Boolean =
        findMs >= outingStartMs - starterAheadMs - OUTING_SLACK_MS
}

/** What the app passes to [GroupFeed] for a find (plain data, so `:core:group` stays free of Room types). */
data class FindSnapshot(
    val uuid: String, val tMs: Long, val lat: Double?, val lon: Double?, val accM: Float,
    val name: String, val note: String,
    val peakDoseNSvH: Long, val peakCps: Long, val ratio: Double?, val bandCode: Int,
    val photoBlobs: List<PhotoBlob> = emptyList(),
    /** Finds marked private are never shared. */
    val isPrivate: Boolean = false,
    /** Visibility Public: friends may pass the find on to public destinations (if my profile allows public sharing too). */
    val publishable: Boolean = false,
    /**
     * The user just chose Group or Public for this find: [GroupFeed.onFindEdited] shares a not yet shared find even when
     * automatic sharing is off (an explicit choice beats the automatic default). False for renames, notes and photos.
     */
    val shareExplicitly: Boolean = false,
)

enum class AlarmKind { DOSE, RATIO, HOTSPOT }

/** A member's alarm as shown to the others (projection of `Alarm` events, newest first). */
data class GroupAlarm(
    val member: MemberId, val outing: OutingId, val seq: Long, val level: Int, val tMs: Long,
    val latE7: Int?, val lonE7: Int?, val doseNSvH: Long, val kind: AlarmKind, val cleared: Boolean = false,
)

/** Hex helpers (kept here to keep the module dependency free). */
object Hex {
    private const val DIGITS = "0123456789abcdef"
    fun encode(b: ByteArray): String {
        val sb = StringBuilder(b.size * 2)
        for (x in b) { sb.append(DIGITS[(x.toInt() shr 4) and 15]); sb.append(DIGITS[x.toInt() and 15]) }
        return sb.toString()
    }
    fun decode(s: String): ByteArray {
        require(s.length % 2 == 0) { "odd hex" }
        return ByteArray(s.length / 2) { ((digit(s[it * 2]) shl 4) or digit(s[it * 2 + 1])).toByte() }
    }
    private fun digit(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> throw IllegalArgumentException("bad hex")
    }
}

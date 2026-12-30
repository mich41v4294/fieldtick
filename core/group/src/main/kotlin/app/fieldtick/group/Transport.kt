package app.fieldtick.group

import app.fieldtick.codec.Hex
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

enum class TransportId { NEARBY, LAN, AWARE, SIM }
enum class BandwidthClass { LOW, MEDIUM, HIGH }
/** [ALONE]: nobody linked for more than 10 minutes: advertise continuously, discover 8 s on / 52 s off. */
enum class DutyMode { IDLE, LOW_POWER_ADVERTISE, DISCOVER_BURST, DISCOVER_DUTY, ALONE, FULL }

data class TransportCaps(val maxFrameBytes: Int, val lowPowerCapable: Boolean, val bandwidthClass: BandwidthClass)

/** An 8-byte rotating group tag (section 3.2): `HMAC(CK, "hint"||bucket)[0..8)`. Equality is by content. */
class GroupHint(val bytes: ByteArray) {
    init { require(bytes.size == SIZE) { "hint must be $SIZE bytes" } }
    override fun equals(other: Any?) = other is GroupHint && bytes.contentEquals(other.bytes)
    override fun hashCode() = bytes.contentHashCode()
    override fun toString() = Hex.encode(bytes)
    companion object { const val SIZE = 8 }
}

/** A discovered endpoint, opaque to the core: [id] is whatever the transport needs to dial it. */
data class PeerRef(val transport: TransportId, val id: String, val label: String? = null)

@JvmInline
value class LinkId(val value: String)

/**
 * What this phone advertises: [hint] tag of the primary group, [memberHint] = `HMAC(CK, "mh"||memberId||bucket)[0..4)`,
 * [lanPort] for transports that listen (null otherwise).
 */
data class LocalAdvert(val hint: GroupHint, val memberHint: ByteArray, val lanPort: Int? = null) {
    override fun equals(other: Any?) = other is LocalAdvert && hint == other.hint && memberHint.contentEquals(other.memberHint) && lanPort == other.lanPort
    override fun hashCode() = hint.hashCode() * 31 + memberHint.contentHashCode()
}

sealed interface TransportEvent {
    data class PeerFound(val peer: PeerRef, val hint: GroupHint, val memberHint: ByteArray) : TransportEvent {
        override fun equals(other: Any?) = other is PeerFound && peer == other.peer && hint == other.hint && memberHint.contentEquals(other.memberHint)
        override fun hashCode() = peer.hashCode() * 31 + hint.hashCode()
    }
    data class LinkUp(val link: LinkId, val peer: PeerRef, val incoming: Boolean, val authDigits: String?) : TransportEvent
    data class Frame(val link: LinkId, val bytes: ByteArray) : TransportEvent {
        override fun equals(other: Any?) = other is Frame && link == other.link && bytes.contentEquals(other.bytes)
        override fun hashCode() = link.hashCode() * 31 + bytes.contentHashCode()
    }
    data class LinkDown(val link: LinkId, val reason: String) : TransportEvent
}

/**
 * Delivers opaque byte frames between links and knows nothing about groups, keys or events. Frames are delivered at
 * most once per receipt, may be reordered and lost when a link dies; a transport never parses frames and never
 * retries beyond reconnecting; [send] must not block its caller more than 5 s and never throws for peer failures.
 */
interface GroupTransport {
    val id: TransportId
    val capabilities: TransportCaps
    val events: Flow<TransportEvent>

    /** Availability for the UI; transports whose availability never changes may keep the default. */
    val status: StateFlow<TransportStatus> get() = ALWAYS_READY

    /** Begin advertising and discovering for [hints] (accepted tags). Idempotent: called again when hints or [mode] change. */
    suspend fun start(local: LocalAdvert, hints: Set<GroupHint>, mode: DutyMode)
    suspend fun setDutyMode(mode: DutyMode)

    /**
     * Dials [peer]. The link hello / endpoint info must carry the hint [peer] was discovered with (its [TransportEvent.PeerFound.hint],
     * which the peer accepts because it advertises it), falling back to [LocalAdvert.hint] only for a peer never discovered (manual
     * host:port). A phone advertises one hint but may need links for several purposes (two groups, its group while an invite or a
     * join is open); presenting its own advertised hint gets every link for the other purposes refused by the peer's gate.
     */
    suspend fun connect(peer: PeerRef)

    /** Suspends under back-pressure; returns false when the link is gone. */
    suspend fun send(link: LinkId, frame: ByteArray): Boolean
    suspend fun close(link: LinkId)
    suspend fun stop()

    /** No-op where unsupported. */
    suspend fun requestHighBandwidth(link: LinkId) {}
}

/** Wall clock used by the engine (virtual in tests). Delays use the coroutine dispatcher's `delay`. */
fun interface GroupClock { fun nowMs(): Long }

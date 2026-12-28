package app.fieldtick.groupui.model

import androidx.compose.runtime.Immutable

/** How fresh a member's last news is; shown as the status dot and ring pattern (never colour alone). */
enum class Freshness { LIVE, STALE, OFFLINE }

enum class MemberStanding { ACTIVE, LEFT, REMOVED }

/** Whether this phone holds everything the member has written. */
enum class MemberSync { COMPLETE, INCOMPLETE, UNKNOWN }

@Immutable
data class MemberUi(
    /** Opaque id (the core member id in hex); never shown. */
    val id: String,
    val name: String,
    val colourArgb: Int,
    val isMe: Boolean = false,
    val isOrganizer: Boolean = false,
    val standing: MemberStanding = MemberStanding.ACTIVE,
    /** Local wall-clock time of the last news from this member (direct or relayed); null = never heard. */
    val lastHeardMs: Long? = null,
    val batteryPct: Int? = null,
    /** Detector model name, null = "no detector" (allowed, design D8). */
    val detectorModel: String? = null,
    /** True when a detector is connected even if its model is not known (null model, no detector = "No detector"). */
    val hasDetector: Boolean = detectorModel != null,
    /** False when nothing is known about the member's detector yet (no presence received): the row then says nothing about it. */
    val detectorKnown: Boolean = true,
    val doseMicroSvH: Double? = null,
    val distanceM: Double? = null,
    val bearingDeg: Double? = null,
    val sync: MemberSync = MemberSync.UNKNOWN,
    /** True when the member's presence is hidden on purpose (Ghost). */
    val ghost: Boolean = false,
    /** This member allows their finds and tracks in public destinations (Žhavá místa, public cards, blurred public exports). */
    val allowsPublicSharing: Boolean = false,
    /**
     * Set only while the group runs two or more outings at once (a split group): the name of the outing this member is on, so the
     * screens can say who is where. Null in the usual case of one outing, or when it is not known.
     */
    val outingName: String? = null,
) {
    val initial: String get() = GroupFormat.initial(name)
    val active: Boolean get() = standing == MemberStanding.ACTIVE
}

enum class TransportKind { NEARBY, LAN }

/**
 * Why a transport cannot be used right now. [RADIO_OFF]: Bluetooth, Wi-Fi or location is switched off on the phone (Nearby);
 * [NO_NETWORK]: not on a Wi-Fi network or hotspot (local network); [ISOLATED]: the Wi-Fi network seems to keep phones apart.
 */
enum class TransportProblem { NONE, NOT_AVAILABLE, NEEDS_PERMISSION, OFF_IN_SETTINGS, RADIO_OFF, NO_NETWORK, ISOLATED }

@Immutable
data class TransportStatusUi(val kind: TransportKind, val problem: TransportProblem = TransportProblem.NONE, val links: Int = 0)

@Immutable
data class SyncUi(
    /** Other active members reachable now (directly or through a relay). */
    val reachableMembers: Int = 0,
    /** Other active members of the group (not counting me). */
    val otherMembers: Int = 0,
    /** Events still to be received or sent; 0 = nothing pending. */
    val pendingEvents: Int = 0,
    val lastSyncMs: Long? = null,
    val transports: List<TransportStatusUi> = emptyList(),
)

enum class OutingPhase { ACTIVE, ENDED }

@Immutable
data class OutingUi(
    val id: String,
    val name: String,
    val phase: OutingPhase,
    val startedMs: Long,
    val startedByName: String,
    /** This phone has joined (is sharing in) the outing. */
    val joined: Boolean,
    /** Id of my linked local session (Records), null when none. */
    val localSessionId: Long? = null,
)

@Immutable
data class GroupSummaryUi(
    val id: String,
    val name: String,
    val memberCount: Int,
    val activeOutingName: String? = null,
    val reachableMembers: Int = 0,
)

@Immutable
data class GroupDetailUi(
    val id: String,
    val name: String,
    val members: List<MemberUi>,
    val iAmOrganizer: Boolean,
    val outing: OutingUi? = null,
    /** False = Ghost: I receive and relay but my position and finds are not published. */
    val sharing: Boolean = true,
    val sync: SyncUi = SyncUi(),
    /** Organizer only: someone left or was removed and the keys still have to be renewed. */
    val rekeyNeeded: Boolean = false,
    /** Members who left or were removed, shown collapsed. */
    val formerMembers: List<MemberUi> = emptyList(),
    val maxMembers: Int = 8,
    /** Organizer only: members admitted through an endorser who was removed; they have no keys until the organizer confirms them. */
    val suspects: List<MemberUi> = emptyList(),
    /** Sweep proposals of the running outing I answered "Not now" and can still accept (on the map); 0 hides the row. */
    val declinedProposals: Int = 0,
    /**
     * The group's other running outings besides [outing] (a split group can run two at once in different places), oldest first.
     * A phone takes part in one outing at a time: joining one of these leaves [outing].
     */
    val otherOutings: List<OutingUi> = emptyList(),
) {
    val me: MemberUi? get() = members.firstOrNull { it.isMe }
    val full: Boolean get() = members.count { it.active } >= maxMembers

    /** The group's organizers (several are possible, GROUP_MODE.md 16): any of them can remove members, rotate keys, promote. */
    val organizers: List<MemberUi> get() = members.filter { it.isOrganizer && it.active }

    /** I am the only organizer of a group that has other members: I cannot leave or step down before I make someone else organizer. */
    val lastOrganizer: Boolean get() = iAmOrganizer && organizers.size <= 1 && members.count { it.active } > 1
}

/**
 * What a new member may read of the group's past (history sharing, GROUP_MODE.md 16.5), chosen by whoever approves the join. Outings
 * running when they join are always shared.
 */
sealed interface HistoryChoice {
    data object None : HistoryChoice
    data class Days(val days: Int) : HistoryChoice
    data class Outings(val count: Int) : HistoryChoice
    data object All : HistoryChoice

    companion object {
        val presets: List<HistoryChoice> = listOf(None, Days(1), Days(7), Days(30), All)
        const val MAX_CUSTOM = 365
    }
}

/** The Live-screen strip: members of the active outing, nearest first. */
@Immutable
data class GroupStripUi(val groupId: String, val groupName: String, val outingName: String, val members: List<MemberUi>, val sync: SyncUi)

enum class GroupAvailability { READY, NOT_IN_BUILD }

// ---- Invite / join ------------------------------------------------------------------------------

sealed interface InviteUiState {
    /** Group mode is still starting (e.g. the screen came back after the app was closed): the invitation opens in a moment. */
    data object Starting : InviteUiState

    /** The QR and typed code are showing; [joinersWaiting] is 0 until someone connects. */
    data class Waiting(
        val qrPayload: String, val typedCode: String, val expiresAtMs: Long, val nearbyAvailable: Boolean, val lanAvailable: Boolean,
        /** Three wrong typed-code attempts voided the typed code; the QR code of the same invite still works. */
        val typedCodeVoided: Boolean = false,
        /**
         * G-2: the joiner approved last (this name; blank when unknown) never finished joining: its phone refused the group's
         * welcome (it still holds this group's old data) or the connection dropped. Null otherwise.
         */
        val joinNotCompleted: String? = null,
    ) : InviteUiState

    /** A person asks to join: the same [confirmationCode] must show on their phone. */
    data class Request(
        val joinerName: String, val joinerColourArgb: Int, val confirmationCode: String, val expiresAtMs: Long,
        /** A member with the same name was removed from this group earlier: the approver is asked to check it is really them. */
        val sameNameRemoved: Boolean = false,
    ) : InviteUiState
    data class Approved(val joinerName: String) : InviteUiState
    data object Declined : InviteUiState
    data object Expired : InviteUiState
    data class Failed(val reason: InviteFailure) : InviteUiState
}

enum class InviteFailure { GROUP_FULL, TRANSPORT_UNAVAILABLE, UNKNOWN }

sealed interface JoinUiState {
    data object Idle : JoinUiState
    data object Connecting : JoinUiState

    /** The inviter has to approve; both phones show [confirmationCode]. */
    data class WaitingForApproval(val confirmationCode: String, val inviterName: String?) : JoinUiState
    data class Joined(val groupId: String, val groupName: String) : JoinUiState
    data class Failed(val reason: JoinFailure) : JoinUiState
}

/**
 * [REMOVED]: the group's organizer removed this phone (its install identity), so the group refuses it for good.
 * [ALREADY_MEMBER]: the invitation is for a group this phone is already a member of.
 * [PAST_GROUP]: the invitation is for a group this phone left (it is under Past groups); joining again needs that group's data
 * deleted from this phone first.
 */
/** [VERSION]: the two phones run FieldTick versions whose group protocols differ (both need updating). */
enum class JoinFailure { NOT_AN_INVITE, EXPIRED, NOT_FOUND, DECLINED, WRONG_CODE, CODE_VOIDED, GROUP_FULL, TRANSPORT_UNAVAILABLE, REMOVED, ALREADY_MEMBER, PAST_GROUP, VERSION, UNKNOWN }

// ---- Settings -----------------------------------------------------------------------------------

@Immutable
data class GroupSettingsUi(
    val displayName: String = "",
    val colourArgb: Int = GroupPalette.default,
    val autoShareFinds: Boolean = true,
    val shareAlarms: Boolean = true,
    val notifyMemberAlarms: Boolean = false,
    val mirrorToWatch: Boolean = false,
    val transportNearby: Boolean = true,
    val transportLan: Boolean = true,
    /** Other members may share my finds and tracks in public destinations. Off by default; carried in my signed profile. */
    val allowPublicSharing: Boolean = false,
    val fetchThumbnails: Boolean = true,
    val developerMode: Boolean = false,
)

/** The 12-colour palette of the design (colour-blind safe); each colour also has an initial in the marker. */
object GroupPalette {
    val colours: List<Int> = listOf(
        0xFFE69F00.toInt(), 0xFF56B4E9.toInt(), 0xFF009E73.toInt(), 0xFFF0E442.toInt(),
        0xFF0072B2.toInt(), 0xFFD55E00.toInt(), 0xFFCC79A7.toInt(), 0xFF999999.toInt(),
        0xFF882255.toInt(), 0xFF44AA99.toInt(), 0xFF117733.toInt(), 0xFFAA4499.toInt(),
    )
    val default: Int get() = colours[1]

    /** The first palette colour not in [taken]; the first colour when all are taken. */
    fun nextFree(taken: Set<Int>): Int = colours.firstOrNull { it !in taken } ?: colours.first()

    /**
     * Order in which a member who cannot keep their chosen colour gets another: the colours that stay most distinguishable on the
     * dark map and dark surfaces first, the dark ones (navy, wine, forest green, grey) last.
     */
    private val fallbackOrder: List<Int> = listOf(
        0xFFE69F00.toInt(), 0xFF56B4E9.toInt(), 0xFF009E73.toInt(), 0xFFF0E442.toInt(), 0xFFCC79A7.toInt(), 0xFFD55E00.toInt(),
        0xFF44AA99.toInt(), 0xFFAA4499.toInt(), 0xFF0072B2.toInt(), 0xFF999999.toInt(), 0xFF117733.toInt(), 0xFF882255.toInt(),
    )

    /**
     * The colour each member of one group is shown in, the same on every phone (e2e round 2: two members who both kept the default
     * colour were told apart only by their initial). Members are taken in a fixed order (the organizer first, then by id) and keep
     * the colour they chose unless an earlier member has it; the others get the first free colour of [fallbackOrder], starting at
     * a place derived from their id so that the same roster always gives the same answer. Members who left or were removed are
     * included by the caller, so the colours of the others do not move when someone goes. With more than 12 members colours repeat.
     */
    fun assign(memberIds: List<String>, chosen: Map<String, Int>, organizerId: String? = null): Map<String, Int> {
        val order = memberIds.distinct().sortedWith(compareBy<String>({ it != organizerId }, { it }))
        val out = LinkedHashMap<String, Int>()
        val taken = HashSet<Int>()
        // first pass: chosen palette colours, first come first served
        for (id in order) {
            val c = chosen[id]
            if (c != null && c in colours && taken.add(c)) out[id] = c
        }
        for (id in order) {
            if (id in out) continue
            val start = (stableHash(id) and 0x7fffffff) % fallbackOrder.size
            val free = (fallbackOrder.indices).map { fallbackOrder[(start + it) % fallbackOrder.size] }.firstOrNull { it !in taken }
            val c = free ?: fallbackOrder[start]
            taken += c; out[id] = c
        }
        return out
    }

    /** A hash that is the same on every phone and every runtime (String.hashCode is specified, but spelled out to be explicit). */
    private fun stableHash(s: String): Int = s.fold(17) { h, ch -> h * 31 + ch.code }
}

// ---- Past groups ----------------------------------------------------------------------------------

/** Why a group is no longer a working group on this phone. */
enum class PastReason { LEFT, DISSOLVED, REMOVED, UNKNOWN }

/**
 * A group this phone left, that was dissolved, or that removed me: read-only in "Past groups" (its leaderboards and my own sessions
 * stay). [friendsData] = friends' tracks, finds and photos of the group are still on this phone; [decisionPending] = I have not
 * answered "Delete friends' data from this group?" yet (a group that ended without my doing: dissolved remotely, or I was removed).
 */
@Immutable
data class PastGroupUi(
    /** The group id (hex) while its data is on this phone; null once only the leaderboard summary is left. */
    val id: String?,
    /** Pseudonymous key of the group's leaderboards (`ArchiveKeys.group`). */
    val groupKey: String,
    val name: String,
    val reason: PastReason,
    val friendsData: Boolean,
    val decisionPending: Boolean = false,
    /** "Delete" was chosen and waits until the leave has reached a friend (keys and links stay until then). */
    val deletePending: Boolean = false,
)

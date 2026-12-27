package app.fieldtick.groupui.port

import app.fieldtick.groupui.model.GroupAvailability
import app.fieldtick.groupui.model.GroupDetailUi
import app.fieldtick.groupui.model.GroupSettingsUi
import app.fieldtick.groupui.model.GroupStripUi
import app.fieldtick.groupui.model.GroupSummaryUi
import app.fieldtick.groupui.model.InviteUiState
import app.fieldtick.groupui.model.JoinUiState
import app.fieldtick.groupui.model.PastGroupUi
import app.fieldtick.groupui.model.TransportStatusUi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** Outcome of a one-shot action; [Failed] carries nothing user-visible beyond "try again" (details go to the log). */
sealed interface GroupActionResult {
    data class Done(val id: String? = null) : GroupActionResult
    data object GroupFull : GroupActionResult
    data object NotAllowed : GroupActionResult
    /** The last organizer cannot leave or step down: make someone else organizer first, or dissolve (GROUP_MODE.md 16.1). */
    data object LastOrganizer : GroupActionResult
    data object Failed : GroupActionResult
}

/** The live side of an invite screen. Closing it stops advertising and voids the secret. */
interface InviteHandle {
    val state: StateFlow<InviteUiState>
    /** Approve, sharing [history] of the group's past with the new member (GROUP_MODE.md 16.5). */
    fun approve(history: app.fieldtick.groupui.model.HistoryChoice) { approve() }
    fun approve()
    fun decline()
    fun close()
}

interface JoinHandle {
    val state: StateFlow<JoinUiState>
    fun close()
}

/**
 * What the group screens need from group mode. `:app` implements it on top of `:core:group`'s repository; the
 * screens and view models see only these plain models, so they compile and are tested without any crypto or
 * transport code (see `FakeGroupUiRepository` in the tests).
 */
interface GroupUiRepository {
    val availability: StateFlow<GroupAvailability>
    val groups: Flow<List<GroupSummaryUi>>
    fun group(id: String): Flow<GroupDetailUi?>

    /** Members of the running outing for the Live screen; null when no outing is running. */
    val liveStrip: Flow<GroupStripUi?>

    /** Which transports exist here and whether they can work (Nearby needs Google Play services). */
    val transports: Flow<List<TransportStatusUi>>

    suspend fun createGroup(name: String, displayName: String, colourArgb: Int): GroupActionResult
    fun beginInvite(groupId: String): InviteHandle
    fun joinWithQr(payload: String, displayName: String, colourArgb: Int): JoinHandle
    fun joinWithCode(code: String, displayName: String, colourArgb: Int): JoinHandle

    suspend fun startOuting(groupId: String, name: String, linkLocalSession: Boolean): GroupActionResult
    suspend fun joinOuting(outingId: String, linkLocalSession: Boolean): GroupActionResult
    suspend fun leaveOuting(outingId: String): GroupActionResult

    /** false = Ghost. */
    suspend fun setSharing(sharing: Boolean)
    suspend fun removeMember(groupId: String, memberId: String): GroupActionResult
    suspend fun leaveGroup(groupId: String): GroupActionResult
    suspend fun dissolveGroup(groupId: String): GroupActionResult

    /** Copies a friend's find into my own finds (private, with the origin badge). Returns the local find id. */
    suspend fun keepFind(findId: String): GroupActionResult = GroupActionResult.Failed

    /** Bytes of friends' photos cached on this phone (a count, never in backups). */
    val photoCacheBytes: Flow<Long> get() = kotlinx.coroutines.flow.flowOf(0L)

    /** Deletes the cached photos of friends; my own stay. */
    suspend fun clearPhotoCache() {}

    /** Organizer: vouches for a member who was admitted through a removed member's endorsement (keys are granted afterwards). */
    suspend fun confirmMember(groupId: String, memberId: String): GroupActionResult = GroupActionResult.Failed

    /** Groups I left, that were dissolved, or that removed me (read-only; see [PastGroupUi]). */
    val pastGroups: Flow<List<PastGroupUi>> get() = kotlinx.coroutines.flow.flowOf(emptyList())

    /**
     * "Delete" in "Delete friends' data from this group?": friends' tracks, finds, photos and covered cells of the group go (my own
     * sessions and finds and the leaderboards stay). After my own leave it runs once a friend has the leave.
     */
    suspend fun deleteFriendsData(groupId: String): GroupActionResult = GroupActionResult.Failed

    /** "Keep": friends' data stays, read-only, and the question is not asked again. */
    suspend fun keepFriendsData(groupId: String) {}

    /** Any organizer: make [memberId] an organizer too (GROUP_MODE.md 16). */
    suspend fun promote(groupId: String, memberId: String): GroupActionResult = GroupActionResult.Failed

    /** Any organizer: [memberId] (myself included: step down) is a member again; never the last organizer. */
    suspend fun demote(groupId: String, memberId: String): GroupActionResult = GroupActionResult.Failed

    /** "Make [memberId] organizer and step down", one action. */
    suspend fun handOver(groupId: String, memberId: String): GroupActionResult = GroupActionResult.Failed

    /** Any organizer: end a running outing for everyone. */
    suspend fun endOutingForEveryone(outingId: String): GroupActionResult = GroupActionResult.Failed

    /** Debug only: dial `host:port` of another phone or emulator on the LAN transport. */
    suspend fun manualConnect(host: String, port: Int): GroupActionResult = GroupActionResult.Failed
}

/** Persisted choices (`group.*` settings) with the display name and colour of this install. */
interface GroupSettingsPort {
    val settings: Flow<GroupSettingsUi>
    suspend fun update(transform: (GroupSettingsUi) -> GroupSettingsUi)
}
